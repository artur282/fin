package com.artur282.fin.data.local

import com.artur282.fin.data.db.AccountEntity
import com.artur282.fin.data.db.BudgetEntity
import com.artur282.fin.data.db.CategoryEntity
import com.artur282.fin.data.db.FxRateEntity
import com.artur282.fin.data.db.GoalEntity
import com.artur282.fin.data.db.SubscriptionEntity
import com.artur282.fin.data.db.TransactionEntity
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.security.GeneralSecurityException
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull

/**
 * S3: the whole document is validated before the ledger is touched. Every
 * refusal names the offending path and row (`accounts[2].currency`), so the
 * user can fix the file instead of guessing.
 */
internal object LocalBackupParser {

    private class Rejected(message: String) : Exception(message)

    private class WrongPassphrase : Exception(LocalBackupEncryption.WRONG_PASSPHRASE)

    private val CURRENCY = Regex("[A-Z0-9]{3,10}")
    private val ACCOUNT_TYPES = setOf(
        "checking",
        "savings",
        "cash",
        "credit_card",
        "loan",
        "other",
    )
    private val CATEGORY_KINDS = setOf("income", "expense", "transfer")
    private val CADENCES = setOf("weekly", "monthly", "quarterly", "yearly")
    private val SUBSCRIPTION_STATUSES = setOf("detected", "confirmed", "ignored", "cancelled")
    private val BUDGET_PERIODS = setOf("month", "quarter", "year")

    fun parse(bytes: ByteArray, passphrase: String? = null): BackupInspection = try {
        val root = decode(bytes)
        if (isEncryptedEnvelope(root)) {
            val plaintext = decryptEnvelope(root, passphrase)
            if (plaintext.size > LocalBackupFormat.MAX_BYTES) {
                throw Rejected(LocalBackupFormat.tooLarge())
            }
            BackupInspection.Ready(read(decode(plaintext), encrypted = true))
        } else {
            BackupInspection.Ready(read(root, encrypted = false))
        }
    } catch (e: Rejected) {
        BackupInspection.Invalid(e.message ?: NOT_A_BACKUP)
    } catch (e: WrongPassphrase) {
        BackupInspection.WrongPassphrase(e.message ?: LocalBackupEncryption.WRONG_PASSPHRASE)
    }

    // --- envelope ---------------------------------------------------------

    private fun isEncryptedEnvelope(root: JsonObject): Boolean {
        val version = (root["schema_version"] as? JsonPrimitive)
            ?.takeIf { !it.isString }
            ?.longOrNull
        return version == LocalBackupEncryption.ENVELOPE_SCHEMA_VERSION.toLong() ||
            root.containsKey("encryption") ||
            root.containsKey("ciphertext")
    }

    private fun decryptEnvelope(root: JsonObject, passphrase: String?): ByteArray {
        if (requireString(root, "", "kind") != LocalBackupFormat.KIND) {
            throw Rejected("kind must be \"${LocalBackupFormat.KIND}\"")
        }
        val schemaVersion = requireLong(root, "", "schema_version")
        if (schemaVersion != LocalBackupEncryption.ENVELOPE_SCHEMA_VERSION.toLong()) {
            throw Rejected(
                "schema_version must be ${LocalBackupEncryption.ENVELOPE_SCHEMA_VERSION}; " +
                    "this file is version $schemaVersion",
            )
        }
        val encryption = root["encryption"] as? JsonObject
            ?: throw Rejected(
                if (root.containsKey("encryption")) {
                    "encryption must be an object"
                } else {
                    "schema_version 2 requires an encryption object"
                },
            )
        if (requireString(encryption, "encryption", "alg") != LocalBackupEncryption.ALG) {
            throw Rejected(
                "encryption.alg must be \"${LocalBackupEncryption.ALG}\"",
            )
        }
        if (requireString(encryption, "encryption", "kdf") != LocalBackupEncryption.KDF) {
            throw Rejected(
                "encryption.kdf must be \"${LocalBackupEncryption.KDF}\"",
            )
        }
        val iterations = requireLong(encryption, "encryption", "iterations")
        if (iterations != LocalBackupEncryption.ITERATIONS.toLong()) {
            throw Rejected(
                "encryption.iterations must be ${LocalBackupEncryption.ITERATIONS}",
            )
        }
        val salt = decodeBase64(
            requireString(encryption, "encryption", "salt"),
            "encryption.salt",
        )
        if (salt.size != LocalBackupEncryption.SALT_BYTES) {
            throw Rejected(
                "encryption.salt must be ${LocalBackupEncryption.SALT_BYTES} bytes " +
                    "of standard base64",
            )
        }
        val nonce = decodeBase64(
            requireString(encryption, "encryption", "nonce"),
            "encryption.nonce",
        )
        if (nonce.size != LocalBackupEncryption.NONCE_BYTES) {
            throw Rejected(
                "encryption.nonce must be ${LocalBackupEncryption.NONCE_BYTES} bytes " +
                    "of standard base64",
            )
        }
        val ciphertext = decodeBase64(
            requireString(root, "", "ciphertext"),
            "ciphertext",
        )
        if (ciphertext.isEmpty()) throw Rejected("ciphertext must not be empty")
        if (passphrase.isNullOrEmpty()) throw Rejected(ENCRYPTED_NEEDS_PASSPHRASE)

        return try {
            LocalBackupEncryption.decrypt(salt, nonce, ciphertext, passphrase)
        } catch (e: LocalBackupEncryption.WrongPassphrase) {
            throw WrongPassphrase()
        } catch (e: GeneralSecurityException) {
            throw Rejected(DECRYPT_FAILED)
        }
    }

    private fun decodeBase64(value: String, path: String): ByteArray =
        LocalBackupEncryption.decodeBase64(value)
            ?: throw Rejected("$path must be standard base64")

    private fun decode(bytes: ByteArray): JsonObject {
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (e: CharacterCodingException) {
            throw Rejected("The file is not valid UTF-8")
        }
        val element = try {
            Json.parseToJsonElement(text)
        } catch (e: Exception) {
            throw Rejected("The file is not valid JSON")
        }
        return element as? JsonObject ?: throw Rejected(NOT_A_BACKUP)
    }

    private fun read(root: JsonObject, encrypted: Boolean): BackupLedger {
        // A server /v1/export carries a user object and no profile (S3).
        if (root.containsKey("user")) throw Rejected(SERVER_EXPORT)
        if (requireString(root, "", "app") != LocalBackupFormat.APP) {
            throw Rejected("app must be \"${LocalBackupFormat.APP}\"")
        }
        if (requireString(root, "", "kind") != LocalBackupFormat.KIND) {
            throw Rejected("kind must be \"${LocalBackupFormat.KIND}\"")
        }
        val schemaVersion = requireLong(root, "", "schema_version")
        if (schemaVersion != LocalBackupFormat.SCHEMA_VERSION.toLong()) {
            throw Rejected(
                "schema_version must be ${LocalBackupFormat.SCHEMA_VERSION}; " +
                    "this file is version $schemaVersion",
            )
        }
        val exportedAt = requireInstant(root, "", "exported_at")
        val appVersion = requireString(root, "", "app_version")

        val profile = root["profile"] as? JsonObject ?: throw Rejected("profile is missing")
        canonicalId(profile, "profile", "profile_id")
        val baseCurrency = currency(profile, "profile", "base_currency")

        val seen = HashMap<String, String>()

        val accounts = rows(root, "accounts").map { (path, row) ->
            rejectTombstone(row, path)
            path to account(row, path).also { claim(seen, it.id, path) }
        }
        val categories = rows(root, "categories").map { (path, row) ->
            rejectTombstone(row, path)
            path to category(row, path).also { claim(seen, it.id, path) }
        }
        val transactions = rows(root, "transactions").map { (path, row) ->
            rejectTombstone(row, path)
            path to transaction(row, path).also { claim(seen, it.id, path) }
        }
        val subscriptions = rows(root, "subscriptions").map { (path, row) ->
            rejectTombstone(row, path)
            path to subscription(row, path).also { claim(seen, it.id, path) }
        }
        val budgets = rows(root, "budgets").map { (path, row) ->
            rejectTombstone(row, path)
            path to budget(row, path).also { claim(seen, it.id, path) }
        }
        val goals = rows(root, "goals").map { (path, row) ->
            rejectTombstone(row, path)
            path to goal(row, path).also { claim(seen, it.id, path) }
        }
        val fxRates = optionalRows(root, "fx_rates").map { (path, row) ->
            rejectTombstone(row, path)
            path to fxRate(row, path).also { claim(seen, it.id, path) }
        }
        val seenPairs = HashMap<Triple<String, String, String>, String>()
        fxRates.forEach { (path, row) ->
            val key = Triple(row.fromCurrency, row.toCurrency, row.rateDate)
            val previous = seenPairs.put(key, path)
            if (previous != null) {
                throw Rejected("$path.from_currency repeats the pair and date used by $previous")
            }
        }

        val accountIds = accounts.map { it.second.id }.toSet()
        val categoryById = categories.associate { it.second.id to it.second }
        val categoryIds = categoryById.keys

        categories.forEach { (path, row) ->
            requireCategoryTree(row, path, categoryById)
        }
        transactions.forEach { (path, row) ->
            requireReference(accountIds, row.accountId, "$path.account_id")
            row.categoryId?.let { requireReference(categoryIds, it, "$path.category_id") }
        }
        budgets.forEach { (path, row) ->
            row.categoryId?.let { requireReference(categoryIds, it, "$path.category_id") }
        }
        goals.forEach { (path, row) ->
            row.accountId?.let { requireReference(accountIds, it, "$path.account_id") }
        }

        return BackupLedger(
            exportedAt = exportedAt,
            appVersion = appVersion,
            baseCurrency = baseCurrency,
            accounts = accounts.map { it.second },
            categories = categories.map { it.second },
            transactions = transactions.map { it.second },
            subscriptions = subscriptions.map { it.second },
            budgets = budgets.map { it.second },
            goals = goals.map { it.second },
            fxRates = fxRates.map { it.second },
            encrypted = encrypted,
        )
    }

    // --- entities ---------------------------------------------------------

    private fun account(row: JsonObject, path: String) = AccountEntity(
        id = canonicalId(row, path, "id"),
        name = requiredName(row, path, "name"),
        type = enum(row, path, "type", ACCOUNT_TYPES),
        currency = currency(row, path, "currency"),
        institution = optionalString(row, path, "institution"),
        openingBalanceMinor = requireLong(row, path, "opening_balance_minor"),
        archivedAt = optionalInstant(row, path, "archived_at"),
        version = version(row, path),
        createdAt = requireInstant(row, path, "created_at"),
        updatedAt = requireInstant(row, path, "updated_at"),
        deletedAt = null,
    )

    private fun category(row: JsonObject, path: String) = CategoryEntity(
        id = canonicalId(row, path, "id"),
        parentId = optionalCanonicalId(row, path, "parent_id"),
        name = requiredName(row, path, "name"),
        kind = enum(row, path, "kind", CATEGORY_KINDS),
        color = optionalString(row, path, "color"),
        bucket = optionalEnum(row, path, "bucket", CATEGORY_BUCKETS),
        version = version(row, path),
        createdAt = requireInstant(row, path, "created_at"),
        updatedAt = requireInstant(row, path, "updated_at"),
        deletedAt = null,
    )

    private fun transaction(row: JsonObject, path: String): TransactionEntity {
        val amount = requireLong(row, path, "amount_minor")
        if (amount == 0L) throw Rejected("$path.amount_minor must not be zero")
        return TransactionEntity(
            id = canonicalId(row, path, "id"),
            accountId = canonicalId(row, path, "account_id"),
            date = requireDate(row, path, "date"),
            amountMinor = amount,
            currency = currency(row, path, "currency"),
            counterparty = optionalString(row, path, "counterparty"),
            description = optionalString(row, path, "description"),
            categoryId = optionalCanonicalId(row, path, "category_id"),
            notes = optionalString(row, path, "notes"),
            source = optionalString(row, path, "source") ?: DEFAULT_SOURCE,
            externalId = optionalString(row, path, "external_id"),
            transferId = optionalString(row, path, "transfer_id"),
            version = version(row, path),
            createdAt = requireInstant(row, path, "created_at"),
            updatedAt = requireInstant(row, path, "updated_at"),
            deletedAt = null,
        )
    }

    private fun subscription(row: JsonObject, path: String): SubscriptionEntity {
        val amount = requireLong(row, path, "amount_minor")
        if (amount <= 0L) throw Rejected("$path.amount_minor must be greater than zero")
        val confidence = requireLong(row, path, "confidence").toInt()
        if (confidence !in 0..100) {
            throw Rejected("$path.confidence must be between 0 and 100")
        }
        return SubscriptionEntity(
            id = canonicalId(row, path, "id"),
            merchant = requiredName(row, path, "merchant"),
            amountMinor = amount,
            currency = currency(row, path, "currency"),
            cadence = enum(row, path, "cadence", CADENCES),
            nextRenewal = requireDate(row, path, "next_renewal"),
            status = enum(row, path, "status", SUBSCRIPTION_STATUSES),
            confidence = confidence,
            direction = optionalEnum(row, path, "direction", SUBSCRIPTION_DIRECTIONS) ?: "expense",
            version = version(row, path),
            createdAt = requireInstant(row, path, "created_at"),
            updatedAt = requireInstant(row, path, "updated_at"),
            deletedAt = null,
        )
    }

    private fun budget(row: JsonObject, path: String): BudgetEntity {
        val amount = requireLong(row, path, "amount_minor")
        if (amount <= 0L) throw Rejected("$path.amount_minor must be greater than zero")
        return BudgetEntity(
            id = canonicalId(row, path, "id"),
            categoryId = optionalCanonicalId(row, path, "category_id"),
            period = enum(row, path, "period", BUDGET_PERIODS),
            amountMinor = amount,
            currency = currency(row, path, "currency"),
            rollover = requireBoolean(row, path, "rollover"),
            version = version(row, path),
            createdAt = requireInstant(row, path, "created_at"),
            updatedAt = requireInstant(row, path, "updated_at"),
            deletedAt = null,
        )
    }

    private fun goal(row: JsonObject, path: String): GoalEntity {
        val amount = requireLong(row, path, "target_minor")
        if (amount <= 0L) throw Rejected("$path.target_minor must be greater than zero")
        return GoalEntity(
            id = canonicalId(row, path, "id"),
            name = requiredName(row, path, "name"),
            targetMinor = amount,
            currency = currency(row, path, "currency"),
            targetDate = requireDate(row, path, "target_date"),
            accountId = optionalCanonicalId(row, path, "account_id"),
            priority = optionalPriority(row, path),
            version = version(row, path),
            createdAt = requireInstant(row, path, "created_at"),
            updatedAt = requireInstant(row, path, "updated_at"),
            deletedAt = null,
        )
    }

    private fun fxRate(row: JsonObject, path: String): FxRateEntity {
        val from = currency(row, path, "from_currency")
        val to = currency(row, path, "to_currency")
        if (from == to) {
            throw Rejected("$path.from_currency and to_currency must differ")
        }
        val rateMicros = requireLong(row, path, "rate_micros")
        if (rateMicros <= 0L) {
            throw Rejected("$path.rate_micros must be greater than zero")
        }
        return FxRateEntity(
            id = canonicalId(row, path, "id"),
            fromCurrency = from,
            toCurrency = to,
            rateDate = requireDate(row, path, "rate_date"),
            rateMicros = rateMicros,
            source = optionalSource(row, path),
            version = version(row, path),
            createdAt = requireInstant(row, path, "created_at"),
            updatedAt = requireInstant(row, path, "updated_at"),
            deletedAt = null,
        )
    }

    // --- reference checks -------------------------------------------------

    private fun claim(seen: MutableMap<String, String>, id: String, path: String) {
        val previous = seen.put(id, path)
        if (previous != null) throw Rejected("$path.id repeats the id used by $previous")
    }

    private fun requireReference(ids: Set<String>, id: String, path: String) {
        if (id !in ids) throw Rejected("$path must match an existing row of this file")
    }

    private fun requireCategoryTree(
        row: CategoryEntity,
        path: String,
        byId: Map<String, CategoryEntity>,
    ) {
        val parentId = row.parentId ?: return
        if (parentId !in byId) throw Rejected("$path.parent_id must match a category id")
        val visited = mutableSetOf(row.id)
        var cursor: CategoryEntity? = byId[parentId]
        while (cursor != null) {
            if (!visited.add(cursor.id)) throw Rejected("$path.parent_id creates a cycle")
            cursor = cursor.parentId?.let { byId[it] }
        }
    }

    // --- primitives -------------------------------------------------------

    private fun rows(root: JsonObject, name: String): List<Pair<String, JsonObject>> {
        val element = root[name] ?: throw Rejected("$name is missing")
        return arrayRows(name, element)
    }

    /** Older backups have no fx_rates key; a present key must still be an array. */
    private fun optionalRows(root: JsonObject, name: String): List<Pair<String, JsonObject>> {
        val element = root[name] ?: return emptyList()
        return arrayRows(name, element)
    }

    private fun arrayRows(name: String, element: JsonElement): List<Pair<String, JsonObject>> {
        val array = element as? JsonArray ?: throw Rejected("$name must be an array")
        return array.mapIndexed { index, item ->
            val path = "$name[$index]"
            path to (item as? JsonObject ?: throw Rejected("$path must be an object"))
        }
    }

    private fun field(row: JsonObject, path: String, name: String): JsonElement =
        row[name] ?: throw Rejected(pathOf(path, name) + " is missing")

    private fun pathOf(path: String, name: String): String =
        if (path.isEmpty()) name else "$path.$name"

    private fun requireString(row: JsonObject, path: String, name: String): String {
        val element = field(row, path, name)
        val primitive = element as? JsonPrimitive
        if (primitive == null || primitive is JsonNull || !primitive.isString) {
            throw Rejected(pathOf(path, name) + " must be a string")
        }
        return primitive.content
    }

    private fun requiredName(row: JsonObject, path: String, name: String): String {
        val value = requireString(row, path, name)
        if (value.isBlank()) throw Rejected(pathOf(path, name) + " must not be empty")
        return value
    }

    private fun optionalString(row: JsonObject, path: String, name: String): String? {
        val element = row[name] ?: return null
        if (element is JsonNull) return null
        val primitive = element as? JsonPrimitive
        if (primitive == null || !primitive.isString) {
            throw Rejected(pathOf(path, name) + " must be a string or null")
        }
        return primitive.content
    }

    private fun optionalEnum(row: JsonObject, path: String, name: String, allowed: Set<String>): String? {
        val value = optionalString(row, path, name) ?: return null
        if (value !in allowed) {
            throw Rejected(
                pathOf(path, name) + " must be one of ${allowed.joinToString(", ")}" +
                    " (found \"$value\")",
            )
        }
        return value
    }

    private fun optionalPriority(row: JsonObject, path: String): Int {
        val element = row["priority"] ?: return 100
        if (element is JsonNull) return 100
        val primitive = element as? JsonPrimitive
        if (primitive == null || primitive.isString) {
            throw Rejected("$path.priority must be a number")
        }
        val value = primitive.longOrNull ?: throw Rejected("$path.priority must be a whole number")
        if (value !in 0L..10_000L) throw Rejected("$path.priority must be between 0 and 10000")
        return value.toInt()
    }

    private fun optionalSource(row: JsonObject, path: String): String {
        val value = optionalString(row, path, "source") ?: return "manual"
        if (value.isEmpty() || value.length > 40) {
            throw Rejected("$path.source must be 1 to 40 characters")
        }
        return value
    }

    private fun requireLong(row: JsonObject, path: String, name: String): Long {
        val element = field(row, path, name)
        val primitive = element as? JsonPrimitive
        if (primitive == null || primitive is JsonNull || primitive.isString) {
            throw Rejected(pathOf(path, name) + " must be a number")
        }
        return primitive.longOrNull
            ?: throw Rejected(pathOf(path, name) + " must be a whole number")
    }

    private fun requireBoolean(row: JsonObject, path: String, name: String): Boolean {
        val element = field(row, path, name)
        val primitive = element as? JsonPrimitive
        if (primitive == null || primitive is JsonNull || primitive.isString) {
            throw Rejected(pathOf(path, name) + " must be true or false")
        }
        return primitive.booleanOrNull
            ?: throw Rejected(pathOf(path, name) + " must be true or false")
    }

    private fun rejectTombstone(row: JsonObject, path: String) {
        val value = row["deleted_at"] ?: return
        if (value !is JsonNull) {
            throw Rejected("$path.deleted_at must be null; a backup carries no tombstones")
        }
    }

    private fun requireInstant(row: JsonObject, path: String, name: String): String {
        val value = requireString(row, path, name)
        val parsed = runCatching {
            OffsetDateTime.parse(value, DateTimeFormatter.ISO_OFFSET_DATE_TIME)
        }.getOrNull()
        if (parsed == null || parsed.offset.totalSeconds != 0) {
            throw Rejected(pathOf(path, name) + " must be an ISO-8601 UTC timestamp")
        }
        return value
    }

    private fun optionalInstant(row: JsonObject, path: String, name: String): String? {
        val value = optionalString(row, path, name) ?: return null
        val parsed = runCatching {
            OffsetDateTime.parse(value, DateTimeFormatter.ISO_OFFSET_DATE_TIME)
        }.getOrNull()
        if (parsed == null || parsed.offset.totalSeconds != 0) {
            throw Rejected(pathOf(path, name) + " must be an ISO-8601 UTC timestamp")
        }
        return value
    }

    private fun requireDate(row: JsonObject, path: String, name: String): String {
        val value = requireString(row, path, name)
        val valid = runCatching { LocalDate.parse(value, DateTimeFormatter.ISO_LOCAL_DATE) }
            .isSuccess
        if (!valid) throw Rejected(pathOf(path, name) + " must be an ISO-8601 date (YYYY-MM-DD)")
        return value
    }

    private fun currency(row: JsonObject, path: String, name: String): String {
        val value = requireString(row, path, name)
        if (!CURRENCY.matches(value)) {
            throw Rejected(pathOf(path, name) + " must be a 3-10 character uppercase code")
        }
        return value
    }

    private fun enum(row: JsonObject, path: String, name: String, allowed: Set<String>): String {
        val value = requireString(row, path, name)
        if (value !in allowed) {
            throw Rejected(
                pathOf(path, name) + " must be one of ${allowed.joinToString(", ")}" +
                    " (found \"$value\")",
            )
        }
        return value
    }

    private fun canonicalId(row: JsonObject, path: String, name: String): String {
        val raw = requireString(row, path, name)
        val parsed = runCatching { UUID.fromString(raw) }.getOrNull()
            ?: throw Rejected(pathOf(path, name) + " must be a UUID")
        if (parsed.toString() != raw) {
            throw Rejected(pathOf(path, name) + " must be a canonical lowercase UUID")
        }
        return raw
    }

    private fun optionalCanonicalId(row: JsonObject, path: String, name: String): String? {
        val raw = optionalString(row, path, name) ?: return null
        val parsed = runCatching { UUID.fromString(raw) }.getOrNull()
            ?: throw Rejected(pathOf(path, name) + " must be a UUID")
        if (parsed.toString() != raw) {
            throw Rejected(pathOf(path, name) + " must be a canonical lowercase UUID")
        }
        return raw
    }

    private fun version(row: JsonObject, path: String): Int {
        val raw = requireLong(row, path, "version")
        if (raw < 0) throw Rejected(pathOf(path, "version") + " must not be negative")
        return LocalBackupFormat.portableVersion(raw.toInt())
    }

    private const val DEFAULT_SOURCE = "manual"
    private val CATEGORY_BUCKETS = setOf("needs", "wants", "savings")
    private val SUBSCRIPTION_DIRECTIONS = setOf("expense", "income")
    private const val NOT_A_BACKUP = "The file is not a Fin backup"
    private const val SERVER_EXPORT =
        "This file is a server export, not a local backup. Use the server export instead."
    private const val ENCRYPTED_NEEDS_PASSPHRASE =
        "This backup is encrypted. Enter its passphrase to restore it."
    private const val DECRYPT_FAILED = "The backup could not be decrypted"
}
