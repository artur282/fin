package com.artur282.fin.data.local

import com.artur282.fin.data.api.TransferCreateRequest
import com.artur282.fin.data.api.TransferDto
import com.artur282.fin.data.db.LocalStore
import com.artur282.fin.data.db.TransactionEntity
import com.artur282.fin.data.sync.SyncGate
import com.artur282.fin.domain.FxConversion
import com.artur282.fin.domain.FxResolver
import com.artur282.fin.domain.RateQuote
import java.math.BigInteger
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * Local two-account transfers, mirroring
 * apps/fin-api/src/fin_api/routes/transfers.py and services/fx.py.
 *
 * A transfer is two linked transactions sharing one transfer_id, one negative
 * on the source account and one positive on the target account. Both rows are
 * written in one Room transaction and no outbox mutations are queued: local
 * transfers are uploaded with POST /v1/transfers when connecting a server,
 * never as unlinked transaction creates.
 */
object LocalTransfers {

    /**
     * Creates a linked two-account transfer as two local TransactionEntity rows
     * sharing one transferId. No outbox mutations are written (transfers are
     * uploaded via POST /v1/transfers on connect, never as unlinked creates).
     * Validates accounts/date/amount/currencies/FX like the server and throws
     * IllegalArgumentException with server-matching messages.
     */
    suspend fun create(
        store: LocalStore,
        gate: SyncGate,
        request: TransferCreateRequest,
        now: () -> String = { Instant.now().toString() },
    ): TransferDto = gate.run {
        store.inTransaction {
            val amountMinor = request.amountMinor
            if (amountMinor <= 0L) {
                throw IllegalArgumentException("Amount must be greater than zero")
            }
            request.toAmountMinor?.let { toAmountMinor ->
                if (toAmountMinor <= 0L) {
                    throw IllegalArgumentException("To amount must be greater than zero")
                }
            }
            val date = parseDate(request.date)
            val description = request.description
            if (description != null && description.codePointCount(0, description.length) > 200) {
                throw IllegalArgumentException("Description must be at most 200 characters")
            }
            if (request.fromAccountId == request.toAccountId) {
                throw IllegalArgumentException("from and to accounts must differ")
            }
            val source = store.account(request.fromAccountId)?.takeIf { it.deletedAt == null }
                ?: throw IllegalArgumentException("source account not found")
            val target = store.account(request.toAccountId)?.takeIf { it.deletedAt == null }
                ?: throw IllegalArgumentException("target account not found")

            val toAmountMinor: Long
            val rateMicros: Long
            if (source.currency == target.currency) {
                if (request.toAmountMinor != null && request.toAmountMinor != amountMinor) {
                    throw IllegalArgumentException("same-currency transfers require equal amounts")
                }
                toAmountMinor = amountMinor
                rateMicros = FxConversion.RATE_SCALE
            } else if (request.toAmountMinor == null) {
                val resolver = FxResolver(
                    store.allFxRates().map { row ->
                        RateQuote(
                            fromCurrency = row.fromCurrency,
                            toCurrency = row.toCurrency,
                            rateDate = LocalDate.parse(row.rateDate),
                            rateMicros = row.rateMicros,
                        )
                    },
                )
                val converted = resolver.convert(
                    amountMinor,
                    source.currency,
                    target.currency,
                    date,
                ) ?: throw IllegalArgumentException(
                    "no FX rate applies on this date; provide to_amount_minor",
                )
                toAmountMinor = converted.first
                if (toAmountMinor <= 0L) {
                    throw IllegalArgumentException("converted amount must be positive")
                }
                rateMicros = rateMicrosFor(toAmountMinor, amountMinor)
            } else {
                toAmountMinor = request.toAmountMinor
                rateMicros = rateMicrosFor(toAmountMinor, amountMinor)
            }

            val transferId = UUID.randomUUID().toString()
            val sourceTransactionId = UUID.randomUUID().toString()
            val targetTransactionId = UUID.randomUUID().toString()
            val stamp = now()
            val storedDescription = if (description.isNullOrEmpty()) {
                "Transfer to ${target.name}"
            } else {
                description
            }
            val sourceLeg = TransactionEntity(
                id = sourceTransactionId,
                accountId = source.id,
                date = date.toString(),
                amountMinor = -amountMinor,
                currency = source.currency,
                counterparty = target.name,
                description = storedDescription,
                categoryId = null,
                notes = request.notes,
                source = TRANSFER_SOURCE,
                externalId = null,
                transferId = transferId,
                version = 0,
                createdAt = stamp,
                updatedAt = stamp,
                deletedAt = null,
            )
            val targetLeg = TransactionEntity(
                id = targetTransactionId,
                accountId = target.id,
                date = date.toString(),
                amountMinor = toAmountMinor,
                currency = target.currency,
                counterparty = source.name,
                description = storedDescription,
                categoryId = null,
                notes = request.notes,
                source = TRANSFER_SOURCE,
                externalId = null,
                transferId = transferId,
                version = 0,
                createdAt = stamp,
                updatedAt = stamp,
                deletedAt = null,
            )
            store.upsertTransaction(sourceLeg)
            store.upsertTransaction(targetLeg)
            TransferDto(
                id = transferId,
                fromAccountId = source.id,
                toAccountId = target.id,
                date = date.toString(),
                amountMinor = amountMinor,
                toAmountMinor = toAmountMinor,
                fromCurrency = source.currency,
                toCurrency = target.currency,
                rateMicros = rateMicros,
                sourceTransactionId = sourceTransactionId,
                targetTransactionId = targetTransactionId,
            )
        }
    }

    /** Soft-deletes both live legs of a transfer; throws "transfer not found" when missing. */
    suspend fun delete(
        store: LocalStore,
        gate: SyncGate,
        transferId: String,
        now: () -> String = { Instant.now().toString() },
    ) {
        gate.run {
            store.inTransaction {
                val rows = store.allTransactions().filter { it.transferId == transferId }
                if (rows.isEmpty()) {
                    throw IllegalArgumentException("transfer not found")
                }
                val stamp = now()
                for (row in rows) {
                    store.upsertTransaction(
                        row.copy(deletedAt = stamp, updatedAt = stamp),
                    )
                    // A restored backup may carry queued transaction mutations
                    // for a leg; they must never be pushed as unlinked creates.
                    store.deleteOutboxForEntity(row.id)
                }
            }
        }
    }

    /** Existing local transfers as POST /v1/transfers requests, for upload on connect. */
    suspend fun pendingUploads(store: LocalStore): List<TransferCreateRequest> =
        pendingUploadEntries(store).map { it.second }

    /** Same as [pendingUploads] with the stable local transfer id as key. */
    suspend fun pendingUploadEntries(store: LocalStore): List<Pair<String, TransferCreateRequest>> {
        val grouped = store.allTransactions()
            .filter { it.deletedAt == null && it.source == TRANSFER_SOURCE }
            .filter { !it.transferId.isNullOrBlank() }
            .groupBy { it.transferId!! }
        val requests = mutableListOf<Pair<String, TransferCreateRequest>>()
        for ((transferId, rows) in grouped) {
            if (rows.size != 2) continue
            val negative = rows.singleOrNull { it.amountMinor < 0L } ?: continue
            val positive = rows.singleOrNull { it.amountMinor > 0L } ?: continue
            if (negative.date != positive.date) continue
            if (negative.accountId == positive.accountId) continue
            if (store.account(negative.accountId)?.takeIf { it.deletedAt == null } == null) continue
            if (store.account(positive.accountId)?.takeIf { it.deletedAt == null } == null) continue
            requests.add(
                transferId to TransferCreateRequest(
                    fromAccountId = negative.accountId,
                    toAccountId = positive.accountId,
                    date = negative.date,
                    amountMinor = -negative.amountMinor,
                    toAmountMinor = positive.amountMinor,
                    description = negative.description,
                    notes = negative.notes,
                ),
            )
        }
        return requests
            .sortedWith(
                compareBy<Pair<String, TransferCreateRequest>>(
                    { it.second.date },
                    { it.first },
                ),
            )
    }

    private fun parseDate(raw: String): LocalDate =
        try {
            LocalDate.parse(raw.trim())
        } catch (_: Exception) {
            throw IllegalArgumentException("Date must be YYYY-MM-DD")
        }

    /** divide_half_away(to_amount * 1_000_000, amount_minor) with no Long overflow. */
    private fun rateMicrosFor(toAmountMinor: Long, amountMinor: Long): Long {
        val numerator = BigInteger.valueOf(toAmountMinor)
            .multiply(BigInteger.valueOf(FxConversion.RATE_SCALE))
        return FxConversion
            .divideHalfAway(numerator, BigInteger.valueOf(amountMinor))
            .longValueExact()
    }

    private const val TRANSFER_SOURCE = "transfer"
}
