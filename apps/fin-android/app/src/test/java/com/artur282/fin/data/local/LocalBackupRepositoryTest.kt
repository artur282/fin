package com.artur282.fin.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.artur282.fin.data.api.AccountDto
import com.artur282.fin.data.api.BootstrapDto
import com.artur282.fin.data.auth.LocalProfile
import com.artur282.fin.data.db.AccountEntity
import com.artur282.fin.data.db.BudgetEntity
import com.artur282.fin.data.db.CategoryEntity
import com.artur282.fin.data.db.FinDatabase
import com.artur282.fin.data.db.FxRateEntity
import com.artur282.fin.data.db.GoalEntity
import com.artur282.fin.data.db.LocalStore
import com.artur282.fin.data.db.OutboxMutationEntity
import com.artur282.fin.data.db.SubscriptionEntity
import com.artur282.fin.data.db.SyncStateEntity
import com.artur282.fin.data.db.TransactionEntity
import com.artur282.fin.data.sync.PendingMutation
import com.artur282.fin.testing.FakeProfileStore
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * S1-S5 + S8 data layer: export, validation before writing, the atomic replace
 * and the sync state it leaves behind. Room runs in memory under Robolectric.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class LocalBackupRepositoryTest {

    private lateinit var db: FinDatabase
    private lateinit var store: LocalStore
    private lateinit var profiles: FakeProfileStore
    private lateinit var repository: LocalBackupRepository

    private var ids = 0
    private var deviceAccount = ""

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, FinDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        store = LocalStore(db)
        profiles = FakeProfileStore(local = LocalProfile(DEVICE_PROFILE, "EUR"))
        repository = LocalBackupRepository(
            store = store,
            profiles = profiles,
            appVersion = "0.1.3",
            now = { Instant.parse(EXPORTED_AT) },
            nowMillis = { 1_000L },
            newMutationId = { UUID(3, 1_000_000L + ids++).toString() },
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    // --- export (S1, S2) --------------------------------------------------

    @Test
    fun exportRoundTripsThroughAFile() = runTest {
        seedDeviceLedger()
        val first = repository.export() as BackupExport.Exported
        assertEquals("fin-backup-2026-12-14.json", first.fileName)

        val ledger = readyLedger(first.document)

        assertEquals(BackupRestore.Restored, repository.restore(ledger))
        val second = repository.export() as BackupExport.Exported

        assertEquals(first.document, second.document)
        assertEquals(first.counts, second.counts)
    }

    @Test
    fun exportRefusesADocumentOverTheRestoreLimit() = runTest {
        seedDeviceLedger()
        val description = "x".repeat(1024)
        store.inTransaction {
            repeat(12_000) { index ->
                store.upsertTransaction(
                    TransactionEntity(
                        id = UUID(4, index.toLong()).toString(),
                        accountId = deviceAccount,
                        date = "2026-02-02",
                        amountMinor = -1,
                        currency = "EUR",
                        counterparty = null,
                        description = description,
                        categoryId = null,
                        notes = null,
                        source = "android",
                        externalId = null,
                        version = 0,
                        createdAt = "2026-02-02T09:00:00Z",
                        updatedAt = "2026-02-02T09:00:00Z",
                    ),
                )
            }
        }

        val result = repository.export() as BackupExport.Refused
        assertTrue(
            result.message,
            result.message.contains("larger than ${LocalBackupFormat.MAX_SIZE_LABEL}"),
        )
    }

    @Test
    fun exportMatchesTheEnvelopeAndTheProjection() = runTest {
        seedDeviceLedger()

        val exported = repository.export() as BackupExport.Exported
        val root = Json.parseToJsonElement(exported.document).jsonObject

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
        assertEquals("fin", root.string("app"))
        assertEquals("fin-local-backup", root.string("kind"))
        assertEquals("1", root.string("schema_version"))
        assertEquals(EXPORTED_AT, root.string("exported_at"))
        assertEquals("0.1.3", root.string("app_version"))
        assertEquals(DEVICE_PROFILE, root.obj("profile").string("profile_id"))
        assertEquals("EUR", root.obj("profile").string("base_currency"))

        val account = root.arr("accounts").single()
        assertEquals(
            setOf(
                "id",
                "name",
                "type",
                "currency",
                "institution",
                "opening_balance_minor",
                "archived_at",
                "version",
                "created_at",
                "updated_at",
            ),
            account.keys,
        )
        // Android local rows hold version 0; the file never does.
        assertEquals("1", account.string("version"))

        val transaction = root.arr("transactions").single()
        assertEquals(
            setOf(
                "id",
                "account_id",
                "date",
                "amount_minor",
                "currency",
                "counterparty",
                "description",
                "category_id",
                "notes",
                "source",
                "external_id",
                "transfer_id",
                "version",
                "created_at",
                "updated_at",
            ),
            transaction.keys,
        )
        assertEquals(deviceAccount, transaction.string("account_id"))
        assertTrue(root.arr("budgets").isEmpty())
        assertTrue(root.arr("fx_rates").isEmpty())

        assertFalse(exported.document.contains("deleted_at"))
        assertFalse(exported.document.contains("\"user\""))
    }

    @Test
    fun exportOrdersEachArrayByCreatedAtThenId() = runTest {
        store.putAccount(account(UUID(0, 2).toString(), "2026-01-02T00:00:00Z"))
        store.putAccount(account(UUID(0, 3).toString(), "2026-01-01T00:00:00Z"))
        store.putAccount(account(UUID(0, 1).toString(), "2026-01-01T00:00:00Z"))

        val root = Json.parseToJsonElement(
            (repository.export() as BackupExport.Exported).document,
        ).jsonObject

        assertEquals(
            listOf(UUID(0, 1).toString(), UUID(0, 3).toString(), UUID(0, 2).toString()),
            root.arr("accounts").map { it.string("id") },
        )
    }

    @Test
    fun exportIncludesFxRatesOrderedByCreatedAtThenId() = runTest {
        store.upsertFxRate(fxRate(FX_RATE_A, "2026-02-03T00:00:00Z"))
        store.upsertFxRate(fxRate(FX_RATE_B, "2026-02-01T00:00:00Z"))

        val exported = repository.export() as BackupExport.Exported
        val root = Json.parseToJsonElement(exported.document).jsonObject

        assertEquals(
            listOf(FX_RATE_B, FX_RATE_A),
            root.arr("fx_rates").map { it.string("id") },
        )
        val row = root.arr("fx_rates").first()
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
        assertEquals("USD", row.string("from_currency"))
        assertEquals("EUR", row.string("to_currency"))
        assertEquals("2026-05-01", row.string("rate_date"))
        assertEquals("800000", row.string("rate_micros"))
        assertEquals("1", row.string("version"))
        assertEquals(2, exported.counts.fxRates)
    }

    // --- restore (S4) -----------------------------------------------------

    @Test
    fun restoreReplacesTheLedgerAndKeepsTheDeviceProfile() = runTest {
        seedDeviceLedger()

        assertEquals(BackupRestore.Restored, repository.restore(readyLedger(RICH_BACKUP)))

        assertEquals(listOf(ACCOUNT_A, ACCOUNT_B), store.allAccounts().map { it.id }.sorted())
        assertEquals(listOf(CATEGORY_A, CATEGORY_B), store.activeCategories().map { it.id }.sorted())
        assertEquals(listOf(TRANSACTION_A), store.allTransactions().map { it.id })
        assertEquals(listOf(SUBSCRIPTION_A), store.allSubscriptions().map { it.id })
        assertEquals(listOf(BUDGET_A), store.allBudgets().map { it.id })
        assertEquals(listOf(GOAL_A), store.allGoals().map { it.id })
        assertTrue(store.allBudgets().single().rollover)

        // The backup's own profile id never replaces the device identity; the
        // backup base currency is adopted.
        val profile = profiles.localProfile()!!
        assertEquals(DEVICE_PROFILE, profile.profileId)
        assertEquals("USD", profile.baseCurrency)
    }

    @Test
    fun restoreClearsTheOutboxConflictsAndCursor() = runTest {
        seedDeviceLedger()
        assertEquals(1, store.observeConflicts().first().size)
        assertEquals(42L, store.lastSeq())

        repository.restore(readyLedger(RICH_BACKUP))

        assertTrue(store.observeConflicts().first().isEmpty())
        assertEquals(0L, store.lastSeq())
        assertFalse(store.bootstrapDone())
        val cursor = store.observeSyncState().first()!!
        assertNull(cursor.lastSyncAt)
        assertNull(cursor.lastError)
    }

    @Test
    fun restoreQueuesOneCreatePerRestoredRow() = runTest {
        seedDeviceLedger()

        repository.restore(readyLedger(RICH_BACKUP))

        val outbox = store.pendingMutations(100)
        assertEquals(8, outbox.size)
        assertTrue(outbox.all { it.op == "create" && it.baseVersion == 0 })
        assertTrue(outbox.all { it.clientId == store.clientId() })
        assertEquals(outbox.size, outbox.map { it.entityId }.toSet().size)

        val byEntity = outbox.groupBy { it.entity }
        assertEquals(2, byEntity.getValue("account").size)
        assertEquals(2, byEntity.getValue("category").size)
        assertEquals(1, byEntity.getValue("transaction").size)
        assertEquals(1, byEntity.getValue("subscription").size)
        assertEquals(1, byEntity.getValue("budget").size)
        assertEquals(1, byEntity.getValue("goal").size)

        // Every payload is exactly the server create schema: no id, no version
        // and no timestamps, which the create models reject as extra fields.
        val activeAccount = byEntity.getValue("account").first()
        assertEquals(
            setOf(
                "name",
                "type",
                "currency",
                "institution",
                "opening_balance_minor",
                "archived",
            ),
            payloadKeys(activeAccount),
        )
        assertEquals(
            JsonPrimitive(false),
            Json.parseToJsonElement(activeAccount.payloadJson).jsonObject["archived"],
        )
        assertEquals(
            setOf("name", "kind", "parent_id", "color", "bucket"),
            payloadKeys(byEntity.getValue("category").first()),
        )
        assertEquals(
            setOf(
                "account_id",
                "date",
                "amount_minor",
                "currency",
                "counterparty",
                "description",
                "category_id",
                "notes",
                "source",
                "external_id",
            ),
            payloadKeys(byEntity.getValue("transaction").first()),
        )
        assertEquals(
            setOf(
                "merchant",
                "amount_minor",
                "currency",
                "cadence",
                "next_renewal",
                "status",
                "confidence",
                "direction",
            ),
            payloadKeys(byEntity.getValue("subscription").first()),
        )
        assertEquals(
            setOf("category_id", "period", "amount_minor", "currency", "rollover"),
            payloadKeys(byEntity.getValue("budget").first()),
        )
        assertEquals(
            setOf("name", "target_minor", "currency", "target_date", "account_id", "priority"),
            payloadKeys(byEntity.getValue("goal").first()),
        )
    }

    @Test
    fun restoreQueuesArchivedAccountsWithArchivedTrueAndActiveAccountsWithFalse() = runTest {
        seedDeviceLedger()
        val base = Json.parseToJsonElement(RICH_BACKUP).jsonObject
        val archivedAt = "2026-01-05T09:00:00Z"
        val accounts = base.arr("accounts").map { row ->
            if (row.string("id") == ACCOUNT_B) {
                JsonObject(row + mapOf("archived_at" to JsonPrimitive(archivedAt)))
            } else {
                row
            }
        }
        val backup = JsonObject(base + mapOf("accounts" to JsonArray(accounts)))

        assertEquals(BackupRestore.Restored, repository.restore(readyLedger(backup.toString())))

        assertEquals(archivedAt, store.account(ACCOUNT_B)?.archivedAt)
        assertNull(store.account(ACCOUNT_A)?.archivedAt)
        val outbox = store.pendingMutations(100).filter { it.entity == "account" }
        val active = outbox.single { it.entityId == ACCOUNT_A }
        val archived = outbox.single { it.entityId == ACCOUNT_B }
        val activePayload = Json.parseToJsonElement(active.payloadJson).jsonObject
        val archivedPayload = Json.parseToJsonElement(archived.payloadJson).jsonObject
        assertEquals(JsonPrimitive(false), activePayload["archived"])
        assertEquals(JsonPrimitive(true), archivedPayload["archived"])
        assertEquals(
            setOf(
                "name",
                "type",
                "currency",
                "institution",
                "opening_balance_minor",
                "archived",
            ),
            archivedPayload.keys,
        )
    }

    @Test
    fun restoreQueuesCategoriesParentBeforeChildForAChildFirstBackup() = runTest {
        seedDeviceLedger()
        val root = Json.parseToJsonElement(RICH_BACKUP).jsonObject
        val childFirst = JsonObject(
            root + mapOf("categories" to JsonArray(root.arr("categories").reversed())),
        )
        val ledger = readyLedger(childFirst.toString())
        assertEquals(listOf(CATEGORY_B, CATEGORY_A), ledger.categories.map { it.id })

        assertEquals(BackupRestore.Restored, repository.restore(ledger))

        val queued = store.pendingMutations(100)
            .filter { it.entity == "category" }
            .map { it.entityId }
        assertEquals(listOf(CATEGORY_A, CATEGORY_B), queued)
    }

    @Test
    fun restoreReadsOptionalFxRatesAndQueuesTheirCreates() = runTest {
        seedDeviceLedger()
        val base = Json.parseToJsonElement(RICH_BACKUP).jsonObject
        val withFx = JsonObject(
            base + mapOf(
                "fx_rates" to JsonArray(
                    listOf(
                        buildJsonObject {
                            put("id", FX_RATE_A)
                            put("from_currency", "USD")
                            put("to_currency", "EUR")
                            put("rate_date", "2026-05-01")
                            put("rate_micros", 800_000)
                            put("version", 2)
                            put("created_at", "2026-03-05T09:00:00Z")
                            put("updated_at", "2026-03-05T09:00:00Z")
                        },
                    ),
                ),
            ),
        )

        assertEquals(BackupRestore.Restored, repository.restore(readyLedger(withFx.toString())))

        val rate = store.allFxRates().single()
        assertEquals(FX_RATE_A, rate.id)
        assertEquals("USD", rate.fromCurrency)
        assertEquals("EUR", rate.toCurrency)
        assertEquals("2026-05-01", rate.rateDate)
        assertEquals(800_000L, rate.rateMicros)
        assertEquals(2, rate.version)

        val outbox = store.pendingMutations(100)
        assertEquals(9, outbox.size)
        val fxCreate = outbox.single { it.entity == "fx_rate" }
        assertEquals(FX_RATE_A, fxCreate.entityId)
        assertEquals("create", fxCreate.op)
        assertEquals(0, fxCreate.baseVersion)
        assertEquals(
            setOf("from_currency", "to_currency", "rate_date", "rate_micros", "source"),
            payloadKeys(fxCreate),
        )
    }

    @Test
    fun restoreKeepsFxRatesEmptyWhenTheBackupOmitsThem() = runTest {
        seedDeviceLedger()
        assertEquals(BackupRestore.Restored, repository.restore(readyLedger(RICH_BACKUP)))

        assertTrue(store.allFxRates().isEmpty())
        assertTrue(store.pendingMutations(100).none { it.entity == "fx_rate" })
    }

    @Test
    fun aFailedReplaceLeavesEverythingUnchanged() = runTest {
        seedDeviceLedger()
        val before = snapshot()

        val ledger = readyLedger(RICH_BACKUP)
        val broken = ledger.copy(accounts = ledger.accounts + ledger.accounts.first())

        assertTrue(repository.restore(broken) is BackupRestore.Refused)
        assertEquals(before, snapshot())
    }

    @Test
    fun aRejectedDocumentNeverReachesTheLedger() = runTest {
        seedDeviceLedger()
        val before = snapshot()

        assertTrue(repository.inspect("{".toByteArray()) is BackupInspection.Invalid)
        assertTrue(repository.inspect(RICH_BACKUP.toByteArray()) is BackupInspection.Ready)

        assertEquals(before, snapshot())
    }

    // --- local-only surface (S5) ------------------------------------------

    @Test
    fun aServerProfileCannotExportOrRestore() = runTest {
        seedDeviceLedger()
        profiles.local = null
        profiles.session = true
        val before = snapshot()

        val exported = repository.export() as BackupExport.Refused
        assertTrue(exported.message, exported.message.contains("server", ignoreCase = true))

        val restored = repository.restore(readyLedger(RICH_BACKUP))
        assertTrue(restored is BackupRestore.Refused)
        assertEquals(before, snapshot())
    }


    // --- encrypted backups (S1) ------------------------------------------

    @Test
    fun exportWithAPassphraseWritesAV2EnvelopeAndRestoresIt() = runTest {
        seedDeviceLedger()
        val passphrase = "correct horse battery staple"

        val exported = repository.export(passphrase) as BackupExport.Exported
        assertEquals("fin-backup-2026-12-14.json", exported.fileName)
        val root = Json.parseToJsonElement(exported.document).jsonObject
        assertEquals(
            listOf("kind", "schema_version", "encryption", "ciphertext"),
            root.keys.toList(),
        )
        assertEquals("2", root.string("schema_version"))
        assertFalse(exported.document.contains("\"accounts\""))
        assertTrue(repository.inspect(exported.document.toByteArray()) is BackupInspection.Invalid)

        val inspected = repository.inspect(exported.document.toByteArray(), passphrase)
        val ledger = (inspected as BackupInspection.Ready).ledger
        assertTrue(ledger.encrypted)
        assertEquals(exported.counts, ledger.counts)
        assertEquals(BackupRestore.Restored, repository.restore(ledger))
        assertEquals(exported.counts, (repository.export() as BackupExport.Exported).counts)
    }

    @Test
    fun aWrongPassphraseNeverTouchesTheLedger() = runTest {
        seedDeviceLedger()
        val before = snapshot()
        val exported = repository.export("right") as BackupExport.Exported

        val inspected = repository.inspect(exported.document.toByteArray(), "wrong")

        assertTrue(inspected is BackupInspection.WrongPassphrase)
        assertTrue(
            (inspected as BackupInspection.WrongPassphrase).message
                .contains("passphrase", ignoreCase = true),
        )
        assertEquals(before, snapshot())
    }

    @Test
    fun aV1PlaintextBackupStillImportsWithAPassphraseField() = runTest {
        val inspected = repository.inspect(RICH_BACKUP.toByteArray(), "unused")

        val ledger = (inspected as BackupInspection.Ready).ledger
        assertFalse(ledger.encrypted)
        assertEquals("USD", ledger.baseCurrency)
    }

    @Test
    fun aServerProfileCannotExportAnEncryptedBackup() = runTest {
        seedDeviceLedger()
        profiles.local = null
        profiles.session = true

        val exported = repository.export("passphrase") as BackupExport.Refused

        assertTrue(exported.message, exported.message.contains("server", ignoreCase = true))
    }

    // --- PRESERVE: existing LocalStore behavior ---------------------------

    @Test
    fun bootstrapReplaceStillWorksAfterARestore() = runTest {
        seedDeviceLedger()
        repository.restore(readyLedger(RICH_BACKUP))

        store.replaceFromBootstrap(
            BootstrapDto(
                accounts = listOf(
                    AccountDto(id = "a-server", name = "Server", type = "checking", currency = "EUR"),
                ),
                lastSeq = 9,
            ),
        )

        assertEquals(listOf("a-server"), store.allAccounts().map { it.id })
        assertTrue(store.observeTransactions().first().isEmpty())
        assertTrue(store.pendingMutations(10).isEmpty())
        assertTrue(store.bootstrapDone())
        assertEquals(9L, store.lastSeq())
    }

    @Test
    fun clearAllStillClearsTheLedgerOutboxAndCursor() = runTest {
        seedDeviceLedger()

        store.clearAll()

        assertTrue(store.allAccounts().isEmpty())
        assertTrue(store.allCategories().isEmpty())
        assertTrue(store.allTransactions().isEmpty())
        assertTrue(store.pendingMutations(10).isEmpty())
        assertEquals(0L, store.lastSeq())
        assertFalse(store.bootstrapDone())
    }

    // --- helpers ----------------------------------------------------------

    /** The seeded ledger plus one move, one pending create, one conflict and a cursor. */
    private suspend fun seedDeviceLedger() {
        LocalSeedRepository(
            store,
            now = { "2026-01-01T00:00:00Z" },
            nowMillis = { 1_000L },
            newId = { UUID(1, 100L + ids++).toString() },
        ).seedIfEmpty("EUR")
        deviceAccount = store.allAccounts().single().id

        store.upsertTransaction(
            TransactionEntity(
                id = DEVICE_TRANSACTION,
                accountId = deviceAccount,
                date = "2026-02-01",
                amountMinor = -1234,
                currency = "EUR",
                counterparty = "Market",
                description = "Groceries",
                categoryId = null,
                notes = null,
                source = "android",
                externalId = null,
                version = 0,
                createdAt = "2026-02-01T09:00:00Z",
                updatedAt = "2026-02-01T09:00:00Z",
            ),
        )
        store.putOutbox(
            OutboxMutationEntity(
                mutationId = UUID(2, 1).toString(),
                clientId = store.clientId(),
                entity = "transaction",
                entityId = DEVICE_TRANSACTION,
                op = "create",
                baseVersion = 0,
                payloadJson = "{}",
                createdAt = 1_000L,
            ),
        )
        store.putOutbox(
            OutboxMutationEntity(
                mutationId = UUID(2, 2).toString(),
                clientId = store.clientId(),
                entity = "transaction",
                entityId = "00000000-0000-0000-0000-0000000000ff",
                op = "update",
                baseVersion = 3,
                payloadJson = "{}",
                createdAt = 1_001L,
                state = OutboxMutationEntity.STATE_CONFLICT,
                serverVersion = 4,
                serverPayloadJson = "{}",
                conflictReason = "stale_base_version",
            ),
        )
        store.markBootstrapComplete(42)
        store.markSyncCompleted("2026-12-01T00:00:00Z")
        store.setLastSyncError("offline")
    }

    private suspend fun snapshot() = DeviceSnapshot(
        accounts = store.allAccounts(),
        categories = store.allCategories(),
        transactions = store.allTransactions(),
        subscriptions = store.allSubscriptions(),
        budgets = store.allBudgets(),
        goals = store.allGoals(),
        fxRates = store.allFxRates(),
        pending = store.pendingMutations(100),
        conflicts = store.observeConflicts().first(),
        cursor = store.observeSyncState().first(),
        profile = profiles.localProfile(),
    )

    private data class DeviceSnapshot(
        val accounts: List<AccountEntity>,
        val categories: List<CategoryEntity>,
        val transactions: List<TransactionEntity>,
        val subscriptions: List<SubscriptionEntity>,
        val budgets: List<BudgetEntity>,
        val goals: List<GoalEntity>,
        val fxRates: List<FxRateEntity>,
        val pending: List<PendingMutation>,
        val conflicts: List<OutboxMutationEntity>,
        val cursor: SyncStateEntity?,
        val profile: LocalProfile?,
    )

    private fun readyLedger(json: String): BackupLedger {
        val inspected = repository.inspect(json.toByteArray())
        assertTrue("expected Ready, got $inspected", inspected is BackupInspection.Ready)
        return (inspected as BackupInspection.Ready).ledger
    }

    private fun payloadKeys(mutation: PendingMutation): Set<String> =
        Json.parseToJsonElement(mutation.payloadJson).jsonObject.keys

    private fun fxRate(id: String, createdAt: String) = FxRateEntity(
        id = id,
        fromCurrency = "USD",
        toCurrency = "EUR",
        rateDate = "2026-05-01",
        rateMicros = 800_000,
        version = 0,
        createdAt = createdAt,
        updatedAt = createdAt,
    )

    private fun account(id: String, createdAt: String) = AccountEntity(
        id = id,
        name = "Cash ${id.takeLast(2)}",
        type = "cash",
        currency = "EUR",
        version = 0,
        createdAt = createdAt,
        updatedAt = createdAt,
    )

    private fun JsonObject.string(name: String): String? =
        (this[name] as? JsonPrimitive)?.content?.takeIf { it != "null" }

    private fun JsonObject.obj(name: String): JsonObject = this[name]!!.jsonObject

    private fun JsonObject.arr(name: String): List<JsonObject> =
        (this[name]!! as JsonArray).map { it.jsonObject }

    companion object {
        const val EXPORTED_AT = "2026-12-14T10:00:00Z"
        const val DEVICE_PROFILE = "0d0d0d0d-1111-4a4a-8a8a-0000000000d1"
        const val BACKUP_PROFILE = "6f1c1e2a-1111-4a4a-8a8a-0000000000a1"
        const val ACCOUNT_A = "aaaaaaaa-0000-4000-8000-000000000001"
        const val ACCOUNT_B = "aaaaaaaa-0000-4000-8000-000000000002"
        const val CATEGORY_A = "cccccccc-0000-4000-8000-000000000001"
        const val CATEGORY_B = "cccccccc-0000-4000-8000-000000000002"
        const val TRANSACTION_A = "77777777-0000-4000-8000-000000000001"
        const val SUBSCRIPTION_A = "55555555-0000-4000-8000-000000000001"
        const val BUDGET_A = "bbbbbbbb-0000-4000-8000-000000000001"
        const val GOAL_A = "99999999-0000-4000-8000-000000000001"
        const val FX_RATE_A = "ffffffff-0000-4000-8000-000000000001"
        const val FX_RATE_B = "ffffffff-0000-4000-8000-000000000002"
        const val DEVICE_TRANSACTION = "77777777-0000-4000-8000-0000000000ff"

        val RICH_BACKUP = """
            {
              "app": "fin",
              "kind": "fin-local-backup",
              "schema_version": 1,
              "exported_at": "2026-12-01T08:00:00Z",
              "app_version": "0.1.3",
              "profile": { "profile_id": "$BACKUP_PROFILE", "base_currency": "USD" },
              "accounts": [
                { "id": "$ACCOUNT_A", "name": "Cash", "type": "cash", "currency": "EUR",
                  "institution": null, "opening_balance_minor": 0, "archived_at": null,
                  "version": 2, "created_at": "2026-01-01T00:00:00Z",
                  "updated_at": "2026-01-02T00:00:00Z" },
                { "id": "$ACCOUNT_B", "name": "Savings", "type": "savings", "currency": "EUR",
                  "institution": "Bank", "opening_balance_minor": 50000, "archived_at": null,
                  "version": 1, "created_at": "2026-01-02T00:00:00Z",
                  "updated_at": "2026-01-02T00:00:00Z" }
              ],
              "categories": [
                { "id": "$CATEGORY_A", "parent_id": null, "name": "Salary", "kind": "income",
                  "color": null, "version": 1, "created_at": "2026-01-01T00:00:00Z",
                  "updated_at": "2026-01-01T00:00:00Z" },
                { "id": "$CATEGORY_B", "parent_id": "$CATEGORY_A", "name": "Bonus",
                  "kind": "income", "color": "#E23B2E", "version": 1,
                  "created_at": "2026-01-03T00:00:00Z",
                  "updated_at": "2026-01-03T00:00:00Z" }
              ],
              "transactions": [
                { "id": "$TRANSACTION_A", "account_id": "$ACCOUNT_A", "date": "2026-03-01",
                  "amount_minor": -500, "currency": "EUR", "counterparty": "Market",
                  "description": "Groceries", "category_id": "$CATEGORY_B", "notes": null,
                  "source": "manual", "external_id": null, "version": 3,
                  "created_at": "2026-03-01T09:00:00Z",
                  "updated_at": "2026-03-01T09:00:00Z" }
              ],
              "subscriptions": [
                { "id": "$SUBSCRIPTION_A", "merchant": "Stream", "amount_minor": 999,
                  "currency": "EUR", "cadence": "monthly", "next_renewal": "2026-04-01",
                  "status": "detected", "confidence": 80, "version": 1,
                  "created_at": "2026-03-02T09:00:00Z",
                  "updated_at": "2026-03-02T09:00:00Z" }
              ],
              "budgets": [
                { "id": "$BUDGET_A", "category_id": "$CATEGORY_B", "period": "month",
                  "amount_minor": 5000, "currency": "EUR", "rollover": true, "version": 1,
                  "created_at": "2026-03-03T09:00:00Z",
                  "updated_at": "2026-03-03T09:00:00Z" }
              ],
              "goals": [
                { "id": "$GOAL_A", "name": "Trip", "target_minor": 100000,
                  "currency": "EUR", "target_date": "2026-12-01", "account_id": "$ACCOUNT_B",
                  "version": 1, "created_at": "2026-03-04T09:00:00Z",
                  "updated_at": "2026-03-04T09:00:00Z" }
              ]
            }
        """.trimIndent()
    }
}
