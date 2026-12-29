package com.artur282.fin.data.local

import com.artur282.fin.data.db.AccountEntity
import com.artur282.fin.data.db.BudgetEntity
import com.artur282.fin.data.db.CategoryEntity
import com.artur282.fin.data.db.FxRateEntity
import com.artur282.fin.data.db.GoalEntity
import com.artur282.fin.data.db.SubscriptionEntity
import com.artur282.fin.data.db.TransactionEntity
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** How many rows of each entity a backup holds; the restore preview shows it. */
data class BackupCounts(
    val accounts: Int = 0,
    val categories: Int = 0,
    val transactions: Int = 0,
    val subscriptions: Int = 0,
    val budgets: Int = 0,
    val goals: Int = 0,
    val fxRates: Int = 0,
) {
    val total: Int
        get() = accounts + categories + transactions + subscriptions + budgets + goals + fxRates
}

/** English copy shared by the restore preview, the notice and the tests. */
fun BackupCounts.summary(): String = listOf(
    Triple(accounts, "account", "accounts"),
    Triple(categories, "category", "categories"),
    Triple(transactions, "transaction", "transactions"),
    Triple(subscriptions, "subscription", "subscriptions"),
    Triple(budgets, "budget", "budgets"),
    Triple(goals, "goal", "goals"),
    Triple(fxRates, "fx rate", "fx rates"),
).joinToString(", ") { (count, singular, plural) ->
    "$count ${if (count == 1) singular else plural}"
}

/**
 * A validated backup, ready to replace the local ledger (S1, S2, S4).
 *
 * [baseCurrency] is adopted on restore; the document's own profile id is not,
 * because the device identity stays device-specific (assumption A2).
 */
data class BackupLedger(
    val exportedAt: String,
    val appVersion: String,
    val baseCurrency: String,
    val accounts: List<AccountEntity> = emptyList(),
    val categories: List<CategoryEntity> = emptyList(),
    val transactions: List<TransactionEntity> = emptyList(),
    val subscriptions: List<SubscriptionEntity> = emptyList(),
    val budgets: List<BudgetEntity> = emptyList(),
    val goals: List<GoalEntity> = emptyList(),
    val fxRates: List<FxRateEntity> = emptyList(),
    /** True when the document was decrypted from a v2 envelope (S1). */
    val encrypted: Boolean = false,
) {
    val counts: BackupCounts
        get() = BackupCounts(
            accounts = accounts.size,
            categories = categories.size,
            transactions = transactions.size,
            subscriptions = subscriptions.size,
            budgets = budgets.size,
            goals = goals.size,
            fxRates = fxRates.size,
        )
}

/** The outcome of reading a file: a validated ledger or a typed refusal (S3). */
sealed interface BackupInspection {
    data class Ready(val ledger: BackupLedger) : BackupInspection

    /** [message] names the offending path and row; it is shown verbatim. */
    data class Invalid(val message: String) : BackupInspection

    /** AES-GCM rejected the passphrase or the ciphertext was tampered with. */
    data class WrongPassphrase(val message: String) : BackupInspection
}

/**
 * The v1 local-backup envelope (ADR 0008), shared by Android and desktop.
 *
 * The file is plaintext JSON with the server's `*Out` projection in
 * snake_case, the profile base currency and the seven synced entities. It
 * carries no tokens, no tombstones and no `user` object, so it restores on
 * either client. Older backups without `fx_rates` restore with no FX rates.
 */
object LocalBackupFormat {

    const val APP = "fin"
    const val KIND = "fin-local-backup"
    const val SCHEMA_VERSION = 1

    private const val BYTES_PER_MIB = 1024 * 1024

    /** The hard cap checked before any parsing (S3). */
    const val MAX_SIZE_MIB = 10
    const val MAX_BYTES = MAX_SIZE_MIB * BYTES_PER_MIB
    const val MAX_SIZE_LABEL = "$MAX_SIZE_MIB MiB"

    const val OFFERED_MIME_TYPE = "application/json"

    fun fileName(date: LocalDate = LocalDate.now(ZoneOffset.UTC)): String =
        "fin-backup-$date.json"

    fun tooLarge(): String =
        "The file is larger than $MAX_SIZE_LABEL and cannot be restored"

    /**
     * S3: reject before the ledger is touched. A v2 envelope is decrypted with
     * [passphrase] and then validated as its inner v1 document; a v1 plaintext
     * document ignores an unused passphrase.
     */
    fun parse(bytes: ByteArray, passphrase: String? = null): BackupInspection {
        if (bytes.size > MAX_BYTES) return BackupInspection.Invalid(tooLarge())
        return LocalBackupParser.parse(bytes, passphrase)
    }

    fun parse(input: InputStream, passphrase: String? = null): BackupInspection {
        val bytes = readCapped(input) ?: return BackupInspection.Invalid(tooLarge())
        return parse(bytes, passphrase)
    }

    /** Reads at most [MAX_BYTES]; null means the stream is over the cap. */
    fun readCapped(input: InputStream): ByteArray? {
        val buffer = ByteArrayOutputStream()
        val chunk = ByteArray(64 * 1024)
        var total = 0
        while (true) {
            val read = input.read(chunk)
            if (read < 0) break
            total += read
            if (total > MAX_BYTES) return null
            buffer.write(chunk, 0, read)
        }
        return buffer.toByteArray()
    }

    /** The document the user saves. [profileId] is the device profile id. */
    fun encode(ledger: BackupLedger, profileId: String): String = buildJsonObject {
        put("app", APP)
        put("kind", KIND)
        put("schema_version", SCHEMA_VERSION)
        put("exported_at", ledger.exportedAt)
        put("app_version", ledger.appVersion)
        put(
            "profile",
            buildJsonObject {
                put("profile_id", profileId)
                put("base_currency", ledger.baseCurrency)
            },
        )
        val stamp = ledger.exportedAt
        put("accounts", JsonArray(ledger.accounts.map { it.toBackupJson(stamp) }))
        put("categories", JsonArray(ledger.categories.map { it.toBackupJson(stamp) }))
        put("transactions", JsonArray(ledger.transactions.map { it.toBackupJson(stamp) }))
        put("subscriptions", JsonArray(ledger.subscriptions.map { it.toBackupJson(stamp) }))
        put("budgets", JsonArray(ledger.budgets.map { it.toBackupJson(stamp) }))
        put("goals", JsonArray(ledger.goals.map { it.toBackupJson(stamp) }))
        put("fx_rates", JsonArray(ledger.fxRates.map { it.toBackupJson(stamp) }))
    }.toString()

    /** Android rows may hold 0; the file and every restore use at least 1. */
    fun portableVersion(version: Int): Int = if (version < 1) 1 else version
}

// Every row mirrors the server projection: the id, the entity fields, the
// version and both timestamps, with explicit nulls. deleted_at is never
// written, and a local row without a stamp borrows the export time so the
// document always satisfies its own contract.

private fun AccountEntity.toBackupJson(stamp: String) = buildJsonObject {
    put("id", id)
    put("name", name)
    put("type", type)
    put("currency", currency)
    put("institution", institution)
    put("opening_balance_minor", openingBalanceMinor)
    put("archived_at", archivedAt)
    put("version", LocalBackupFormat.portableVersion(version))
    put("created_at", createdAt ?: stamp)
    put("updated_at", updatedAt ?: createdAt ?: stamp)
}

private fun CategoryEntity.toBackupJson(stamp: String) = buildJsonObject {
    put("id", id)
    put("parent_id", parentId)
    put("name", name)
    put("kind", kind)
    put("color", color)
    put("bucket", bucket)
    put("version", LocalBackupFormat.portableVersion(version))
    put("created_at", createdAt ?: stamp)
    put("updated_at", updatedAt ?: createdAt ?: stamp)
}

private fun TransactionEntity.toBackupJson(stamp: String) = buildJsonObject {
    put("id", id)
    put("account_id", accountId)
    put("date", date)
    put("amount_minor", amountMinor)
    put("currency", currency)
    put("counterparty", counterparty)
    put("description", description)
    put("category_id", categoryId)
    put("notes", notes)
    put("source", source)
    put("external_id", externalId)
    put("transfer_id", transferId)
    put("version", LocalBackupFormat.portableVersion(version))
    put("created_at", createdAt ?: stamp)
    put("updated_at", updatedAt ?: createdAt ?: stamp)
}

private fun SubscriptionEntity.toBackupJson(stamp: String) = buildJsonObject {
    put("id", id)
    put("merchant", merchant)
    put("amount_minor", amountMinor)
    put("currency", currency)
    put("cadence", cadence)
    put("next_renewal", nextRenewal)
    put("status", status)
    put("confidence", confidence)
    put("direction", direction)
    put("version", LocalBackupFormat.portableVersion(version))
    put("created_at", createdAt ?: stamp)
    put("updated_at", updatedAt ?: createdAt ?: stamp)
}

private fun BudgetEntity.toBackupJson(stamp: String) = buildJsonObject {
    put("id", id)
    put("category_id", categoryId)
    put("period", period)
    put("amount_minor", amountMinor)
    put("currency", currency)
    put("rollover", rollover)
    put("version", LocalBackupFormat.portableVersion(version))
    put("created_at", createdAt ?: stamp)
    put("updated_at", updatedAt ?: createdAt ?: stamp)
}

private fun GoalEntity.toBackupJson(stamp: String) = buildJsonObject {
    put("id", id)
    put("name", name)
    put("target_minor", targetMinor)
    put("currency", currency)
    put("target_date", targetDate)
    put("account_id", accountId)
    put("priority", priority)
    put("version", LocalBackupFormat.portableVersion(version))
    put("created_at", createdAt ?: stamp)
    put("updated_at", updatedAt ?: createdAt ?: stamp)
}

private fun FxRateEntity.toBackupJson(stamp: String) = buildJsonObject {
    put("id", id)
    put("from_currency", fromCurrency)
    put("to_currency", toCurrency)
    put("rate_date", rateDate)
    put("rate_micros", rateMicros)
    put("source", source)
    put("version", LocalBackupFormat.portableVersion(version))
    put("created_at", createdAt ?: stamp)
    put("updated_at", updatedAt ?: createdAt ?: stamp)
}
