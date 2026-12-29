package com.artur282.fin.data

import com.artur282.fin.data.db.FxRateEntity
import com.artur282.fin.data.db.LocalStore
import com.artur282.fin.data.db.OutboxMutationEntity
import com.artur282.fin.data.sync.SyncGate
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

data class FxRateInput(
    val fromCurrency: String,
    val toCurrency: String,
    val rateDate: String,
    val rateMicros: Long,
    val source: String = "manual",
)

/**
 * S4: offline-first FX rate management, mirroring MovesRepository/AccountsRepository.
 *
 * A create writes the active Room row and one outbox create with base version
 * 0. Deleting a still-unsent create drops both sides; deleting a synced row
 * soft-deletes it and queues a delete at its server version. The same path
 * serves local and server profiles: a later connect or sync uploads the outbox.
 */
class FxRatesRepository(
    private val store: LocalStore,
    private val gate: SyncGate,
    private val now: () -> String = { Instant.now().toString() },
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {

    suspend fun create(input: FxRateInput): String = gate.run {
        store.inTransaction {
            val clean = normalize(input)
            val duplicate = store.allFxRates().any { row ->
                row.fromCurrency == clean.fromCurrency &&
                    row.toCurrency == clean.toCurrency &&
                    row.rateDate == clean.rateDate
            }
            if (duplicate) throw IllegalArgumentException(DUPLICATE_MESSAGE)
            val id = newId()
            val stamp = now()
            store.upsertFxRate(
                FxRateEntity(
                    id = id,
                    fromCurrency = clean.fromCurrency,
                    toCurrency = clean.toCurrency,
                    rateDate = clean.rateDate,
                    rateMicros = clean.rateMicros,
                    source = clean.source,
                    version = 0,
                    createdAt = stamp,
                    updatedAt = stamp,
                    deletedAt = null,
                ),
            )
            store.putOutbox(
                OutboxMutationEntity(
                    mutationId = newId(),
                    clientId = store.clientId(),
                    entity = ENTITY,
                    entityId = id,
                    op = OP_CREATE,
                    baseVersion = 0,
                    payloadJson = PayloadJson.encodeToString(clean.createPayload()),
                    createdAt = nowMillis(),
                ),
            )
            id
        }
    }

    suspend fun update(id: String, input: FxRateInput) {
        gate.run {
            store.inTransaction {
                val row = store.fxRate(id)
                    ?: throw IllegalArgumentException(NOT_FOUND_MESSAGE)
                if (row.deletedAt != null) throw IllegalArgumentException(NOT_FOUND_MESSAGE)
                val open = store.outboxForEntity(id)
                if (open.any { it.state == OutboxMutationEntity.STATE_CONFLICT }) {
                    throw IllegalStateException(CONFLICT_MESSAGE)
                }
                val clean = normalize(input)
                val duplicate = store.allFxRates().any { other ->
                    other.id != id &&
                        other.fromCurrency == clean.fromCurrency &&
                        other.toCurrency == clean.toCurrency &&
                        other.rateDate == clean.rateDate
                }
                if (duplicate) throw IllegalArgumentException(DUPLICATE_MESSAGE)
                val stamp = now()
                store.upsertFxRate(
                    row.copy(
                        fromCurrency = clean.fromCurrency,
                        toCurrency = clean.toCurrency,
                        rateDate = clean.rateDate,
                        rateMicros = clean.rateMicros,
                        source = clean.source,
                        updatedAt = stamp,
                    ),
                )
                val payload = PayloadJson.encodeToString(clean.createPayload())
                val latest = open
                    .filter { it.state == OutboxMutationEntity.STATE_PENDING }
                    .maxByOrNull { it.createdAt }
                when {
                    latest == null -> store.putOutbox(
                        newOutbox(id, OP_UPDATE, row.version, payload),
                    )
                    // A create that never reached the server keeps its create
                    // op and only updates its values.
                    latest.op == OP_CREATE || latest.op == OP_UPDATE ->
                        store.putOutbox(latest.copy(payloadJson = payload))
                    else -> throw IllegalStateException(NOT_FOUND_MESSAGE)
                }
            }
        }
    }

    suspend fun delete(id: String) {
        gate.run {
            store.inTransaction {
                val row = store.fxRate(id)
                    ?: throw IllegalArgumentException(NOT_FOUND_MESSAGE)
                if (row.deletedAt != null) return@inTransaction
                val open = store.outboxForEntity(id)
                if (open.any { it.state == OutboxMutationEntity.STATE_CONFLICT }) {
                    throw IllegalStateException(CONFLICT_MESSAGE)
                }
                val latest = open
                    .filter { it.state == OutboxMutationEntity.STATE_PENDING }
                    .maxByOrNull { it.createdAt }
                if (latest?.op == OP_CREATE) {
                    // The server never saw it: drop both sides of the draft.
                    store.deleteFxRate(id)
                    store.deleteOutboxForEntity(id)
                    return@inTransaction
                }
                val stamp = now()
                store.upsertFxRate(row.copy(deletedAt = stamp, updatedAt = stamp))
                if (latest?.op == OP_UPDATE) {
                    store.putOutbox(latest.copy(op = OP_DELETE, payloadJson = "{}"))
                } else {
                    store.putOutbox(newOutbox(id, OP_DELETE, row.version, "{}"))
                }
            }
        }
    }

    private suspend fun newOutbox(
        entityId: String,
        op: String,
        baseVersion: Int,
        payloadJson: String,
    ) = OutboxMutationEntity(
        mutationId = newId(),
        clientId = store.clientId(),
        entity = ENTITY,
        entityId = entityId,
        op = op,
        baseVersion = baseVersion,
        payloadJson = payloadJson,
        createdAt = nowMillis(),
    )

    private data class CleanFxRate(
        val fromCurrency: String,
        val toCurrency: String,
        val rateDate: String,
        val rateMicros: Long,
        val source: String,
    )

    private fun normalize(input: FxRateInput): CleanFxRate {
        val from = normalizeCurrency(input.fromCurrency, "From currency")
        val to = normalizeCurrency(input.toCurrency, "To currency")
        if (from == to) throw IllegalArgumentException("From and to currencies must differ")
        val date = input.rateDate.trim()
        val parsed = runCatching {
            LocalDate.parse(date, DateTimeFormatter.ISO_LOCAL_DATE)
        }.getOrNull()
        if (parsed == null || parsed.toString() != date) {
            throw IllegalArgumentException("Date must be YYYY-MM-DD")
        }
        if (input.rateMicros <= 0L) {
            throw IllegalArgumentException("Rate must be greater than zero")
        }
        val source = input.source.trim().ifEmpty { "manual" }
        if (source.length > 40) throw IllegalArgumentException("Source must be at most 40 characters")
        return CleanFxRate(
            fromCurrency = from,
            toCurrency = to,
            rateDate = date,
            rateMicros = input.rateMicros,
            source = source,
        )
    }

    private fun normalizeCurrency(raw: String, label: String): String {
        val value = raw.trim().uppercase(Locale.ROOT)
        if (value.length !in 3..10 || !value.all { it in 'A'..'Z' || it in '0'..'9' }) {
            throw IllegalArgumentException("$label must be a 3-10 character code")
        }
        return value
    }

    private fun CleanFxRate.createPayload() = FxRateCreatePayload(
        fromCurrency = fromCurrency,
        toCurrency = toCurrency,
        rateDate = rateDate,
        rateMicros = rateMicros,
        source = source.takeIf { it != "manual" },
    )

    companion object {
        const val ENTITY = "fx_rate"
        const val OP_CREATE = "create"
        const val OP_UPDATE = "update"
        const val OP_DELETE = "delete"

        const val NOT_FOUND_MESSAGE = "FX rate not found"
        const val CONFLICT_MESSAGE = "Resolve the conflict on this FX rate first"
        const val DUPLICATE_MESSAGE = "An active FX rate already exists for this pair and date"

        /** Explicit defaults so the payload matches FxRateCreate; a manual source is omitted. */
        internal val PayloadJson = Json {
            explicitNulls = false
            encodeDefaults = true
        }
    }
}

@Serializable
private data class FxRateCreatePayload(
    @SerialName("from_currency") val fromCurrency: String,
    @SerialName("to_currency") val toCurrency: String,
    @SerialName("rate_date") val rateDate: String,
    @SerialName("rate_micros") val rateMicros: Long,
    val source: String? = null,
)
