package com.artur282.fin.data.local

import com.artur282.fin.BuildConfig
import com.artur282.fin.data.auth.ProfileStore
import com.artur282.fin.data.db.AccountEntity
import com.artur282.fin.data.db.BudgetEntity
import com.artur282.fin.data.db.CategoryEntity
import com.artur282.fin.data.db.FxRateEntity
import com.artur282.fin.data.db.GoalEntity
import com.artur282.fin.data.db.LedgerReplacement
import com.artur282.fin.data.db.LocalStore
import com.artur282.fin.data.db.OutboxMutationEntity
import com.artur282.fin.data.db.SubscriptionEntity
import com.artur282.fin.data.db.TransactionEntity
import java.io.InputStream
import java.time.Instant
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** The document a local profile saves, or a typed refusal (S1, S5). */
sealed interface BackupExport {
    data class Exported(
        val fileName: String,
        val document: String,
        val counts: BackupCounts,
    ) : BackupExport

    data class Refused(val message: String) : BackupExport
}

/** The result of replacing the ledger with a validated backup (S4). */
sealed interface BackupRestore {
    data object Restored : BackupRestore

    data class Refused(val message: String) : BackupRestore
}

/**
 * Local backup and restore without a server (ADR 0008).
 *
 * Export reads the seven mirrors in the server projection and normalizes the
 * version to at least 1. Restore trusts nothing from the file: [inspect]
 * validates the whole document first, and [restore] replaces the ledger, the
 * outbox and the cursor in one Room transaction. A failed replace leaves the
 * previous ledger, outbox, cursor, conflicts and profile untouched.
 *
 * Both operations are local-profile-only: a server profile keeps the server
 * export and the sync contract (S5).
 */
class LocalBackupRepository(
    private val store: LocalStore,
    private val profiles: ProfileStore,
    private val appVersion: String = BuildConfig.VERSION_NAME,
    private val now: () -> Instant = { Instant.now() },
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
    private val newMutationId: () -> String = { UUID.randomUUID().toString() },
) {

    /** `fin-backup-YYYY-MM-DD.json` for the current UTC day. */
    fun suggestedFileName(): String = LocalBackupFormat.fileName(utcDate(now()))

    fun inspect(bytes: ByteArray, passphrase: String? = null): BackupInspection =
        LocalBackupFormat.parse(bytes, passphrase)

    fun inspect(input: InputStream, passphrase: String? = null): BackupInspection =
        input.use { LocalBackupFormat.parse(it, passphrase) }

    suspend fun export(passphrase: String? = null): BackupExport {
        val profile = profiles.localProfile()
            ?: return BackupExport.Refused(SERVER_PROFILE)
        val instant = now()
        val ledger = BackupLedger(
            exportedAt = instant.truncatedTo(ChronoUnit.SECONDS).toString(),
            appVersion = appVersion,
            baseCurrency = profile.baseCurrency,
            accounts = store.allAccounts().backupOrder({ it.createdAt }, { it.id }),
            categories = store.activeCategories().backupOrder({ it.createdAt }, { it.id }),
            transactions = store.allTransactions().backupOrder({ it.createdAt }, { it.id }),
            subscriptions = store.allSubscriptions().backupOrder({ it.createdAt }, { it.id }),
            budgets = store.allBudgets().backupOrder({ it.createdAt }, { it.id }),
            goals = store.allGoals().backupOrder({ it.createdAt }, { it.id }),
            fxRates = store.allFxRates().backupOrder({ it.createdAt }, { it.id }),
        )
        val plaintext = LocalBackupFormat.encode(ledger, profile.profileId)
        val plaintextBytes = plaintext.toByteArray(Charsets.UTF_8)
        val tooLarge = "The backup would be larger than ${LocalBackupFormat.MAX_SIZE_LABEL}; " +
            "remove some rows and export again"
        if (plaintextBytes.size > LocalBackupFormat.MAX_BYTES) {
            return BackupExport.Refused(tooLarge)
        }
        val passphraseValue = passphrase.orEmpty()
        val document = if (passphraseValue.isEmpty()) {
            plaintext
        } else {
            LocalBackupEncryption.encrypt(plaintextBytes, passphraseValue)
                .toString(Charsets.UTF_8)
        }
        if (document.toByteArray(Charsets.UTF_8).size > LocalBackupFormat.MAX_BYTES) {
            return BackupExport.Refused(tooLarge)
        }
        return BackupExport.Exported(
            fileName = LocalBackupFormat.fileName(utcDate(instant)),
            document = document,
            counts = ledger.counts,
        )
    }

    suspend fun restore(ledger: BackupLedger): BackupRestore {
        val profile = profiles.localProfile()
            ?: return BackupRestore.Refused(SERVER_PROFILE)
        val previous = profile
        return try {
            // A child category must be queued after its parent so a later
            // connect-to-empty-server upload satisfies the server's parent
            // validation, matching the desktop restore (order_categories).
            val ordered = ledger.copy(categories = ledger.categories.parentFirst())
            // Adopt the backup currency before the ledger transaction. If the
            // ledger fails, the previous profile is restored; if this write
            // fails, the ledger is never touched.
            profiles.saveLocalProfile(profile.copy(baseCurrency = ledger.baseCurrency))
            try {
                store.replaceLedger(
                    LedgerReplacement(
                        accounts = ordered.accounts,
                        categories = ordered.categories,
                        transactions = ordered.transactions,
                        subscriptions = ordered.subscriptions,
                        budgets = ordered.budgets,
                        goals = ordered.goals,
                        outbox = ordered.toOutbox(store.clientId()),
                        fxRates = ordered.fxRates,
                    ),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                runCatching { profiles.saveLocalProfile(previous) }
                throw e
            }
            BackupRestore.Restored
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            BackupRestore.Refused(e.message ?: RESTORE_FAILED)
        }
    }

    private fun utcDate(instant: Instant) = instant.atZone(ZoneOffset.UTC).toLocalDate()

    private fun <T> List<T>.backupOrder(createdAt: (T) -> String?, id: (T) -> String): List<T> =
        sortedWith(compareBy({ createdAt(it) ?: "" }, { id(it) }))

    /**
     * Orders categories parent-first while keeping the file order otherwise.
     * The parser already rejects missing parents and cycles, so an unplaceable
     * row can only come from a hand-built ledger and refuses the restore.
     */
    private fun List<CategoryEntity>.parentFirst(): List<CategoryEntity> {
        val remaining = toMutableList()
        val ordered = ArrayList<CategoryEntity>(size)
        val placed = HashSet<String>(size)
        while (remaining.isNotEmpty()) {
            val iterator = remaining.iterator()
            var progressed = false
            while (iterator.hasNext()) {
                val row = iterator.next()
                val parentId = row.parentId
                if (parentId == null || parentId in placed) {
                    iterator.remove()
                    placed.add(row.id)
                    ordered.add(row)
                    progressed = true
                }
            }
            if (!progressed) {
                throw IllegalStateException(
                    "The backup categories have a missing parent or a cycle",
                )
            }
        }
        return ordered
    }

    /**
     * One create per restored row (A4): a later connect-to-empty-server upload
     * pushes the restored ledger through the normal outbox path. The payload is
     * the server create schema only; ids and versions travel in the mutation.
     * An archived account carries `archived: true` so the server restores its
     * archived state on upload instead of creating it active.
     */
    private fun BackupLedger.toOutbox(clientId: String): List<OutboxMutationEntity> {
        val stamp = nowMillis()
        var order = 0
        fun create(entity: String, entityId: String, payload: String): OutboxMutationEntity =
            OutboxMutationEntity(
                mutationId = newMutationId(),
                clientId = clientId,
                entity = entity,
                entityId = entityId,
                op = OP_CREATE,
                baseVersion = 0,
                payloadJson = payload,
                createdAt = stamp + order++,
            )

        return buildList {
            accounts.forEach { add(create(ENTITY_ACCOUNT, it.id, it.toCreatePayload())) }
            categories.forEach { add(create(ENTITY_CATEGORY, it.id, it.toCreatePayload())) }
            // Linked transfer legs are uploaded by POST /v1/transfers during connect,
            // never as unlinked transaction creates in the outbox.
            transactions.filter { it.transferId == null }
                .forEach { add(create(ENTITY_TRANSACTION, it.id, it.toCreatePayload())) }
            subscriptions.forEach { add(create(ENTITY_SUBSCRIPTION, it.id, it.toCreatePayload())) }
            budgets.forEach { add(create(ENTITY_BUDGET, it.id, it.toCreatePayload())) }
            goals.forEach { add(create(ENTITY_GOAL, it.id, it.toCreatePayload())) }
            fxRates.forEach { add(create(ENTITY_FX_RATE, it.id, it.toCreatePayload())) }
        }
    }

    private companion object {
        const val ENTITY_ACCOUNT = "account"
        const val ENTITY_CATEGORY = "category"
        const val ENTITY_TRANSACTION = "transaction"
        const val ENTITY_SUBSCRIPTION = "subscription"
        const val ENTITY_BUDGET = "budget"
        const val ENTITY_GOAL = "goal"
        const val ENTITY_FX_RATE = "fx_rate"
        const val OP_CREATE = "create"

        const val SERVER_PROFILE =
            "Local backups are a local-profile feature. This device uses a server: " +
                "use the server export in Settings instead."
        const val RESTORE_FAILED = "The ledger could not be restored"
    }
}

private fun AccountEntity.toCreatePayload(): String = PayloadJson.encodeToString(
    BackupAccountPayload(
        name = name,
        type = type,
        currency = currency,
        institution = institution,
        openingBalanceMinor = openingBalanceMinor,
        archived = archivedAt != null,
    ),
)

private fun CategoryEntity.toCreatePayload(): String = PayloadJson.encodeToString(
    BackupCategoryPayload(
        name = name,
        kind = kind,
        parentId = parentId,
        color = color,
        bucket = bucket,
    ),
)

private fun TransactionEntity.toCreatePayload(): String = PayloadJson.encodeToString(
    BackupTransactionPayload(
        accountId = accountId,
        date = date,
        amountMinor = amountMinor,
        currency = currency,
        counterparty = counterparty,
        description = description,
        categoryId = categoryId,
        notes = notes,
        source = source,
        externalId = externalId,
    ),
)

private fun SubscriptionEntity.toCreatePayload(): String = PayloadJson.encodeToString(
    BackupSubscriptionPayload(
        merchant = merchant,
        amountMinor = amountMinor,
        currency = currency,
        cadence = cadence,
        nextRenewal = nextRenewal,
        status = status,
        confidence = confidence,
        direction = direction,
    ),
)

private fun BudgetEntity.toCreatePayload(): String = PayloadJson.encodeToString(
    BackupBudgetPayload(
        categoryId = categoryId,
        period = period,
        amountMinor = amountMinor,
        currency = currency,
        rollover = rollover,
    ),
)

private fun GoalEntity.toCreatePayload(): String = PayloadJson.encodeToString(
    BackupGoalPayload(
        name = name,
        targetMinor = targetMinor,
        currency = currency,
        targetDate = targetDate,
        accountId = accountId,
        priority = priority,
    ),
)

private fun FxRateEntity.toCreatePayload(): String = PayloadJson.encodeToString(
    BackupFxRatePayload(
        fromCurrency = fromCurrency,
        toCurrency = toCurrency,
        rateDate = rateDate,
        rateMicros = rateMicros,
        source = source,
    ),
)

/** Explicit nulls and defaults so every payload is the full create schema. */
private val PayloadJson = Json {
    explicitNulls = true
    encodeDefaults = true
}

@Serializable
private data class BackupAccountPayload(
    val name: String,
    val type: String,
    val currency: String,
    val institution: String? = null,
    @SerialName("opening_balance_minor") val openingBalanceMinor: Long = 0,
    val archived: Boolean = false,
)

@Serializable
private data class BackupCategoryPayload(
    val name: String,
    val kind: String,
    @SerialName("parent_id") val parentId: String? = null,
    val color: String? = null,
    val bucket: String? = null,
)

@Serializable
private data class BackupTransactionPayload(
    @SerialName("account_id") val accountId: String,
    val date: String,
    @SerialName("amount_minor") val amountMinor: Long,
    val currency: String,
    val counterparty: String? = null,
    val description: String? = null,
    @SerialName("category_id") val categoryId: String? = null,
    val notes: String? = null,
    val source: String,
    @SerialName("external_id") val externalId: String? = null,
)

@Serializable
private data class BackupSubscriptionPayload(
    val merchant: String,
    @SerialName("amount_minor") val amountMinor: Long,
    val currency: String,
    val cadence: String,
    @SerialName("next_renewal") val nextRenewal: String,
    val status: String,
    val confidence: Int,
    val direction: String = "expense",
)

@Serializable
private data class BackupBudgetPayload(
    @SerialName("category_id") val categoryId: String? = null,
    val period: String,
    @SerialName("amount_minor") val amountMinor: Long,
    val currency: String,
    val rollover: Boolean,
)

@Serializable
private data class BackupGoalPayload(
    val name: String,
    @SerialName("target_minor") val targetMinor: Long,
    val currency: String,
    @SerialName("target_date") val targetDate: String,
    @SerialName("account_id") val accountId: String? = null,
    val priority: Int = 100,
)

@Serializable
private data class BackupFxRatePayload(
    @SerialName("from_currency") val fromCurrency: String,
    @SerialName("to_currency") val toCurrency: String,
    @SerialName("rate_date") val rateDate: String,
    @SerialName("rate_micros") val rateMicros: Long,
    val source: String = "manual",
)
