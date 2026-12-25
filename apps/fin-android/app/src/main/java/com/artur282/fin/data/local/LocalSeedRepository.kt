package com.artur282.fin.data.local

import com.artur282.fin.data.db.AccountEntity
import com.artur282.fin.data.db.CategoryEntity
import com.artur282.fin.data.db.LocalStore
import com.artur282.fin.data.db.OutboxMutationEntity
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.Instant
import java.util.Locale
import java.util.UUID

/** The starter rows a fresh local ledger gets (S3). */
fun interface LedgerSeeder {
    /** True when this call created the rows; false when the ledger already had data. */
    suspend fun seedIfEmpty(baseCurrency: String): Boolean

    /**
     * Keeps the untouched starter Cash account aligned with the onboarding
     * default currency. Once the ledger has transactions or more accounts,
     * currencies stay untouched.
     */
    suspend fun syncStarterCurrency(currency: String): Boolean = false
}

/**
 * Seeds one `Cash` account and the seven starter categories in a single Room
 * transaction, each row paired with the create mutation that uploads it.
 *
 * The rows are indistinguishable from a user's own local creates: same outbox
 * shape, same base version 0. A second call is a no-op and a ledger with any
 * row is never seeded over.
 */
class LocalSeedRepository(
    private val store: LocalStore,
    private val now: () -> String = { Instant.now().toString() },
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
    private val newId: () -> String = { UUID.randomUUID().toString() },
) : LedgerSeeder {

    override suspend fun seedIfEmpty(baseCurrency: String): Boolean = store.inTransaction {
        if (!store.ledgerIsEmpty()) return@inTransaction false
        val currency = baseCurrency.trim().uppercase(Locale.ROOT)
        val stamp = now()

        val account = AccountEntity(
            id = newId(),
            name = CASH_ACCOUNT,
            type = CASH_TYPE,
            currency = currency,
            institution = null,
            openingBalanceMinor = 0,
            archivedAt = null,
            version = LOCAL_VERSION,
            createdAt = stamp,
            updatedAt = stamp,
            deletedAt = null,
        )
        store.putAccount(account)
        queueCreate(
            entity = ENTITY_ACCOUNT,
            entityId = account.id,
            payload = PayloadJson.encodeToString(
                AccountCreatePayload(
                    name = account.name,
                    type = account.type,
                    currency = account.currency,
                ),
            ),
        )

        STARTER_CATEGORIES.forEach { (name, kind) ->
            val category = CategoryEntity(
                id = newId(),
                parentId = null,
                name = name,
                kind = kind,
                color = null,
                version = LOCAL_VERSION,
                createdAt = stamp,
                updatedAt = stamp,
                deletedAt = null,
            )
            store.putCategory(category)
            queueCreate(
                entity = ENTITY_CATEGORY,
                entityId = category.id,
                payload = PayloadJson.encodeToString(
                    CategoryCreatePayload(name = category.name, kind = category.kind),
                ),
            )
        }
        true
    }

    override suspend fun syncStarterCurrency(currency: String): Boolean = store.inTransaction {
        val value = currency.trim().uppercase(Locale.ROOT)
        val accounts = store.allAccounts()
        if (accounts.size != 1) return@inTransaction false
        val account = accounts.single()
        if (account.name != CASH_ACCOUNT || account.currency == value) return@inTransaction false
        if (store.allTransactions().isNotEmpty()) return@inTransaction false
        val stamp = now()
        store.putAccount(account.copy(currency = value, updatedAt = stamp))
        store.outboxForEntity(account.id)
            .filter {
                it.entity == ENTITY_ACCOUNT &&
                    it.op == OP_CREATE &&
                    it.state == OutboxMutationEntity.STATE_PENDING
            }
            .forEach { mutation ->
                store.putOutbox(
                    mutation.copy(
                        payloadJson = PayloadJson.encodeToString(
                            AccountCreatePayload(
                                name = account.name,
                                type = account.type,
                                currency = value,
                            ),
                        ),
                    ),
                )
            }
        true
    }

    private suspend fun queueCreate(entity: String, entityId: String, payload: String) {
        store.putOutbox(
            OutboxMutationEntity(
                mutationId = newId(),
                clientId = store.clientId(),
                entity = entity,
                entityId = entityId,
                op = OP_CREATE,
                baseVersion = 0,
                payloadJson = payload,
                createdAt = nowMillis(),
            ),
        )
    }

    companion object {
        const val CASH_ACCOUNT = "Cash"
        const val CASH_TYPE = "cash"
        const val ENTITY_ACCOUNT = "account"
        const val ENTITY_CATEGORY = "category"
        const val OP_CREATE = "create"

        /** Local creates start at 0; the server assigns 1 when it applies them. */
        const val LOCAL_VERSION = 0

        val STARTER_CATEGORIES: List<Pair<String, String>> = listOf(
            "Salary" to "income",
            "Rent" to "expense",
            "Groceries" to "expense",
            "Transport" to "expense",
            "Utilities" to "expense",
            "Entertainment" to "expense",
            "Transfer" to "transfer",
        )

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

@Serializable
private data class CategoryCreatePayload(
    val name: String,
    val kind: String,
    @SerialName("parent_id") val parentId: String? = null,
    val color: String? = null,
)
