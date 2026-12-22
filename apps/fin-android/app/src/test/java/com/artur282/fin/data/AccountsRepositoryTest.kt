package com.artur282.fin.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.artur282.fin.data.api.AccountDto
import com.artur282.fin.data.api.AppliedMutationDto
import com.artur282.fin.data.api.BootstrapDto
import com.artur282.fin.data.api.PushResponseDto
import com.artur282.fin.data.db.AccountEntity
import com.artur282.fin.data.db.FinDatabase
import com.artur282.fin.data.db.LocalStore
import com.artur282.fin.data.db.OutboxMutationEntity
import com.artur282.fin.data.db.TransactionEntity
import com.artur282.fin.data.sync.SyncGate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class AccountsRepositoryTest {

    private lateinit var db: FinDatabase
    private lateinit var store: LocalStore

    private var nowIso = "2026-12-14T10:00:00Z"
    private var nowMs = 1_000L

    private lateinit var repo: AccountsRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, FinDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        store = LocalStore(db)
        repo = AccountsRepository(
            store = store,
            gate = SyncGate(),
            now = { nowIso },
            nowMillis = { nowMs },
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun createQueuesACreatePayloadWithNormalizedValuesAndArchivedFalse() = runTest {
        val id = repo.create(
            AccountInput(
                name = "  Checking  ",
                type = "checking",
                currency = " eur ",
                institution = "  Bank  ",
                openingBalanceMinor = 12_345,
            ),
        )

        val row = store.account(id)!!
        assertEquals("Checking", row.name)
        assertEquals("checking", row.type)
        assertEquals("EUR", row.currency)
        assertEquals("Bank", row.institution)
        assertEquals(12_345L, row.openingBalanceMinor)
        assertNull(row.archivedAt)
        assertEquals(0, row.version)
        assertEquals(nowIso, row.createdAt)
        assertEquals(nowIso, row.updatedAt)

        val mutation = store.outboxForEntity(id).single()
        assertEquals("account", mutation.entity)
        assertEquals("create", mutation.op)
        assertEquals(0, mutation.baseVersion)
        assertEquals(store.clientId(), store.pendingMutations(1).single().clientId)

        val payload = mutation.payload()
        assertEquals(
            setOf(
                "name",
                "type",
                "currency",
                "institution",
                "opening_balance_minor",
                "archived",
            ),
            payload.keys,
        )
        assertEquals(JsonPrimitive("Checking"), payload["name"])
        assertEquals(JsonPrimitive("checking"), payload["type"])
        assertEquals(JsonPrimitive("EUR"), payload["currency"])
        assertEquals(JsonPrimitive("Bank"), payload["institution"])
        assertEquals(JsonPrimitive(12_345L), payload["opening_balance_minor"])
        assertEquals(JsonPrimitive(false), payload["archived"])
    }

    @Test
    fun createNormalizesBlankInstitutionToNullAndDefaultsOpeningBalance() = runTest {
        val id = repo.create(
            AccountInput(name = "Wallet", type = "cash", currency = "usd", institution = "   "),
        )

        val row = store.account(id)!!
        assertNull(row.institution)
        assertEquals(0L, row.openingBalanceMinor)

        val payload = store.outboxForEntity(id).single().payload()
        assertEquals(JsonNull, payload["institution"])
        assertEquals(JsonPrimitive(0L), payload["opening_balance_minor"])
        assertEquals(JsonPrimitive(false), payload["archived"])
    }

    @Test
    fun validationRejectsInvalidInputsAndLeavesStorageUnchanged() = runTest {
        val invalid = listOf(
            AccountInput(name = "", type = "cash", currency = "EUR") to
                "Name must be 1 to 120 characters",
            AccountInput(name = "   ", type = "cash", currency = "EUR") to
                "Name must be 1 to 120 characters",
            AccountInput(name = "x".repeat(121), type = "cash", currency = "EUR") to
                "Name must be 1 to 120 characters",
            AccountInput(name = "Cash", type = "wallet", currency = "EUR") to
                "Choose a valid account type",
            AccountInput(name = "Cash", type = "cash", currency = "EU") to
                "Currency must be a 3-10 character uppercase code",
            AccountInput(name = "Cash", type = "cash", currency = "TOOLONGCODE1") to
                "Currency must be a 3-10 character uppercase code",
            AccountInput(name = "Cash", type = "cash", currency = "E1!") to
                "Currency must be a 3-10 character uppercase code",
            AccountInput(name = "Cash", type = "cash", currency = "EUR", institution = "x".repeat(121)) to
                "Institution must be 120 characters or fewer",
        )

        invalid.forEach { (input, message) ->
            expectIllegalArgument(message) { repo.create(input) }
        }

        assertTrue(store.allAccounts().isEmpty())
        assertEquals(0, store.observePendingCount().first())
    }

    @Test
    fun validationAcceptsBoundaryLengthsAndInt64OpeningBalance() = runTest {
        val longId = repo.create(
            AccountInput(
                name = "x".repeat(120),
                type = "credit_card",
                currency = "gbp",
                institution = "y".repeat(120),
                openingBalanceMinor = Long.MAX_VALUE,
            ),
        )
        val shortId = repo.create(
            AccountInput(
                name = "A",
                type = "other",
                currency = "jpy",
                openingBalanceMinor = Long.MIN_VALUE,
            ),
        )

        assertEquals(Long.MAX_VALUE, store.account(longId)?.openingBalanceMinor)
        assertEquals("GBP", store.account(longId)?.currency)
        assertEquals(Long.MIN_VALUE, store.account(shortId)?.openingBalanceMinor)
        assertEquals(2, store.allAccounts().size)
    }

    @Test
    fun updateCoalescesIntoThePendingCreatePayload() = runTest {
        val id = repo.create(AccountInput(name = "Cash", type = "cash", currency = "EUR"))
        val create = store.outboxForEntity(id).single()
        nowIso = "2026-12-14T11:00:00Z"
        nowMs = 2_000L

        repo.update(
            id,
            AccountInput(
                name = "Savings",
                type = "savings",
                currency = "USD",
                institution = "Bank",
                openingBalanceMinor = -500,
            ),
        )

        val row = store.account(id)!!
        assertEquals("Savings", row.name)
        assertEquals("savings", row.type)
        assertEquals("USD", row.currency)
        assertEquals("Bank", row.institution)
        assertEquals(-500L, row.openingBalanceMinor)
        assertEquals(0, row.version)
        assertEquals(nowIso, row.updatedAt)

        val mutations = store.outboxForEntity(id)
        assertEquals(1, mutations.size)
        val mutation = mutations.single()
        assertEquals(create.mutationId, mutation.mutationId)
        assertEquals("create", mutation.op)
        assertEquals(0, mutation.baseVersion)
        val payload = mutation.payload()
        assertEquals(
            setOf(
                "name",
                "type",
                "currency",
                "institution",
                "opening_balance_minor",
                "archived",
            ),
            payload.keys,
        )
        assertEquals(JsonPrimitive("Savings"), payload["name"])
        assertEquals(JsonPrimitive("USD"), payload["currency"])
        assertEquals(JsonPrimitive(-500L), payload["opening_balance_minor"])
        assertEquals(JsonPrimitive(false), payload["archived"])
    }

    @Test
    fun updateOfASyncedAccountQueuesAndCoalescesAnUpdatePayload() = runTest {
        bootstrap(accountDto("a1"))
        nowIso = "2026-12-14T11:00:00Z"
        nowMs = 2_000L

        repo.update(
            "a1",
            AccountInput(
                name = "Main",
                type = "checking",
                currency = "EUR",
                institution = null,
                openingBalanceMinor = 100,
            ),
        )

        val row = store.account("a1")!!
        assertEquals("Main", row.name)
        assertEquals(100L, row.openingBalanceMinor)
        assertEquals(1, row.version)
        assertEquals(nowIso, row.updatedAt)

        val first = store.outboxForEntity("a1").single()
        assertEquals("update", first.op)
        assertEquals(1, first.baseVersion)
        val payload = first.payload()
        assertEquals(
            setOf("name", "type", "currency", "institution", "opening_balance_minor"),
            payload.keys,
        )
        assertEquals(JsonPrimitive("Main"), payload["name"])
        assertEquals(JsonNull, payload["institution"])
        assertEquals(JsonPrimitive(100L), payload["opening_balance_minor"])

        nowIso = "2026-12-14T12:00:00Z"
        repo.update(
            "a1",
            AccountInput(
                name = "Main 2",
                type = "savings",
                currency = "EUR",
                openingBalanceMinor = 200,
            ),
        )
        val second = store.outboxForEntity("a1").single()
        assertEquals(first.mutationId, second.mutationId)
        assertEquals("update", second.op)
        assertEquals(1, second.baseVersion)
        assertEquals(JsonPrimitive("Main 2"), second.payload()["name"])
        assertEquals(JsonPrimitive(200L), second.payload()["opening_balance_minor"])
    }

    @Test
    fun currencyChangeIsRejectedOnlyWhileTheAccountHasLiveTransactions() = runTest {
        bootstrap(accountDto("a1"))
        store.upsertTransaction(
            TransactionEntity(
                id = "t1",
                accountId = "a1",
                date = "2026-12-01",
                amountMinor = -100,
                currency = "EUR",
                version = 1,
            ),
        )

        expectIllegalArgument("Cannot change the currency of an account that has transactions") {
            repo.update(
                "a1",
                AccountInput(name = "Checking", type = "checking", currency = "USD"),
            )
        }
        assertEquals("EUR", store.account("a1")?.currency)
        assertTrue(store.outboxForEntity("a1").isEmpty())

        // A soft-deleted transaction is not live and does not block the change.
        store.upsertTransaction(
            store.transaction("t1")!!.copy(deletedAt = "2026-12-14T10:00:00Z"),
        )
        repo.update(
            "a1",
            AccountInput(name = "Checking", type = "checking", currency = "USD"),
        )
        assertEquals("USD", store.account("a1")?.currency)
        assertEquals(
            JsonPrimitive("USD"),
            store.outboxForEntity("a1").single().payload()["currency"],
        )
    }

    @Test
    fun archiveAndUnarchiveCoalesceIntoAnArchivedFlagPayload() = runTest {
        bootstrap(accountDto("a1"))
        nowIso = "2026-12-14T11:00:00Z"
        nowMs = 2_000L

        repo.archive("a1")

        assertEquals(nowIso, store.account("a1")?.archivedAt)
        assertEquals(nowIso, store.account("a1")?.updatedAt)
        val archived = store.outboxForEntity("a1").single()
        assertEquals("update", archived.op)
        assertEquals(1, archived.baseVersion)
        assertEquals(
            mapOf("archived" to JsonPrimitive(true)),
            archived.payload(),
        )

        // Archiving an already archived account is a no-op.
        nowIso = "2026-12-14T11:30:00Z"
        repo.archive("a1")
        assertEquals("2026-12-14T11:00:00Z", store.account("a1")?.archivedAt)
        assertEquals(1, store.outboxForEntity("a1").size)

        nowIso = "2026-12-14T12:00:00Z"
        repo.unarchive("a1")

        assertNull(store.account("a1")?.archivedAt)
        assertEquals(nowIso, store.account("a1")?.updatedAt)
        val restored = store.outboxForEntity("a1").single()
        assertEquals(archived.mutationId, restored.mutationId)
        assertEquals("update", restored.op)
        assertEquals(1, restored.baseVersion)
        assertEquals(mapOf("archived" to JsonPrimitive(false)), restored.payload())
    }

    @Test
    fun archivingMergesWithAPendingEditAndEditingKeepsAPendingArchiveFlag() = runTest {
        bootstrap(accountDto("a1"), accountDto("a2"))

        repo.update(
            "a1",
            AccountInput(
                name = "Renamed",
                type = "checking",
                currency = "EUR",
                institution = null,
                openingBalanceMinor = 42,
            ),
        )
        repo.archive("a1")

        val archivedAfterEdit = store.outboxForEntity("a1").single().payload()
        assertEquals(
            setOf(
                "name", "type", "currency", "institution",
                "opening_balance_minor", "archived",
            ),
            archivedAfterEdit.keys,
        )
        assertEquals(JsonPrimitive("Renamed"), archivedAfterEdit["name"])
        assertEquals(JsonPrimitive(42L), archivedAfterEdit["opening_balance_minor"])
        assertEquals(JsonPrimitive(true), archivedAfterEdit["archived"])

        repo.archive("a2")
        repo.update(
            "a2",
            AccountInput(
                name = "Edited while archived",
                type = "savings",
                currency = "EUR",
                openingBalanceMinor = 7,
            ),
        )
        val editedAfterArchive = store.outboxForEntity("a2").single().payload()
        assertEquals(
            setOf(
                "name", "type", "currency", "institution",
                "opening_balance_minor", "archived",
            ),
            editedAfterArchive.keys,
        )
        assertEquals(JsonPrimitive("Edited while archived"), editedAfterArchive["name"])
        assertEquals(JsonPrimitive(true), editedAfterArchive["archived"])
    }

    @Test
    fun archivingAnUnsyncedCreateQueuesAnArchiveUpdateAfterTheCreate() = runTest {
        // Same millisecond for both calls: the archive update must still sort later.
        nowMs = 5_000L
        val id = repo.create(AccountInput(name = "Daily", type = "cash", currency = "EUR"))
        nowIso = "2026-12-14T10:05:00Z"

        repo.archive(id)

        assertEquals(nowIso, store.account(id)?.archivedAt)
        val mutations = store.outboxForEntity(id)
        assertEquals(2, mutations.size)
        val create = mutations[0]
        val archive = mutations[1]
        assertEquals("create", create.op)
        assertEquals(0, create.baseVersion)
        assertEquals("update", archive.op)
        assertEquals(1, archive.baseVersion)
        assertTrue(archive.createdAt > create.createdAt)
        assertEquals(mapOf("archived" to JsonPrimitive(true)), archive.payload())
        // Active creates carry archived false; the archive update still follows.
        assertEquals(
            setOf(
                "name",
                "type",
                "currency",
                "institution",
                "opening_balance_minor",
                "archived",
            ),
            create.payload().keys,
        )
        assertEquals(JsonPrimitive(false), create.payload()["archived"])

        // Editing while archived rewrites the create payload and keeps the archive update.
        repo.update(
            id,
            AccountInput(
                name = "Daily wallet",
                type = "cash",
                currency = "EUR",
                openingBalanceMinor = 250,
            ),
        )
        val afterEdit = store.outboxForEntity(id)
        assertEquals(2, afterEdit.size)
        assertEquals(create.mutationId, afterEdit[0].mutationId)
        assertEquals(archive.mutationId, afterEdit[1].mutationId)
        assertEquals(JsonPrimitive("Daily wallet"), afterEdit[0].payload()["name"])
        assertEquals(JsonPrimitive(250L), afterEdit[0].payload()["opening_balance_minor"])
        assertEquals(JsonPrimitive(true), afterEdit[0].payload()["archived"])
        assertEquals(mapOf("archived" to JsonPrimitive(true)), afterEdit[1].payload())

        // Push order: the create assigns version 1, then the archive update applies on top.
        store.applyPushResult(
            PushResponseDto(
                applied = listOf(
                    AppliedMutationDto(
                        create.mutationId,
                        id,
                        version = 1,
                        seq = 1,
                    ),
                    AppliedMutationDto(
                        archive.mutationId,
                        id,
                        version = 2,
                        seq = 2,
                    ),
                ),
            ),
        )
        assertEquals(2, store.account(id)?.version)
        assertTrue(store.outboxForEntity(id).isEmpty())

        // Archiving then unarchiving an unsynced create drops the pointless update.
        val second = repo.create(AccountInput(name = "Temp", type = "cash", currency = "EUR"))
        repo.archive(second)
        repo.unarchive(second)
        val remaining = store.outboxForEntity(second)
        assertEquals(1, remaining.size)
        assertEquals("create", remaining.single().op)
        assertNull(store.account(second)?.archivedAt)
    }

    @Test
    fun editingAndUnarchivingARestoredArchivedCreateUpdatesItsArchivedFlag() = runTest {
        store.inTransaction {
            store.putAccount(
                AccountEntity(
                    id = "restored",
                    name = "Old savings",
                    type = "savings",
                    currency = "EUR",
                    archivedAt = "2026-01-05T09:00:00Z",
                    version = 1,
                    createdAt = "2026-01-01T00:00:00Z",
                    updatedAt = "2026-01-05T09:00:00Z",
                ),
            )
            store.putOutbox(
                OutboxMutationEntity(
                    mutationId = "restored-create",
                    clientId = store.clientId(),
                    entity = "account",
                    entityId = "restored",
                    op = "create",
                    baseVersion = 0,
                    payloadJson = """{"name":"Old savings","type":"savings","currency":"EUR","institution":null,"opening_balance_minor":0,"archived":true}""",
                    createdAt = 1_000L,
                ),
            )
        }

        repo.update(
            "restored",
            AccountInput(
                name = "Edited savings",
                type = "savings",
                currency = "EUR",
                openingBalanceMinor = 10,
            ),
        )

        val edited = store.outboxForEntity("restored").single()
        assertEquals("create", edited.op)
        assertEquals(JsonPrimitive("Edited savings"), edited.payload()["name"])
        assertEquals(JsonPrimitive(true), edited.payload()["archived"])

        repo.unarchive("restored")

        assertNull(store.account("restored")?.archivedAt)
        val unarchived = store.outboxForEntity("restored").single()
        assertEquals("create", unarchived.op)
        assertEquals(JsonPrimitive(false), unarchived.payload()["archived"])
    }

    @Test
    fun writesAreRejectedWhileTheAccountHasAnUnresolvedConflict() = runTest {
        bootstrap(accountDto("a1"))
        store.putOutbox(
            OutboxMutationEntity(
                mutationId = "m1",
                clientId = store.clientId(),
                entity = "account",
                entityId = "a1",
                op = "update",
                baseVersion = 1,
                payloadJson = """{"name":"Server name"}""",
                createdAt = 1,
                state = OutboxMutationEntity.STATE_CONFLICT,
                serverVersion = 2,
                conflictReason = "stale_base_version",
            ),
        )

        expectIllegalState("Resolve the conflict on this account first") {
            repo.update(
                "a1",
                AccountInput(name = "Local name", type = "checking", currency = "EUR"),
            )
        }
        expectIllegalState("Resolve the conflict on this account first") {
            repo.archive("a1")
        }
        assertEquals("Checking", store.account("a1")?.name)
        assertNull(store.account("a1")?.archivedAt)
        assertEquals(1, store.outboxForEntity("a1").size)
    }

    @Test
    fun updateAndArchiveRejectMissingOrDeletedAccounts() = runTest {
        expectIllegalArgument("Account not found") {
            repo.update(
                "missing",
                AccountInput(name = "Name", type = "cash", currency = "EUR"),
            )
        }
        expectIllegalArgument("Account not found") { repo.archive("missing") }

        bootstrap(
            accountDto("deleted").copy(
                deletedAt = "2026-12-14T09:00:00Z",
                version = 2,
            ),
        )
        expectIllegalArgument("This account was deleted") {
            repo.update(
                "deleted",
                AccountInput(name = "Name", type = "cash", currency = "EUR"),
            )
        }
        expectIllegalArgument("This account was deleted") { repo.unarchive("deleted") }
    }

    private suspend fun bootstrap(vararg accounts: AccountDto) {
        store.replaceFromBootstrap(BootstrapDto(accounts = accounts.toList(), lastSeq = 1))
    }

    private fun accountDto(id: String) = AccountDto(
        id = id,
        name = "Checking",
        type = "checking",
        currency = "EUR",
        version = 1,
    )

    private fun OutboxMutationEntity.payload(): JsonObject =
        Json.parseToJsonElement(payloadJson) as JsonObject

    private suspend fun expectIllegalArgument(message: String, block: suspend () -> Unit) {
        try {
            block()
            fail("Expected IllegalArgumentException: $message")
        } catch (e: IllegalArgumentException) {
            assertEquals(message, e.message)
        }
    }

    private suspend fun expectIllegalState(message: String, block: suspend () -> Unit) {
        try {
            block()
            fail("Expected IllegalStateException: $message")
        } catch (e: IllegalStateException) {
            assertEquals(message, e.message)
        }
    }
}
