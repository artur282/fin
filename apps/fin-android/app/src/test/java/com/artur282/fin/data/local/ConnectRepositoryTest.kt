package com.artur282.fin.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.artur282.fin.data.api.AccountDto
import com.artur282.fin.data.api.ApiException
import com.artur282.fin.data.api.AppliedMutationDto
import com.artur282.fin.data.api.AuthResponseDto
import com.artur282.fin.data.api.BootstrapDto
import com.artur282.fin.data.api.ConflictDto
import com.artur282.fin.data.api.MutationDto
import com.artur282.fin.data.api.PullResponseDto
import com.artur282.fin.data.api.PushResponseDto
import com.artur282.fin.data.api.TokenPairDto
import com.artur282.fin.data.api.UserDto
import com.artur282.fin.data.auth.LocalProfile
import com.artur282.fin.data.db.FinDatabase
import com.artur282.fin.data.db.LocalStore
import com.artur282.fin.data.db.OutboxMutationEntity
import com.artur282.fin.data.sync.SyncApi
import com.artur282.fin.data.sync.SyncGate
import com.artur282.fin.testing.FakeProfileStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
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
 * S10: connect a local profile to a server. The upload must run before any
 * bootstrap, a populated server is never overwritten, and any failure leaves
 * the local profile and its ledger exactly as they were.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class ConnectRepositoryTest {

    private lateinit var db: FinDatabase
    private lateinit var store: LocalStore
    private lateinit var profiles: FakeProfileStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, FinDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        store = LocalStore(db)
        profiles = FakeProfileStore(local = LocalProfile("profile-1", "EUR"))
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun uploadsTheOutboxBeforeTheFirstSyncAndThenPulls() = runTest {
        // A local profile with another base currency proves the server user's
        // base currency is stored on connect.
        profiles = FakeProfileStore(local = LocalProfile("profile-1", "USD"))
        LocalSeedRepository(store).seedIfEmpty("EUR")
        var accountsAtPush = -1
        val gateway = FakeGateway()
        gateway.beforeCall = { call -> if (call == "push") accountsAtPush = store.allAccounts().size }
        var connected = 0

        val outcome = repository(gateway) { connected += 1 }
            .connect(BASE_URL, "ana@example.com", "secret-123")

        assertEquals(ConnectOutcome.Connected, outcome)
        // The empty check, then the push, then the pull: never a bootstrap first.
        assertEquals(listOf("login", "snapshot", "push", "pull"), gateway.calls)
        assertEquals(1, gateway.pushes.size)
        assertEquals(8, gateway.pushes.single().size)
        // The seeded row is still there when the push runs: no destructive replace.
        assertEquals(1, accountsAtPush)
        assertEquals(1, store.allAccounts().size)
        assertTrue(store.pendingMutations(50).isEmpty())
        // The mirror now matches the server, so the next sync pulls.
        assertTrue(store.bootstrapDone())
        assertEquals(1, profiles.savedLogins.size)
        assertEquals(BASE_URL, profiles.savedLogins.single()[0])
        assertEquals("ana@example.com", profiles.savedLogins.single()[1])
        // The server user's base currency replaces the local profile's one.
        assertEquals("EUR", profiles.savedLogins.single()[4])
        assertEquals("EUR", profiles.baseCurrency())
        assertNull(profiles.localProfile())
        assertEquals(1, connected)
    }

    @Test
    fun theUploadedMutationsCarryTheLocalOutboxShape() = runTest {
        LocalSeedRepository(store).seedIfEmpty("EUR")
        val gateway = FakeGateway()

        connectLocal(gateway)

        val pushed = gateway.pushes.single()
        assertEquals(8, pushed.size)
        assertTrue(pushed.all { it.op == "create" && it.baseVersion == 0 })
        assertEquals(1, pushed.count { it.entity == "account" })
        assertEquals(7, pushed.count { it.entity == "category" })
    }

    @Test
    fun aServerWithDataIsNeverUploaded() = runTest {
        LocalSeedRepository(store).seedIfEmpty("EUR")
        val gateway = FakeGateway()
        gateway.snapshot = BootstrapDto(
            accounts = listOf(
                AccountDto(id = "server-account", name = "Server", type = "cash", currency = "EUR"),
            ),
            lastSeq = 4,
        )
        var connected = 0

        val outcome = repository(gateway) { connected += 1 }
            .connect(BASE_URL, "ana@example.com", "secret-123")

        assertEquals(ConnectOutcome.ServerHasData, outcome)
        assertEquals(listOf("login", "snapshot"), gateway.calls)
        assertTrue(gateway.pushes.isEmpty())
        // Nothing local changed: no tokens, same profile, same ledger.
        assertTrue(profiles.savedLogins.isEmpty())
        assertEquals(LocalProfile("profile-1", "EUR"), profiles.localProfile())
        assertEquals(1, store.allAccounts().size)
        assertEquals(8, store.pendingMutations(50).size)
        assertFalse(store.bootstrapDone())
        assertEquals(0, connected)
    }

    @Test
    fun useServerDataReplacesTheLocalRowsAndLeavesLocalMode() = runTest {
        LocalSeedRepository(store).seedIfEmpty("EUR")
        val gateway = FakeGateway()
        gateway.snapshot = BootstrapDto(
            accounts = listOf(
                AccountDto(id = "server-account", name = "Server", type = "cash", currency = "EUR"),
            ),
            lastSeq = 4,
        )
        var connected = 0
        val repository = repository(gateway) { connected += 1 }
        assertEquals(ConnectOutcome.ServerHasData, repository.connect(BASE_URL, "ana", "secret-123"))

        val outcome = repository.useServerData()

        assertEquals(ConnectOutcome.Connected, outcome)
        assertEquals(listOf("server-account"), store.allAccounts().map { it.id })
        assertTrue(store.pendingMutations(50).isEmpty())
        assertTrue(store.bootstrapDone())
        assertEquals(4L, store.lastSeq())
        assertNull(profiles.localProfile())
        assertEquals(1, profiles.savedLogins.size)
        assertEquals(1, connected)
    }

    @Test
    fun cancelDropsThePendingServerAndLeavesEverythingAlone() = runTest {
        LocalSeedRepository(store).seedIfEmpty("EUR")
        val gateway = FakeGateway()
        gateway.snapshot = BootstrapDto(lastSeq = 2)
            .copy(accounts = listOf(AccountDto("a", "Server", "cash", "EUR")))
        val repository = repository(gateway)
        assertEquals(ConnectOutcome.ServerHasData, repository.connect(BASE_URL, "ana", "secret-123"))

        repository.cancel()
        val outcome = repository.useServerData()

        assertTrue(outcome is ConnectOutcome.Failed)
        assertEquals(1, store.allAccounts().size)
        assertTrue(profiles.savedLogins.isEmpty())
        assertEquals(LocalProfile("profile-1", "EUR"), profiles.localProfile())
        // No second snapshot request: the pending auth is gone.
        assertEquals(listOf("login", "snapshot"), gateway.calls)
    }

    @Test
    fun anOfflinePushKeepsTheLocalProfileAndTheOutbox() = runTest {
        LocalSeedRepository(store).seedIfEmpty("EUR")
        val gateway = FakeGateway()
        gateway.pushHandler = { throw ApiException.offline() }
        var connected = 0

        val outcome = repository(gateway) { connected += 1 }
            .connect(BASE_URL, "ana@example.com", "secret-123")

        assertTrue(outcome is ConnectOutcome.Failed)
        assertEquals(LocalProfile("profile-1", "EUR"), profiles.localProfile())
        assertTrue(profiles.savedLogins.isEmpty())
        assertEquals(1, store.allAccounts().size)
        assertEquals(8, store.pendingMutations(50).size)
        assertFalse(store.bootstrapDone())
        assertEquals(0, connected)
    }

    @Test
    fun aPushConflictStopsBeforeTheMirrorIsTouched() = runTest {
        LocalSeedRepository(store).seedIfEmpty("EUR")
        val gateway = FakeGateway()
        gateway.pushHandler = { mutations ->
            PushResponseDto(
                conflicts = listOf(
                    ConflictDto(
                        mutationId = mutations.first().mutationId,
                        entity = mutations.first().entity,
                        entityId = mutations.first().entityId,
                        reason = "stale_base_version",
                    ),
                ),
            )
        }

        val outcome = repository(gateway).connect(BASE_URL, "ana@example.com", "secret-123")

        outcome as ConnectOutcome.Conflicted
        assertEquals(1, outcome.conflicts)
        assertEquals(
            "The server rejected 1 local change: stale_base_version. " +
                "Nothing was replaced on this device.",
            outcome.message,
        )
        // The flow stops at the push: no bootstrap, no pull, no cursor change.
        assertEquals(listOf("login", "snapshot", "push"), gateway.calls)
        assertFalse(store.bootstrapDone())
        assertEquals(0L, store.lastSeq())
        // The local profile, the rows and the queued mutation all survive.
        assertEquals(LocalProfile("profile-1", "EUR"), profiles.localProfile())
        assertTrue(profiles.savedLogins.isEmpty())
        assertEquals(1, store.allAccounts().size)
        assertEquals(7, store.activeCategories().size)
        assertEquals(8, store.pendingMutations(50).size)
        assertTrue(store.observeConflicts().first().isEmpty())
    }

    @Test
    fun aConflictInALaterBatchAlsoStopsBeforeThePull() = runTest {
        // An explicit clock keeps the seed rows strictly before the extras, so
        // the seed is always batch one and the rejected row lands in batch two.
        LocalSeedRepository(store, nowMillis = { 1_000L }).seedIfEmpty("EUR")
        // Eight seed rows plus these 92 fill the first batch of 100 exactly, so
        // it applies whole and the 50 rejected rows land in batch two.
        repeat(92) { index ->
            store.putOutbox(
                OutboxMutationEntity(
                    mutationId = "fill-$index",
                    clientId = store.clientId(),
                    entity = "transaction",
                    entityId = "fill-$index",
                    op = "create",
                    baseVersion = 0,
                    payloadJson = "{}",
                    createdAt = 2_000L + index,
                ),
            )
        }
        repeat(50) { index ->
            store.putOutbox(
                OutboxMutationEntity(
                    mutationId = "extra-$index",
                    clientId = store.clientId(),
                    entity = "transaction",
                    entityId = "tx-$index",
                    op = "create",
                    baseVersion = 0,
                    payloadJson = "{}",
                    createdAt = 3_000L + index,
                ),
            )
        }
        val gateway = FakeGateway()
        gateway.pushHandler = { mutations ->
            mutations.firstOrNull { it.entityId.startsWith("tx-") }?.let { rejected ->
                PushResponseDto(
                    conflicts = listOf(
                        ConflictDto(
                            mutationId = rejected.mutationId,
                            entity = rejected.entity,
                            entityId = rejected.entityId,
                            reason = "entity_exists",
                        ),
                    ),
                )
            } ?: PushResponseDto(
                applied = mutations.map {
                    AppliedMutationDto(it.mutationId, it.entityId, version = 1, seq = 1)
                },
                nextSeq = 1,
            )
        }

        val outcome = repository(gateway).connect(BASE_URL, "ana", "secret-123")

        outcome as ConnectOutcome.Conflicted
        assertEquals("entity_exists", outcome.message.substringAfter(": ").substringBefore("."))
        // login, snapshot, the seed batch, then the rejected transaction batch.
        assertEquals(listOf("login", "snapshot", "push", "push"), gateway.calls)
        assertFalse(store.bootstrapDone())
        // The applied first batch is gone from the queue; the rejected batch stays whole.
        assertEquals(50, store.pendingMutations(200).size)
        assertEquals(LocalProfile("profile-1", "EUR"), profiles.localProfile())
        assertTrue(profiles.savedLogins.isEmpty())
    }

    @Test
    fun registerIsUsedWhenTheServerHasNoUser() = runTest {
        profiles.local = LocalProfile("profile-1", "ARS")
        LocalSeedRepository(store).seedIfEmpty("ARS")
        val gateway = FakeGateway()
        gateway.loginResult = { throw ApiException(401, "unauthorized", "invalid credentials") }

        val outcome = repository(gateway).connect(BASE_URL, "ana@example.com", "secret-123")

        assertEquals(ConnectOutcome.Connected, outcome)
        assertEquals(listOf("login", "register", "snapshot", "push", "pull"), gateway.calls)
        assertEquals("ARS", gateway.registeredCurrencies.single())
        assertEquals(1, profiles.savedLogins.size)
    }

    @Test
    fun aBadPasswordOnAnExistingAccountReportsTheRegisterError() = runTest {
        LocalSeedRepository(store).seedIfEmpty("EUR")
        val gateway = FakeGateway()
        gateway.loginResult = { throw ApiException(401, "unauthorized", "invalid credentials") }
        gateway.registerResult = {
            throw ApiException(403, "forbidden", "registration is closed")
        }

        val outcome = repository(gateway).connect(BASE_URL, "ana@example.com", "wrong-pass")

        assertTrue(outcome is ConnectOutcome.Failed)
        assertEquals("registration is closed", (outcome as ConnectOutcome.Failed).message)
        assertTrue(gateway.pushes.isEmpty())
        assertTrue(profiles.savedLogins.isEmpty())
    }

    @Test
    fun anOfflineLoginNeverTriesToRegister() = runTest {
        val gateway = FakeGateway()
        gateway.loginResult = { throw ApiException.offline() }

        val outcome = repository(gateway).connect(BASE_URL, "ana@example.com", "secret-123")

        assertTrue(outcome is ConnectOutcome.Failed)
        assertEquals(listOf("login"), gateway.calls)
    }

    @Test
    fun batchesTheOutboxAtOneHundredMutations() = runTest {
        LocalSeedRepository(store).seedIfEmpty("EUR")
        repeat(142) { index ->
            store.putOutbox(
                OutboxMutationEntity(
                    mutationId = "extra-$index",
                    clientId = store.clientId(),
                    entity = "transaction",
                    entityId = "tx-$index",
                    op = "create",
                    baseVersion = 0,
                    payloadJson = "{}",
                    createdAt = 1000L + index,
                ),
            )
        }
        val gateway = FakeGateway()

        val outcome = repository(gateway).connect(BASE_URL, "ana", "secret-123")

        assertEquals(ConnectOutcome.Connected, outcome)
        assertEquals(listOf(100, 50), gateway.pushes.map { it.size })
    }

    private suspend fun connectLocal(gateway: FakeGateway): ConnectOutcome =
        repository(gateway).connect(BASE_URL, "ana", "secret-123")

    private fun repository(gateway: ConnectGateway, onConnected: () -> Unit = {}) =
        ConnectRepository(
            gateway = gateway,
            store = store,
            gate = SyncGate(),
            profiles = profiles,
            onConnected = onConnected,
            now = { "2026-12-14T10:00:00Z" },
        )

    private class FakeGateway : ConnectGateway {
        var loginResult: () -> AuthResponseDto = { auth("access-1") }
        var registerResult: () -> AuthResponseDto = { auth("access-registered") }
        var snapshot: BootstrapDto = BootstrapDto()
        var beforeCall: suspend (String) -> Unit = {}
        var pushHandler: (suspend (List<MutationDto>) -> PushResponseDto)? = null

        val calls = mutableListOf<String>()
        val pushes = mutableListOf<List<MutationDto>>()
        val registeredCurrencies = mutableListOf<String>()

        override suspend fun login(
            baseUrl: String,
            email: String,
            password: String,
        ): AuthResponseDto {
            calls += "login"
            return loginResult()
        }

        override suspend fun register(
            baseUrl: String,
            email: String,
            password: String,
            baseCurrency: String,
        ): AuthResponseDto {
            calls += "register"
            registeredCurrencies += baseCurrency
            return registerResult()
        }

        override fun authorized(baseUrl: String, auth: AuthResponseDto): SyncApi =
            FakeSyncApi(this)

        private class FakeSyncApi(private val gateway: FakeGateway) : SyncApi {
            override suspend fun bootstrap(): BootstrapDto {
                gateway.beforeCall("snapshot")
                gateway.calls += "snapshot"
                return gateway.snapshot
            }

            override suspend fun push(mutations: List<MutationDto>): PushResponseDto {
                gateway.beforeCall("push")
                gateway.calls += "push"
                gateway.pushes += mutations
                return gateway.pushHandler?.invoke(mutations)
                    ?: PushResponseDto(
                        applied = mutations.map {
                            AppliedMutationDto(it.mutationId, it.entityId, version = 1, seq = 1)
                        },
                        nextSeq = 1,
                    )
            }

            override suspend fun pull(since: Long, limit: Int): PullResponseDto {
                gateway.calls += "pull"
                return PullResponseDto(nextSeq = since, hasMore = false)
            }
        }
    }

    private companion object {
        const val BASE_URL = "http://fin.local"

        fun auth(accessToken: String) = AuthResponseDto(
            user = UserDto(
                id = "user-1",
                email = "ana@example.com",
                baseCurrency = "EUR",
                createdAt = "2026-01-01T00:00:00Z",
            ),
            tokens = TokenPairDto(
                accessToken = accessToken,
                refreshToken = "refresh-1",
                expiresIn = 900,
            ),
        )
    }
}