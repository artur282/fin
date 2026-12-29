package com.artur282.fin.data

import com.artur282.fin.data.db.LocalStore
import com.artur282.fin.data.db.OutboxMutationEntity
import com.artur282.fin.data.db.TransactionEntity
import com.artur282.fin.data.local.LocalCategorization
import com.artur282.fin.data.sync.SyncGate
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.Instant
import java.util.UUID

data class MoveInput(
    val accountId: String,
    val date: String,
    val amountMinor: Long,
    val counterparty: String? = null,
    val description: String? = null,
    val categoryId: String? = null,
    val notes: String? = null,
    val externalId: String? = null,
    val source: String = "android",
)

/**
 * Offline-first writes for moves.
 *
 * Each action writes the local row and exactly one outbox row in one Room
 * transaction. Repeated offline edits coalesce into the open mutation instead
 * of queueing a chain whose base_versions would conflict with themselves.
 * Local rows stay readable (and pending) until the server acknowledges them.
 */
class MovesRepository(
    private val store: LocalStore,
    private val gate: SyncGate,
    private val now: () -> String = { Instant.now().toString() },
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
) {

    suspend fun create(input: MoveInput): String = gate.run {
        store.inTransaction {
            validate(input)
            val account = store.account(input.accountId)
                ?: throw IllegalArgumentException("Select an account first")
            val id = UUID.randomUUID().toString()
            val stamp = now()
            store.upsertTransaction(
                TransactionEntity(
                    id = id,
                    accountId = input.accountId,
                    date = input.date,
                    amountMinor = input.amountMinor,
                    currency = account.currency,
                    counterparty = input.clean(),
                    description = input.description,
                    categoryId = input.categoryId,
                    notes = input.notes,
                    source = input.source,
                    externalId = input.externalId?.trim()?.takeIf { it.isNotEmpty() },
                    version = 0,
                    createdAt = stamp,
                    updatedAt = stamp,
                    deletedAt = null,
                ),
            )
            store.putOutbox(
                OutboxMutationEntity(
                    mutationId = UUID.randomUUID().toString(),
                    clientId = store.clientId(),
                    entity = ENTITY,
                    entityId = id,
                    op = OP_CREATE,
                    baseVersion = 0,
                    payloadJson = PayloadJson.encodeToString(input.createPayload(account.currency)),
                    createdAt = nowMillis(),
                ),
            )
            id
        }
    }

    suspend fun update(id: String, input: MoveInput) {
        var learnedRow: TransactionEntity? = null
        var learnedCategory: String? = null
        gate.run {
            store.inTransaction {
                validate(input)
                val row = store.transaction(id)
                    ?: throw IllegalArgumentException("Move not found")
                if (row.deletedAt != null) throw IllegalArgumentException("This move was deleted")
                val open = openMutations(id)
                if (open.any { it.state == OutboxMutationEntity.STATE_CONFLICT }) {
                    throw IllegalStateException("Resolve the conflict on this move first")
                }
                val account = store.account(input.accountId)
                    ?: throw IllegalArgumentException("Select an account first")
                val stamp = now()
                val updatedRow = row.copy(
                    accountId = input.accountId,
                    date = input.date,
                    amountMinor = input.amountMinor,
                    currency = account.currency,
                    counterparty = input.clean(),
                    description = input.description,
                    categoryId = input.categoryId,
                    notes = input.notes,
                    updatedAt = stamp,
                )
                store.upsertTransaction(updatedRow)
                if (
                    input.categoryId != null && input.categoryId != row.categoryId &&
                    updatedRow.transferId == null
                ) {
                    learnedRow = updatedRow
                    learnedCategory = input.categoryId
                }
                val createPayload = PayloadJson.encodeToString(
                    input.createPayload(account.currency),
                )
                val updatePayload = PayloadJson.encodeToString(
                    input.updatePayload(account.currency),
                )
                val latest = open.filter { it.state == OutboxMutationEntity.STATE_PENDING }
                    .maxByOrNull { it.createdAt }
                when {
                    latest == null -> store.putOutbox(
                        newOutbox(id, OP_UPDATE, row.version, updatePayload),
                    )
                    // Keep the create-shaped payload (it carries source=android);
                    // only the values change.
                    latest.op == OP_CREATE ->
                        store.putOutbox(latest.copy(payloadJson = createPayload))
                    latest.op == OP_UPDATE ->
                        store.putOutbox(latest.copy(payloadJson = updatePayload))
                    else -> throw IllegalStateException("This move was deleted")
                }
            }
        }
        val row = learnedRow
        val categoryId = learnedCategory
        if (row != null && categoryId != null) {
            LocalCategorization.learnManualRule(store, row, categoryId, now)
        }
    }

    suspend fun delete(id: String) {
        gate.run {
            store.inTransaction {
                val row = store.transaction(id) ?: return@inTransaction
                if (row.deletedAt != null) return@inTransaction
                val open = openMutations(id)
                if (open.any { it.state == OutboxMutationEntity.STATE_CONFLICT }) {
                    throw IllegalStateException("Resolve the conflict on this move first")
                }
                val latest = open.filter { it.state == OutboxMutationEntity.STATE_PENDING }
                    .maxByOrNull { it.createdAt }
                if (latest?.op == OP_CREATE) {
                    // The server never saw it: drop both sides of the draft.
                    store.deleteTransaction(id)
                    store.deleteOutboxForEntity(id)
                    return@inTransaction
                }
                val stamp = now()
                store.upsertTransaction(row.copy(deletedAt = stamp, updatedAt = stamp))
                if (latest?.op == OP_UPDATE) {
                    // Keep the original base_version: the delete replaces the
                    // pending update against the same server version.
                    store.putOutbox(latest.copy(op = OP_DELETE, payloadJson = "{}"))
                } else {
                    store.putOutbox(newOutbox(id, OP_DELETE, row.version, "{}"))
                }
            }
        }
    }

    private suspend fun openMutations(entityId: String): List<OutboxMutationEntity> =
        store.outboxForEntity(entityId)

    private suspend fun newOutbox(
        entityId: String,
        op: String,
        baseVersion: Int,
        payloadJson: String,
    ) = OutboxMutationEntity(
        mutationId = UUID.randomUUID().toString(),
        clientId = store.clientId(),
        entity = ENTITY,
        entityId = entityId,
        op = op,
        baseVersion = baseVersion,
        payloadJson = payloadJson,
        createdAt = nowMillis(),
    )

    private fun validate(input: MoveInput) {
        if (input.accountId.isBlank()) throw IllegalArgumentException("Select an account")
        if (input.amountMinor == 0L) throw IllegalArgumentException("Amount must not be zero")
        try {
            java.time.LocalDate.parse(input.date)
        } catch (_: Exception) {
            throw IllegalArgumentException("Date must be YYYY-MM-DD")
        }
    }

    companion object {
        const val ENTITY = "transaction"
        const val OP_CREATE = "create"
        const val OP_UPDATE = "update"
        const val OP_DELETE = "delete"
        const val SOURCE_ANDROID = "android"

        /**
         * Payload encoding for the outbox: explicit nulls plus defaults so an
         * update can clear counterparty/description/category/notes on the server.
         */
        internal val PayloadJson = Json {
            explicitNulls = true
            encodeDefaults = true
        }
    }
}

private fun MoveInput.clean(): String? = counterparty?.trim()?.takeIf { it.isNotEmpty() }

@Serializable
private data class TransactionCreatePayload(
    @SerialName("account_id") val accountId: String,
    val date: String,
    @SerialName("amount_minor") val amountMinor: Long,
    val currency: String,
    val counterparty: String? = null,
    val description: String? = null,
    @SerialName("category_id") val categoryId: String? = null,
    val notes: String? = null,
    val source: String = MoveInputDefaults.SOURCE,
    @SerialName("external_id") val externalId: String? = null,
)

@Serializable
private data class TransactionUpdatePayload(
    @SerialName("account_id") val accountId: String,
    val date: String,
    @SerialName("amount_minor") val amountMinor: Long,
    val currency: String,
    val counterparty: String? = null,
    val description: String? = null,
    @SerialName("category_id") val categoryId: String? = null,
    val notes: String? = null,
    @SerialName("external_id") val externalId: String? = null,
)

private object MoveInputDefaults {
    const val SOURCE = "android"
}

private fun MoveInput.createPayload(currency: String) = TransactionCreatePayload(
    accountId = accountId,
    date = date,
    amountMinor = amountMinor,
    currency = currency,
    counterparty = clean(),
    description = description,
    categoryId = categoryId,
    notes = notes,
    source = source,
    externalId = externalId?.trim()?.takeIf { it.isNotEmpty() },
)

private fun MoveInput.updatePayload(currency: String) = TransactionUpdatePayload(
    accountId = accountId,
    date = date,
    amountMinor = amountMinor,
    currency = currency,
    counterparty = clean(),
    description = description,
    categoryId = categoryId,
    notes = notes,
    externalId = null,
)
