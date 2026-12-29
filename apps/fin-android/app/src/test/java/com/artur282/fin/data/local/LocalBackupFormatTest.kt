package com.artur282.fin.data.local

import com.artur282.fin.data.db.FxRateEntity
import java.io.ByteArrayInputStream
import java.time.LocalDate
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S1-S3: the backup document shape, the portable projection and the validation
 * matrix. Pure JVM: no Room, no Android.
 */
class LocalBackupFormatTest {

    // --- envelope ---------------------------------------------------------

    @Test
    fun aValidDocumentParsesWithEveryEntity() {
        val parsed = parse(document())

        val ledger = (parsed as BackupInspection.Ready).ledger
        assertEquals(BackupCounts(1, 1, 1, 1, 1, 1), ledger.counts)
        assertEquals("EUR", ledger.baseCurrency)
        assertEquals("2026-12-14T10:00:00Z", ledger.exportedAt)
        assertEquals("0.1.3", ledger.appVersion)
    }

    @Test
    fun versionZeroIsNormalizedToAtLeastOne() {
        val parsed = parse(document(accounts = listOf(account(version = 0))))

        val row = (parsed as BackupInspection.Ready).ledger.accounts.single()
        assertEquals(1, row.version)
    }

    @Test
    fun aNegativeVersionIsRejected() {
        val message = invalidMessage(document(accounts = listOf(account(version = -1))))

        assertTrue(message, message.contains("accounts[0].version"))
    }

    @Test
    fun aLocalTimestampOffsetIsRejected() {
        val message = invalidMessage(
            document(accounts = listOf(account(createdAt = "2026-01-01T00:00:00+02:00"))),
        )

        assertTrue(message, message.contains("accounts[0].created_at"))
    }

    @Test
    fun aBooleanRolloverIsPortable() {
        val parsed = parse(document(budgets = listOf(budget(rollover = JsonPrimitive(true)))))

        val budget = (parsed as BackupInspection.Ready).ledger.budgets.single()
        assertTrue(budget.rollover)
    }

    @Test
    fun anIntegerRolloverIsRejected() {
        val message = invalidMessage(document(budgets = listOf(budget(rollover = JsonPrimitive(1)))))

        assertTrue(message, message.contains("budgets[0].rollover"))
    }

    @Test
    fun extraFieldsAreIgnored() {
        val parsed = parse(
            document(goals = listOf(withField(goal(), "progress_minor", JsonPrimitive(500)))),
        )

        val ledger = (parsed as BackupInspection.Ready).ledger
        assertEquals(100_000L, ledger.goals.single().targetMinor)
    }

    @Test
    fun aTombstoneIsRejected() {
        val message = invalidMessage(
            document(
                accounts = listOf(
                    withField(account(), "deleted_at", JsonPrimitive("2026-02-02T00:00:00Z")),
                ),
            ),
        )

        assertTrue(message, message.contains("accounts[0].deleted_at"))
    }

    // --- fx rates (S4) ----------------------------------------------------

    @Test
    fun aBackupWithoutFxRatesParsesAsAnEmptyList() {
        val ledger = (parse(document()) as BackupInspection.Ready).ledger

        assertTrue(ledger.fxRates.isEmpty())
        assertEquals(BackupCounts(1, 1, 1, 1, 1, 1), ledger.counts)
    }

    @Test
    fun aBackupWithFxRatesParsesTheRates() {
        val ledger = (
            parse(document(fxRates = listOf(fxRate()))) as BackupInspection.Ready
            ).ledger

        val row = ledger.fxRates.single()
        assertEquals(FX_RATE_ONE, row.id)
        assertEquals("USD", row.fromCurrency)
        assertEquals("EUR", row.toCurrency)
        assertEquals("2026-05-01", row.rateDate)
        assertEquals(800_000L, row.rateMicros)
        assertEquals(1, row.version)
        assertEquals(null, row.deletedAt)
        assertEquals(BackupCounts(1, 1, 1, 1, 1, 1, 1), ledger.counts)
    }

    @Test
    fun anEncryptedBackupWithFxRatesRoundTrips() {
        val encrypted = encrypt(document(fxRates = listOf(fxRate())), "passphrase")

        val ledger = (LocalBackupFormat.parse(encrypted, "passphrase") as BackupInspection.Ready).ledger

        assertEquals(FX_RATE_ONE, ledger.fxRates.single().id)
        assertTrue(ledger.encrypted)
    }

    @Test
    fun encodeWritesTheFxRatesProjection() {
        val ledger = BackupLedger(
            exportedAt = "2026-12-14T10:00:00Z",
            appVersion = "0.1.3",
            baseCurrency = "EUR",
            fxRates = listOf(
                FxRateEntity(
                    id = FX_RATE_ONE,
                    fromCurrency = "USD",
                    toCurrency = "EUR",
                    rateDate = "2026-05-01",
                    rateMicros = 800_000,
                    version = 0,
                    createdAt = null,
                    updatedAt = null,
                ),
            ),
        )

        val encoded = LocalBackupFormat.encode(ledger, PROFILE)
        val root = Json.parseToJsonElement(encoded).jsonObject

        assertEquals(
            listOf(
                "app",
                "kind",
                "schema_version",
                "exported_at",
                "app_version",
                "profile",
                "accounts",
                "categories",
                "transactions",
                "subscriptions",
                "budgets",
                "goals",
                "fx_rates",
            ),
            root.keys.toList(),
        )
        val row = (root.getValue("fx_rates") as JsonArray).single().jsonObject
        assertEquals(
            setOf(
                "id",
                "from_currency",
                "to_currency",
                "rate_date",
                "rate_micros",
                "source",
                "version",
                "created_at",
                "updated_at",
            ),
            row.keys,
        )
        assertEquals("1", row.getValue("version").jsonPrimitive.content)
        assertEquals("2026-12-14T10:00:00Z", row.getValue("created_at").jsonPrimitive.content)
        assertEquals("2026-12-14T10:00:00Z", row.getValue("updated_at").jsonPrimitive.content)
        assertFalse(encoded.contains("deleted_at"))
    }

    @Test
    fun fxRateValidationNamesTheOffendingPath() {
        val notAnArray = JsonObject(
            document().toMutableMap().apply { put("fx_rates", JsonPrimitive("nope")) },
        )
        val cases = listOf(
            "fx_rates" to notAnArray,
            "fx_rates[0].id" to document(fxRates = listOf(fxRate(id = UPPER_CASE))),
            "fx_rates[0].from_currency" to document(fxRates = listOf(fxRate(fromCurrency = "US"))),
            "fx_rates[0].to_currency" to document(fxRates = listOf(fxRate(toCurrency = "eur"))),
            "fx_rates[0].from_currency" to document(
                fxRates = listOf(fxRate(fromCurrency = "EUR", toCurrency = "EUR")),
            ),
            "fx_rates[0].rate_date" to document(fxRates = listOf(fxRate(rateDate = "2026-13-01"))),
            "fx_rates[0].rate_micros" to document(fxRates = listOf(fxRate(rateMicros = 0))),
            "fx_rates[0].rate_micros" to document(fxRates = listOf(fxRate(rateMicros = -5))),
            "fx_rates[0].version" to document(fxRates = listOf(fxRate(version = -1))),
            "fx_rates[0].created_at" to document(
                fxRates = listOf(fxRate(createdAt = "2026-05-01T00:00:00+02:00")),
            ),
            "fx_rates[0].deleted_at" to document(
                fxRates = listOf(
                    withField(fxRate(), "deleted_at", JsonPrimitive("2026-05-02T00:00:00Z")),
                ),
            ),
            "fx_rates[1].id" to document(
                fxRates = listOf(fxRate(), fxRate(id = FX_RATE_ONE)),
            ),
            "fx_rates[1].from_currency" to document(
                fxRates = listOf(fxRate(), fxRate(id = FX_RATE_TWO)),
            ),
        )

        cases.forEach { (expectedPath, doc) ->
            val message = invalidMessage(doc)
            assertTrue("expects $expectedPath in: $message", message.contains(expectedPath))
        }
    }

    @Test
    fun theFileNameUsesTheExportDate() {
        assertEquals(
            "fin-backup-2026-12-14.json",
            LocalBackupFormat.fileName(LocalDate.parse("2026-12-14")),
        )
    }

    // --- validation (S3) --------------------------------------------------

    @Test
    fun everyRejectedDocumentNamesTheOffendingPath() {
        val cases = listOf(
            "app" to document(app = "other"),
            "kind" to document(kind = "fin-backup"),
            "schema_version" to document(schemaVersion = 2),
            "exported_at" to document(exportedAt = "yesterday"),
            "profile.base_currency" to document(baseCurrency = "eur"),
            "profile.profile_id" to document(profileId = "not-a-uuid"),
            "accounts" to JsonObject(document() - "accounts"),
            "accounts[0].id" to document(accounts = listOf(account(id = UPPER_CASE))),
            "accounts[0].type" to document(accounts = listOf(account(type = "wallet"))),
            "accounts[0].currency" to document(accounts = listOf(account(currency = "TOOLONGCODE1"))),
            "accounts[0].created_at" to document(
                accounts = listOf(account(createdAt = "2026-01-01")),
            ),
            "accounts[1].id" to document(accounts = listOf(account(), account(id = ACCOUNT_ONE))),
            "subscriptions[0].confidence" to document(
                subscriptions = listOf(withField(subscription(), "confidence", JsonPrimitive(101))),
            ),
            "categories[0].kind" to document(categories = listOf(category(kind = "food"))),
            "categories[0].parent_id" to document(
                categories = listOf(category(parentId = MISSING)),
            ),
            "categories[0].parent_id" to document(
                categories = listOf(
                    category(id = CATEGORY_ONE, parentId = CATEGORY_TWO),
                    category(id = CATEGORY_TWO, parentId = CATEGORY_ONE),
                ),
            ),
            "transactions[0].date" to document(
                transactions = listOf(transaction(date = "2026-13-01")),
            ),
            "transactions[0].amount_minor" to document(
                transactions = listOf(transaction(amountMinor = 0)),
            ),
            "transactions[0].account_id" to document(
                transactions = listOf(transaction(accountId = MISSING)),
            ),
            "transactions[0].category_id" to document(
                transactions = listOf(transaction(categoryId = MISSING)),
            ),
            "subscriptions[0].cadence" to document(
                subscriptions = listOf(subscription(cadence = "daily")),
            ),
            "subscriptions[0].status" to document(
                subscriptions = listOf(subscription(status = "paused")),
            ),
            "subscriptions[0].next_renewal" to document(
                subscriptions = listOf(subscription(nextRenewal = "soon")),
            ),
            "subscriptions[0].amount_minor" to document(
                subscriptions = listOf(subscription(amountMinor = -1)),
            ),
            "budgets[0].period" to document(budgets = listOf(budget(period = "week"))),
            "budgets[0].amount_minor" to document(budgets = listOf(budget(amountMinor = 0))),
            "budgets[0].category_id" to document(budgets = listOf(budget(categoryId = MISSING))),
            "goals[0].target_minor" to document(goals = listOf(goal(targetMinor = 0))),
            "goals[0].target_date" to document(goals = listOf(goal(targetDate = "2026-02-30"))),
            "goals[0].account_id" to document(goals = listOf(goal(accountId = MISSING))),
        )

        cases.forEach { (expectedPath, doc) ->
            val message = invalidMessage(doc)
            assertTrue("expects $expectedPath in: $message", message.contains(expectedPath))
        }
    }

    @Test
    fun aServerExportIsNamedAsSuch() {
        val serverExport = JsonObject(
            document().toMutableMap().apply {
                remove("profile")
                put(
                    "user",
                    buildJsonObject {
                        put("id", PROFILE)
                        put("email", "demo@example.com")
                        put("base_currency", "EUR")
                    },
                )
            },
        )

        val message = invalidMessage(serverExport)

        assertTrue(message, message.contains("server export"))
    }

    @Test
    fun invalidJsonIsRejected() {
        val parsed = LocalBackupFormat.parse("{ not json".toByteArray())

        assertTrue(parsed is BackupInspection.Invalid)
    }

    @Test
    fun invalidUtf8BytesAreRejectedAsATypedInvalidBackup() {
        val text = document().toString()
        val marker = "Cash"
        val markerAt = text.indexOf(marker)
        assertTrue(markerAt >= 0)
        val bytes = text.toByteArray(Charsets.UTF_8)
        val offset = text.substring(0, markerAt).toByteArray(Charsets.UTF_8).size
        bytes[offset] = 0xFF.toByte()

        val parsed = LocalBackupFormat.parse(bytes)

        assertTrue("expected Invalid, got $parsed", parsed is BackupInspection.Invalid)
        assertEquals(
            "The file is not valid UTF-8",
            (parsed as BackupInspection.Invalid).message,
        )
    }

    @Test
    fun aDocumentOverTenMebibytesIsRejectedBeforeParsing() {
        val oversized = ByteArray(LocalBackupFormat.MAX_BYTES + 1) { ' '.code.toByte() }

        val message = invalidMessage(oversized)

        assertTrue(message, message.contains(LocalBackupFormat.MAX_SIZE_LABEL))
    }

    @Test
    fun aStreamOverTenMebibytesIsRejected() {
        val valid = document().toString().toByteArray()
        val padding = ByteArray(LocalBackupFormat.MAX_BYTES) { ' '.code.toByte() }

        val parsed = LocalBackupFormat.parse(ByteArrayInputStream(valid + padding))

        val message = (parsed as BackupInspection.Invalid).message
        assertTrue(message, message.contains(LocalBackupFormat.MAX_SIZE_LABEL))
    }

    @Test
    fun aValidDocumentUnderTheByteLimitIsAccepted() {
        val parsed = LocalBackupFormat.parse(document().toString().toByteArray())

        assertFalse(parsed is BackupInspection.Invalid)
    }


    // --- encrypted envelope (S1) -----------------------------------------

    @Test
    fun anEncryptedDocumentRoundTripsWithItsPassphrase() {
        val passphrase = "correct horse battery staple"
        val encrypted = encrypt(document(), passphrase)

        val parsed = LocalBackupFormat.parse(encrypted, passphrase)

        val ledger = (parsed as BackupInspection.Ready).ledger
        assertEquals(BackupCounts(1, 1, 1, 1, 1, 1), ledger.counts)
        assertEquals("EUR", ledger.baseCurrency)
        assertTrue(ledger.encrypted)
        val encoded = encrypted.toString(Charsets.UTF_8)
        assertFalse(encoded.contains("\"accounts\""))
        assertFalse(encoded.contains("\"profile\""))
    }

    @Test
    fun theEncryptedEnvelopeHasThePortableHeader() {
        val encrypted = encrypt(document(), "passphrase")
        val root = Json.parseToJsonElement(encrypted.toString(Charsets.UTF_8)).jsonObject

        assertEquals(
            listOf("kind", "schema_version", "encryption", "ciphertext"),
            root.keys.toList(),
        )
        assertEquals("fin-local-backup", root.getValue("kind").jsonPrimitive.content)
        assertEquals("2", root.getValue("schema_version").jsonPrimitive.content)
        val header = root.getValue("encryption").jsonObject
        assertEquals(
            listOf("alg", "kdf", "iterations", "salt", "nonce"),
            header.keys.toList(),
        )
        assertEquals("AES-256-GCM", header.getValue("alg").jsonPrimitive.content)
        assertEquals("PBKDF2-HMAC-SHA256", header.getValue("kdf").jsonPrimitive.content)
        assertEquals("600000", header.getValue("iterations").jsonPrimitive.content)
        assertEquals(
            16,
            Base64.getDecoder().decode(header.getValue("salt").jsonPrimitive.content).size,
        )
        assertEquals(
            12,
            Base64.getDecoder().decode(header.getValue("nonce").jsonPrimitive.content).size,
        )
        assertTrue(root.getValue("ciphertext").jsonPrimitive.content.isNotEmpty())
    }

    @Test
    fun aWrongPassphraseIsATypedRefusal() {
        val encrypted = encrypt(document(), "right")

        val parsed = LocalBackupFormat.parse(encrypted, "wrong")

        assertTrue("expected WrongPassphrase, got $parsed", parsed is BackupInspection.WrongPassphrase)
        val message = (parsed as BackupInspection.WrongPassphrase).message
        assertTrue(message, message.contains("passphrase", ignoreCase = true))
    }

    @Test
    fun anEncryptedDocumentRequiresAPassphrase() {
        val encrypted = encrypt(document(), "right")

        val parsed = LocalBackupFormat.parse(encrypted)

        assertTrue("expected Invalid, got $parsed", parsed is BackupInspection.Invalid)
        val message = (parsed as BackupInspection.Invalid).message
        assertTrue(message, message.contains("passphrase", ignoreCase = true))
        assertTrue(message, message.contains("encrypted", ignoreCase = true))
    }

    @Test
    fun tamperedCiphertextIsATypedRefusal() {
        val encrypted = encrypt(document(), "right")
        val root = Json.parseToJsonElement(encrypted.toString(Charsets.UTF_8)).jsonObject
        val ciphertext = Base64.getDecoder().decode(
            root.getValue("ciphertext").jsonPrimitive.content,
        )
        ciphertext[0] = (ciphertext[0].toInt() xor 0x01).toByte()
        val tampered = JsonObject(
            root.toMutableMap().apply {
                put(
                    "ciphertext",
                    JsonPrimitive(Base64.getEncoder().encodeToString(ciphertext)),
                )
            },
        ).toString().toByteArray()

        val parsed = LocalBackupFormat.parse(tampered, "right")

        assertTrue("expected WrongPassphrase, got $parsed", parsed is BackupInspection.WrongPassphrase)
    }

    @Test
    fun malformedEncryptedEnvelopesNameTheOffendingField() {
        val passphrase = "right"
        val encrypted = encrypt(document(), passphrase)
        val root = Json.parseToJsonElement(encrypted.toString(Charsets.UTF_8)).jsonObject
        val header = root.getValue("encryption").jsonObject
        fun envelope(
            kind: String = "fin-local-backup",
            schemaVersion: Long = 2,
            encryption: JsonObject? = header,
            ciphertext: String = root.getValue("ciphertext").jsonPrimitive.content,
        ) = buildJsonObject {
            put("kind", kind)
            put("schema_version", schemaVersion)
            if (encryption != null) put("encryption", encryption)
            put("ciphertext", ciphertext)
        }

        fun headerWith(name: String, value: JsonElement): JsonObject =
            JsonObject(header.toMutableMap().apply { put(name, value) })

        val cases = listOf(
            "kind" to envelope(kind = "fin-backup"),
            "schema_version" to envelope(schemaVersion = 3),
            "schema_version" to envelope(encryption = null),
            "encryption.alg" to envelope(
                encryption = headerWith("alg", JsonPrimitive("AES-128-GCM")),
            ),
            "encryption.kdf" to envelope(
                encryption = headerWith("kdf", JsonPrimitive("PBKDF2-HMAC-SHA1")),
            ),
            "encryption.iterations" to envelope(
                encryption = headerWith("iterations", JsonPrimitive(599999)),
            ),
            "encryption.salt" to envelope(
                encryption = headerWith("salt", JsonPrimitive("not base64!!")),
            ),
            "encryption.salt" to envelope(
                encryption = headerWith(
                    "salt",
                    JsonPrimitive(Base64.getEncoder().encodeToString(ByteArray(15))),
                ),
            ),
            "encryption.nonce" to envelope(
                encryption = headerWith(
                    "nonce",
                    JsonPrimitive(Base64.getEncoder().encodeToString(ByteArray(11))),
                ),
            ),
            "ciphertext" to envelope(ciphertext = ""),
            "ciphertext" to envelope(ciphertext = "@@@"),
        )

        cases.forEach { (expectedPath, doc) ->
            val parsed = LocalBackupFormat.parse(doc.toString().toByteArray(), passphrase)
            assertTrue("expected Invalid for $expectedPath, got $parsed", parsed is BackupInspection.Invalid)
            val message = (parsed as BackupInspection.Invalid).message
            assertTrue("expects $expectedPath in: $message", message.contains(expectedPath))
        }
    }

    @Test
    fun anOversizedEncryptedFileIsRejectedBeforeDecryption() {
        val oversized = ByteArray(LocalBackupFormat.MAX_BYTES + 1) { ' '.code.toByte() }

        val parsed = LocalBackupFormat.parse(oversized, "passphrase")

        assertTrue(parsed is BackupInspection.Invalid)
        assertTrue(
            (parsed as BackupInspection.Invalid)
                .message
                .contains(LocalBackupFormat.MAX_SIZE_LABEL),
        )
    }

    @Test
    fun aV1PlaintextDocumentStillParsesWhenAPassphraseIsEntered() {
        val parsed = LocalBackupFormat.parse(
            document().toString().toByteArray(),
            "unused",
        )

        val ledger = (parsed as BackupInspection.Ready).ledger
        assertFalse(ledger.encrypted)
        assertEquals(BackupCounts(1, 1, 1, 1, 1, 1), ledger.counts)
    }

    // --- fixtures ---------------------------------------------------------

    private fun encrypt(document: JsonObject, passphrase: String): ByteArray =
        LocalBackupEncryption.encrypt(document.toString().toByteArray(Charsets.UTF_8), passphrase)


    private fun parse(document: JsonObject): BackupInspection =
        LocalBackupFormat.parse(document.toString().toByteArray())

    private fun invalidMessage(document: JsonObject): String =
        invalidMessage(document.toString().toByteArray())

    private fun invalidMessage(bytes: ByteArray): String {
        val parsed = LocalBackupFormat.parse(bytes)
        assertTrue("expected Invalid, got $parsed", parsed is BackupInspection.Invalid)
        return (parsed as BackupInspection.Invalid).message
    }

    private fun withField(row: JsonObject, name: String, value: JsonPrimitive): JsonObject =
        JsonObject(row.toMutableMap().apply { put(name, value) })

    private fun document(
        app: String = "fin",
        kind: String = "fin-local-backup",
        schemaVersion: Int = 1,
        exportedAt: String = "2026-12-14T10:00:00Z",
        appVersion: String = "0.1.3",
        profileId: String = PROFILE,
        baseCurrency: String = "EUR",
        accounts: List<JsonObject> = listOf(account()),
        categories: List<JsonObject> = listOf(category()),
        transactions: List<JsonObject> = listOf(transaction()),
        subscriptions: List<JsonObject> = listOf(subscription()),
        budgets: List<JsonObject> = listOf(budget()),
        goals: List<JsonObject> = listOf(goal()),
        fxRates: List<JsonObject>? = null,
    ): JsonObject = buildJsonObject {
        put("app", app)
        put("kind", kind)
        put("schema_version", schemaVersion)
        put("exported_at", exportedAt)
        put("app_version", appVersion)
        put(
            "profile",
            buildJsonObject {
                put("profile_id", profileId)
                put("base_currency", baseCurrency)
            },
        )
        put("accounts", JsonArray(accounts))
        put("categories", JsonArray(categories))
        put("transactions", JsonArray(transactions))
        put("subscriptions", JsonArray(subscriptions))
        put("budgets", JsonArray(budgets))
        put("goals", JsonArray(goals))
        if (fxRates != null) put("fx_rates", JsonArray(fxRates))
    }

    private fun account(
        id: String = ACCOUNT_ONE,
        type: String = "cash",
        currency: String = "EUR",
        version: Int = 1,
        createdAt: String = "2026-01-01T00:00:00Z",
    ): JsonObject = buildJsonObject {
        put("id", id)
        put("name", "Cash")
        put("type", type)
        put("currency", currency)
        put("institution", null as String?)
        put("opening_balance_minor", 0)
        put("archived_at", null as String?)
        put("version", version)
        put("created_at", createdAt)
        put("updated_at", createdAt)
    }

    private fun category(
        id: String = CATEGORY_ONE,
        kind: String = "expense",
        parentId: String? = null,
    ): JsonObject = buildJsonObject {
        put("id", id)
        put("parent_id", parentId)
        put("name", "Food")
        put("kind", kind)
        put("color", null as String?)
        put("version", 1)
        put("created_at", "2026-01-01T00:00:00Z")
        put("updated_at", "2026-01-01T00:00:00Z")
    }

    private fun transaction(
        date: String = "2026-03-01",
        amountMinor: Long = -500,
        accountId: String = ACCOUNT_ONE,
        categoryId: String? = CATEGORY_ONE,
    ): JsonObject = buildJsonObject {
        put("id", TRANSACTION_ONE)
        put("account_id", accountId)
        put("date", date)
        put("amount_minor", amountMinor)
        put("currency", "EUR")
        put("counterparty", null as String?)
        put("description", "Groceries")
        put("category_id", categoryId)
        put("notes", null as String?)
        put("source", "manual")
        put("external_id", null as String?)
        put("version", 1)
        put("created_at", "2026-03-01T09:00:00Z")
        put("updated_at", "2026-03-01T09:00:00Z")
    }

    private fun subscription(
        cadence: String = "monthly",
        status: String = "detected",
        nextRenewal: String = "2026-04-01",
        amountMinor: Long = 999,
    ): JsonObject = buildJsonObject {
        put("id", SUBSCRIPTION_ONE)
        put("merchant", "Stream")
        put("amount_minor", amountMinor)
        put("currency", "EUR")
        put("cadence", cadence)
        put("next_renewal", nextRenewal)
        put("status", status)
        put("confidence", 80)
        put("version", 1)
        put("created_at", "2026-03-02T09:00:00Z")
        put("updated_at", "2026-03-02T09:00:00Z")
    }

    private fun budget(
        period: String = "month",
        amountMinor: Long = 5000,
        categoryId: String? = CATEGORY_ONE,
        rollover: JsonPrimitive = JsonPrimitive(false),
    ): JsonObject = buildJsonObject {
        put("id", BUDGET_ONE)
        put("category_id", categoryId)
        put("period", period)
        put("amount_minor", amountMinor)
        put("currency", "EUR")
        put("rollover", rollover)
        put("version", 1)
        put("created_at", "2026-03-03T09:00:00Z")
        put("updated_at", "2026-03-03T09:00:00Z")
    }

    private fun goal(
        targetMinor: Long = 100_000,
        targetDate: String = "2026-12-01",
        accountId: String? = ACCOUNT_ONE,
    ): JsonObject = buildJsonObject {
        put("id", GOAL_ONE)
        put("name", "Trip")
        put("target_minor", targetMinor)
        put("currency", "EUR")
        put("target_date", targetDate)
        put("account_id", accountId)
        put("version", 1)
        put("created_at", "2026-03-04T09:00:00Z")
        put("updated_at", "2026-03-04T09:00:00Z")
    }

    private fun fxRate(
        id: String = FX_RATE_ONE,
        fromCurrency: String = "USD",
        toCurrency: String = "EUR",
        rateDate: String = "2026-05-01",
        rateMicros: Long = 800_000,
        version: Int = 1,
        createdAt: String = "2026-05-01T00:00:00Z",
    ): JsonObject = buildJsonObject {
        put("id", id)
        put("from_currency", fromCurrency)
        put("to_currency", toCurrency)
        put("rate_date", rateDate)
        put("rate_micros", rateMicros)
        put("version", version)
        put("created_at", createdAt)
        put("updated_at", createdAt)
    }

    companion object {
        const val PROFILE = "6f1c1e2a-1111-4a4a-8a8a-0000000000a1"
        const val ACCOUNT_ONE = "aaaaaaaa-0000-4000-8000-000000000001"
        const val CATEGORY_ONE = "cccccccc-0000-4000-8000-000000000001"
        const val CATEGORY_TWO = "cccccccc-0000-4000-8000-000000000002"
        const val TRANSACTION_ONE = "77777777-0000-4000-8000-000000000001"
        const val SUBSCRIPTION_ONE = "55555555-0000-4000-8000-000000000001"
        const val BUDGET_ONE = "bbbbbbbb-0000-4000-8000-000000000001"
        const val GOAL_ONE = "99999999-0000-4000-8000-000000000001"
        const val FX_RATE_ONE = "ffffffff-0000-4000-8000-000000000001"
        const val FX_RATE_TWO = "ffffffff-0000-4000-8000-000000000002"
        const val MISSING = "dddddddd-0000-4000-8000-00000000dead"
        const val UPPER_CASE = "AAAAAAAA-0000-4000-8000-000000000001"
    }
}
