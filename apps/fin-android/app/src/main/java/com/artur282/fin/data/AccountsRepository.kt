package com.artur282.fin.data

import com.artur282.fin.data.db.AccountEntity
import com.artur282.fin.data.db.LocalStore
import com.artur282.fin.data.db.OutboxMutationEntity
import com.artur282.fin.data.sync.SyncGate
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant
import java.util.Locale
import java.util.UUID

/** The account type values accepted by the API enum. */
val ACCOUNT_TYPES: List<String> = listOf(
    "checking",
    "savings",
    "cash",
    "credit_card",
    "loan",
    "other",
)

data class AccountInput(
    val name: String,
    val type: String,
    val currency: String,
    val institution: String? = null,
    val openingBalanceMinor: Long = 0,
)

/**
 * Offline-first writes for accounts, mirroring [MovesRepository].
 *
 * Each action writes the local row and coalesces the open outbox mutations in
 * one Room transaction. A create payload carries the full AccountCreate schema,
 * including the `archived` flag that preserves a restored archived account.
 * Archiving an unsynced account queues a follow-up update with base version 1 so
 * the server applies the create first and the archive next; editing a pending
 * create rewrites its payload from the local row. A synced account coalesces
 * edits and the archived flag into one update.
 */
class AccountsRepository(
    private val store: LocalStore,
    private val gate: SyncGate,
    private val now: () -> String = { Instant.now().toString() },
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
) {

    suspend fun create(input: AccountInput): String = gate.run {
        store.inTransaction {
            val clean = normalize(input)
            val id = UUID.randomUUID().toString()
            val stamp = now()
            store.putAccount(
                AccountEntity(
                    id = id,
                    name = clean.name,
                    type = clean.type,
                    currency = clean.currency,
                    institution = clean.institution,
                    openingBalanceMinor = clean.openingBalanceMinor,
                    archivedAt = null,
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
                    payloadJson = PayloadJson.encodeToString(clean.createPayload()),
                    createdAt = nowMillis(),
                ),
            )
            id
        }
    }

    suspend fun update(id: String, input: AccountInput) {
        gate.run {
            store.inTransaction {
                val clean = normalize(input)
                val row = activeRow(id)
                val open = openMutations(id)
                if (open.any { it.state == OutboxMutationEntity.STATE_CONFLICT }) {
                    throw IllegalStateException(CONFLICT_MESSAGE)
                }
                if (clean.currency != row.currency && hasLiveTransactions(id)) {
                    throw IllegalArgumentException(CURRENCY_CHANGE_MESSAGE)
                }
                val stamp = now()
                store.putAccount(
                    row.copy(
                        name = clean.name,
                        type = clean.type,
                        currency = clean.currency,
                        institution = clean.institution,
                        openingBalanceMinor = clean.openingBalanceMinor,
                        updatedAt = stamp,
                    ),
                )
                val pending = pendingMutations(open)
                val pendingCreate = pending.firstOrNull { it.op == OP_CREATE }
                if (pendingCreate != null) {
                    // The create payload carries every editable field while the
                    // server has not seen the row; a queued archive update stays.
                    store.putOutbox(
                        pendingCreate.copy(
                            payloadJson = PayloadJson.encodeToString(
                                clean.createPayload(archived = row.archivedAt != null),
                            ),
                        ),
                    )
                } else {
                    val latest = pending.lastOrNull()
                    when {
                        latest == null -> store.putOutbox(
                            newOutbox(id, OP_UPDATE, row.version, clean.updatePayload()),
                        )
                        latest.op == OP_UPDATE -> store.putOutbox(
                            latest.copy(payloadJson = mergeUpdatePayload(latest.payloadJson, clean)),
                        )
                        else -> throw IllegalStateException(DELETED_MESSAGE)
                    }
                }
            }
        }
    }

    suspend fun archive(id: String) {
        setArchived(id, archived = true)
    }

    suspend fun unarchive(id: String) {
        setArchived(id, archived = false)
    }

    private suspend fun setArchived(id: String, archived: Boolean) {
        gate.run {
            store.inTransaction {
                val row = activeRow(id)
                val open = openMutations(id)
                if (open.any { it.state == OutboxMutationEntity.STATE_CONFLICT }) {
                    throw IllegalStateException(CONFLICT_MESSAGE)
                }
                if ((row.archivedAt != null) == archived) return@inTransaction
                val stamp = now()
                store.putAccount(
                    row.copy(
                        archivedAt = if (archived) stamp else null,
                        updatedAt = stamp,
                    ),
                )
                val pending = pendingMutations(open)
                val pendingCreate = pending.firstOrNull { it.op == OP_CREATE }
                val pendingUpdate = pending.lastOrNull { it.op == OP_UPDATE }
                if (pendingCreate != null) {
                    if (archived) {
                        val payload = archivedPayload(true)
                        if (pendingUpdate != null) {
                            store.putOutbox(pendingUpdate.copy(payloadJson = payload))
                        } else {
                            // The server assigns version 1 to a create, so the
                            // archive update is based on 1 and must sort after it.
                            store.putOutbox(
                                newOutbox(
                                    entityId = id,
                                    op = OP_UPDATE,
                                    baseVersion = 1,
                                    payloadJson = payload,
                                    createdAt = maxOf(nowMillis(), pendingCreate.createdAt + 1),
                                ),
                            )
                        }
                    } else {
                        // Unarchiving before the first sync: the create alone
                        // matches the server row, so clear its archived flag
                        // and drop any redundant update.
                        store.putOutbox(
                            pendingCreate.copy(
                                payloadJson = mergeArchived(pendingCreate.payloadJson, false),
                            ),
                        )
                        if (pendingUpdate != null) {
                            store.deleteOutbox(pendingUpdate.mutationId)
                        }
                    }
                } else {
                    val latest = pending.lastOrNull()
                    val payload = archivedPayload(archived)
                    when {
                        latest == null -> store.putOutbox(
                            newOutbox(id, OP_UPDATE, row.version, payload),
                        )
                        latest.op == OP_UPDATE -> store.putOutbox(
                            latest.copy(payloadJson = mergeArchived(latest.payloadJson, archived)),
                        )
                        else -> throw IllegalStateException(DELETED_MESSAGE)
                    }
                }
            }
        }
    }

    private suspend fun activeRow(id: String): AccountEntity {
        val row = store.account(id) ?: throw IllegalArgumentException(NOT_FOUND_MESSAGE)
        if (row.deletedAt != null) throw IllegalArgumentException(DELETED_MESSAGE)
        return row
    }

    private suspend fun hasLiveTransactions(accountId: String): Boolean =
        store.allTransactions().any { it.accountId == accountId }

    private suspend fun openMutations(entityId: String): List<OutboxMutationEntity> =
        store.outboxForEntity(entityId)

    private fun pendingMutations(open: List<OutboxMutationEntity>): List<OutboxMutationEntity> =
        open.filter { it.state == OutboxMutationEntity.STATE_PENDING }
            .sortedWith(compareBy({ it.createdAt }, { it.mutationId }))

    private suspend fun newOutbox(
        entityId: String,
        op: String,
        baseVersion: Int,
        payloadJson: String,
        createdAt: Long = nowMillis(),
    ) = OutboxMutationEntity(
        mutationId = UUID.randomUUID().toString(),
        clientId = store.clientId(),
        entity = ENTITY,
        entityId = entityId,
        op = op,
        baseVersion = baseVersion,
        payloadJson = payloadJson,
        createdAt = createdAt,
    )

    private data class CleanAccount(
        val name: String,
        val type: String,
        val currency: String,
        val institution: String?,
        val openingBalanceMinor: Long,
    )

    private fun normalize(input: AccountInput): CleanAccount {
        val name = input.name.trim()
        if (name.length !in 1..NAME_MAX) {
            throw IllegalArgumentException("Name must be 1 to $NAME_MAX characters")
        }
        val type = input.type.trim()
        if (type !in ACCOUNT_TYPES) {
            throw IllegalArgumentException("Choose a valid account type")
        }
        val currency = input.currency.trim().uppercase(Locale.ROOT)
        if (currency.length !in 3..10 || !currency.all { it in 'A'..'Z' || it in '0'..'9' }) {
            throw IllegalArgumentException("Currency must be a 3-10 character uppercase code")
        }
        val institution = input.institution?.trim()?.takeIf { it.isNotEmpty() }
        if (institution != null && institution.length > INSTITUTION_MAX) {
            throw IllegalArgumentException(
                "Institution must be $INSTITUTION_MAX characters or fewer",
            )
        }
        return CleanAccount(
            name = name,
            type = type,
            currency = currency,
            institution = institution,
            openingBalanceMinor = input.openingBalanceMinor,
        )
    }

    private fun CleanAccount.createPayload(archived: Boolean = false) = AccountCreatePayload(
        name = name,
        type = type,
        currency = currency,
        institution = institution,
        openingBalanceMinor = openingBalanceMinor,
        archived = archived,
    )

    private fun CleanAccount.updatePayload(): String = buildJsonObject {
        put("name", name)
        put("type", type)
        put("currency", currency)
        if (institution == null) put("institution", JsonNull) else put("institution", institution)
        put("opening_balance_minor", openingBalanceMinor)
    }.toString()

    private fun mergeUpdatePayload(existingJson: String, clean: CleanAccount): String {
        val existing = parseObject(existingJson)
        return buildJsonObject {
            put("name", clean.name)
            put("type", clean.type)
            put("currency", clean.currency)
            if (clean.institution == null) {
                put("institution", JsonNull)
            } else {
                put("institution", clean.institution)
            }
            put("opening_balance_minor", clean.openingBalanceMinor)
            existing["archived"]?.let { put("archived", it) }
        }.toString()
    }

    private fun mergeArchived(existingJson: String, archived: Boolean): String {
        val existing = parseObject(existingJson)
        return buildJsonObject {
            existing.forEach { (key, value) ->
                if (key != "archived") put(key, value)
            }
            put("archived", archived)
        }.toString()
    }

    private fun archivedPayload(archived: Boolean): String = buildJsonObject {
        put("archived", archived)
    }.toString()

    private fun parseObject(json: String): JsonObject =
        runCatching { Json.parseToJsonElement(json) as? JsonObject }.getOrNull()
            ?: JsonObject(emptyMap())

    companion object {
        const val ENTITY = "account"
        const val OP_CREATE = "create"
        const val OP_UPDATE = "update"

        const val NAME_MAX = 120
        const val INSTITUTION_MAX = 120

        const val NOT_FOUND_MESSAGE = "Account not found"
        const val DELETED_MESSAGE = "This account was deleted"
        const val CONFLICT_MESSAGE = "Resolve the conflict on this account first"
        const val CURRENCY_CHANGE_MESSAGE =
            "Cannot change the currency of an account that has transactions"

        /** Explicit nulls and defaults so the payload matches AccountCreate. */
        internal val PayloadJson = Json {
            explicitNulls = true
            encodeDefaults = true
        }
    }
}

@Serializable
private data class AccountCreatePayload(
    val name: String,
    val type: String,
    val currency: String,
    val institution: String? = null,
    @SerialName("opening_balance_minor") val openingBalanceMinor: Long = 0,
    val archived: Boolean = false,
)
