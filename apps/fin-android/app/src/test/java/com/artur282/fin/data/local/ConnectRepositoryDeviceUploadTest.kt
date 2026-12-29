package com.artur282.fin.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.artur282.fin.data.api.AIProviderCreateRequest
import com.artur282.fin.data.api.AppliedMutationDto
import com.artur282.fin.data.api.AuthResponseDto
import com.artur282.fin.data.api.BootstrapDto
import com.artur282.fin.data.api.GoalMilestoneCreateRequest
import com.artur282.fin.data.api.InvestmentCreateRequestDto
import com.artur282.fin.data.api.MutationDto
import com.artur282.fin.data.api.PlannedEventCreateRequestDto
import com.artur282.fin.data.api.PlanningSettingsUpdateDto
import com.artur282.fin.data.api.PullResponseDto
import com.artur282.fin.data.api.PushResponseDto
import com.artur282.fin.data.api.ReminderCreateRequestDto
import com.artur282.fin.data.api.TokenPairDto
import com.artur282.fin.data.api.TransferCreateRequest
import com.artur282.fin.data.api.UserDto
import com.artur282.fin.data.auth.LocalProfile
import com.artur282.fin.data.db.AccountEntity
import com.artur282.fin.data.db.FinDatabase
import com.artur282.fin.data.db.GoalEntity
import com.artur282.fin.data.db.GoalMilestoneEntity
import com.artur282.fin.data.db.InvestmentEntity
import com.artur282.fin.data.db.LocalAiProviderEntity
import com.artur282.fin.data.db.LocalStore
import com.artur282.fin.data.db.PlannedEventEntity
import com.artur282.fin.data.db.PlanningSettingsEntity
import com.artur282.fin.data.db.ReminderEntity
import com.artur282.fin.data.sync.SyncApi
import com.artur282.fin.data.sync.SyncGate
import com.artur282.fin.testing.FakeProfileStore
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

private class RecordingKeyStore : LocalAiKeyStore {
    val keys = mutableMapOf<String, String>()
    override fun save(providerId: String, apiKey: String) {
        keys[providerId] = apiKey
    }
    override fun get(providerId: String): String? = keys[providerId]
    override fun delete(providerId: String) {
        keys.remove(providerId)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class ConnectRepositoryDeviceUploadTest {

    private lateinit var db: FinDatabase
    private lateinit var store: LocalStore
    private lateinit var profiles: FakeProfileStore
    private lateinit var keys: RecordingKeyStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, FinDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        store = LocalStore(db)
        profiles = FakeProfileStore(local = LocalProfile("profile-1", "EUR"))
        keys = RecordingKeyStore()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun uploadsDeviceLocalDataOnConnectAndClearsItAfterSuccess() = runTest {
        seedDeviceLocalData()
        val gateway = FakeGateway(keys)
        val repository = ConnectRepository(
            gateway = gateway,
            store = store,
            gate = SyncGate(),
            profiles = profiles,
            aiKeys = keys,
            onConnected = {},
            now = { "2026-12-29T12:00:00Z" },
        )

        assertEquals(ConnectOutcome.Connected, repository.connect(BASE_URL, EMAIL, PASSWORD))

        val uploader = gateway.uploader
        assertEquals(
            listOf(
                "transfer",
                "planningSettings",
                "plannedEvent",
                "reminder",
                "investment",
                "goalMilestone:goal-1",
                "aiProvider:openai",
            ),
            uploader.calls,
        )
        assertEquals("sk-local-key", uploader.providerRequests.single().apiKey)
        assertEquals(1, uploader.transferRequests.size)
        assertEquals(30_000L, uploader.transferRequests.single().amountMinor)

        // The server owns the data now: device-local rows, markers and AI keys are gone.
        assertTrue(store.allPlannedEvents().isEmpty())
        assertTrue(store.allReminders().isEmpty())
        assertTrue(store.allInvestments().isEmpty())
        assertTrue(store.allMilestones().isEmpty())
        assertTrue(store.allLocalAiProviders().isEmpty())
        assertTrue(store.uploadMarkerKeys().isEmpty())
        assertTrue(keys.keys.isEmpty())
        assertNull(profiles.localProfile())
        assertEquals(1, profiles.savedLogins.size)
    }

    @Test
    fun failedDeviceUploadKeepsLocalDataAndRetrySkipsUploadedItems() = runTest {
        seedDeviceLocalData()
        val gateway = FakeGateway(keys)
        gateway.uploader.failOnce = "investment"
        val repository = ConnectRepository(
            gateway = gateway,
            store = store,
            gate = SyncGate(),
            profiles = profiles,
            aiKeys = keys,
            onConnected = {},
            now = { "2026-12-29T12:00:00Z" },
        )

        val first = repository.connect(BASE_URL, EMAIL, PASSWORD)
        assertTrue(first is ConnectOutcome.Failed)
        // Local profile and device-local data stay intact.
        assertEquals("profile-1", profiles.localProfile()?.profileId)
        assertTrue(profiles.savedLogins.isEmpty())
        assertEquals(1, store.allPlannedEvents().size)
        assertEquals(1, store.allInvestments().size)
        assertEquals("sk-local-key", keys.get("provider-1"))
        // Items before the failure are marked so a retry does not duplicate them.
        assertTrue(store.allMilestones().isNotEmpty())
        assertEquals(1, store.uploadMarker("transfer:transfer-1")?.let { 1 } ?: 0)
        val callsAfterFirst = gateway.uploader.calls.toList()

        // The server now has data (the push/earlier uploads ran); the resume
        // marker lets the same account finish instead of prompting overwrite.
        gateway.nonEmpty = true
        gateway.uploader.calls.clear()
        val second = repository.connect(BASE_URL, EMAIL, PASSWORD)

        assertEquals(ConnectOutcome.Connected, second)
        assertEquals(
            listOf("investment", "goalMilestone:goal-1", "aiProvider:openai"),
            gateway.uploader.calls,
        )
        assertTrue(callsAfterFirst.contains("reminder"))
        assertTrue(store.allInvestments().isEmpty())
        assertNull(profiles.localProfile())
        assertEquals(1, profiles.savedLogins.size)
    }

    @Test
    fun populatedServerStillRequiresExplicitUseServerDataWithoutResumeMarker() = runTest {
        seedDeviceLocalData()
        val gateway = FakeGateway(keys)
        gateway.nonEmpty = true
        val repository = ConnectRepository(
            gateway = gateway,
            store = store,
            gate = SyncGate(),
            profiles = profiles,
            aiKeys = keys,
            onConnected = {},
            now = { "2026-12-29T12:00:00Z" },
        )

        val outcome = repository.connect(BASE_URL, EMAIL, PASSWORD)
        assertEquals(ConnectOutcome.ServerHasData, outcome)
        assertTrue(gateway.uploader.calls.isEmpty())
        assertEquals("profile-1", profiles.localProfile()?.profileId)
    }

    private suspend fun seedDeviceLocalData() {
        store.putAccount(AccountEntity(id = "acc-1", name = "Cash", type = "cash", currency = "EUR"))
        store.putAccount(AccountEntity(id = "acc-2", name = "Savings", type = "savings", currency = "EUR"))
        LocalTransfers.create(
            store,
            SyncGate(),
            TransferCreateRequest(
                fromAccountId = "acc-1",
                toAccountId = "acc-2",
                date = "2026-12-20",
                amountMinor = 30_000,
                description = "Move to savings",
            ),
            now = { "2026-12-20T10:00:00Z" },
        )
        // Rename the generated transfer id to a stable marker key expectation.
        val legs = store.allTransactions().filter { it.transferId != null }
        val originalId = legs.first().transferId!!
        for (leg in legs) store.upsertTransaction(leg.copy(transferId = "transfer-1"))
        assertTrue(originalId.isNotBlank())

        store.putPlanningSettings(
            PlanningSettingsEntity(
                id = 1,
                needsPct = 60,
                wantsPct = 20,
                savingsPct = 20,
                expectedMonthlyIncomeMinor = 300_000,
            ),
        )
        store.putPlannedEvent(
            PlannedEventEntity(
                id = "event-1",
                name = "Bonus",
                date = "2027-01-15",
                direction = "income",
                amountMinor = 50_000,
                currency = "EUR",
                accountId = "acc-1",
                createdAt = "2026-12-21T10:00:00Z",
            ),
        )
        store.putReminder(
            ReminderEntity(
                id = "reminder-1",
                title = "Pay rent",
                dueDate = "2027-01-01",
                cadence = "monthly",
                createdAt = "2026-12-21T11:00:00Z",
            ),
        )
        store.putInvestment(
            InvestmentEntity(
                id = "investment-1",
                name = "World ETF",
                symbol = "IWDA",
                assetClass = "etf",
                investedMinor = 10_000,
                currentValueMinor = 12_000,
                currency = "EUR",
                createdAt = "2026-12-21T12:00:00Z",
            ),
        )
        store.putGoal(
            GoalEntity(
                id = "goal-1",
                name = "Trip",
                targetMinor = 100_000,
                currency = "EUR",
                targetDate = "2027-12-31",
                createdAt = "2026-12-21T13:00:00Z",
            ),
        )
        store.putMilestones(
            listOf(
                GoalMilestoneEntity(
                    id = "milestone-1",
                    goalId = "goal-1",
                    name = "First half",
                    targetMinor = 50_000,
                    targetDate = "2027-06-30",
                    createdAt = "2026-12-21T14:00:00Z",
                ),
            ),
        )
        store.putLocalAiProvider(
            LocalAiProviderEntity(
                id = "provider-1",
                provider = "openai",
                model = "gpt-4o-mini",
                enabled = true,
                createdAt = "2026-12-21T15:00:00Z",
            ),
        )
        keys.save("provider-1", "sk-local-key")
        assertTrue(store.allTransactions().isNotEmpty())
    }

    private class FakeGateway(private val keys: RecordingKeyStore) : ConnectGateway {
        val uploader = FakeUploader()
        var nonEmpty = false

        override suspend fun login(
            baseUrl: String,
            email: String,
            password: String,
        ): AuthResponseDto = auth()

        override suspend fun register(
            baseUrl: String,
            email: String,
            password: String,
            baseCurrency: String,
        ): AuthResponseDto = auth()

        override fun authorized(baseUrl: String, auth: AuthResponseDto): SyncApi =
            FakeSyncApi(this)

        override fun authorizedUploader(
            baseUrl: String,
            auth: AuthResponseDto,
        ): DeviceLocalUploader = uploader

        fun snapshot(): BootstrapDto =
            if (nonEmpty) {
                BootstrapDto(
                    accounts = listOf(
                        com.artur282.fin.data.api.AccountDto(
                            id = "acc-1",
                            name = "Cash",
                            type = "cash",
                            currency = "EUR",
                        ),
                    ),
                )
            } else {
                BootstrapDto()
            }

        private fun auth() = AuthResponseDto(
            user = UserDto(
                id = "user-1",
                email = EMAIL,
                baseCurrency = "EUR",
                createdAt = "2026-01-01T00:00:00Z",
            ),
            tokens = TokenPairDto(
                accessToken = "access-1",
                refreshToken = "refresh-1",
                expiresIn = 900,
            ),
        )
    }

    private class FakeSyncApi(private val gateway: FakeGateway) : SyncApi {
        override suspend fun bootstrap(): BootstrapDto = gateway.snapshot()
        override suspend fun push(mutations: List<MutationDto>): PushResponseDto =
            PushResponseDto(
                applied = mutations.map {
                    AppliedMutationDto(it.mutationId, it.entityId, version = 1, seq = 1)
                },
                nextSeq = 1,
            )
        override suspend fun pull(since: Long, limit: Int): PullResponseDto =
            PullResponseDto(nextSeq = since, hasMore = false)
    }

    private class FakeUploader : DeviceLocalUploader {
        val calls = mutableListOf<String>()
        val providerRequests = mutableListOf<AIProviderCreateRequest>()
        val transferRequests = mutableListOf<TransferCreateRequest>()
        var failOnce: String? = null

        private fun maybeFail(call: String) {
            if (failOnce == call) {
                failOnce = null
                throw IllegalStateException("Simulated failure on $call")
            }
        }

        override suspend fun createTransfer(request: TransferCreateRequest) {
            calls.add("transfer")
            maybeFail("transfer")
            transferRequests.add(request)
        }

        override suspend fun updatePlanningSettings(request: PlanningSettingsUpdateDto) {
            calls.add("planningSettings")
            maybeFail("planningSettings")
        }

        override suspend fun createPlannedEvent(request: PlannedEventCreateRequestDto) {
            calls.add("plannedEvent")
            maybeFail("plannedEvent")
        }

        override suspend fun createReminder(request: ReminderCreateRequestDto) {
            calls.add("reminder")
            maybeFail("reminder")
        }

        override suspend fun createInvestment(request: InvestmentCreateRequestDto) {
            calls.add("investment")
            maybeFail("investment")
        }

        override suspend fun createGoalMilestone(goalId: String, request: GoalMilestoneCreateRequest) {
            calls.add("goalMilestone:$goalId")
            maybeFail("goalMilestone:$goalId")
        }

        override suspend fun createAiProvider(request: AIProviderCreateRequest) {
            calls.add("aiProvider:${request.provider}")
            maybeFail("aiProvider:${request.provider}")
            providerRequests.add(request)
        }
    }

    private companion object {
        const val BASE_URL = "http://fin.local"
        const val EMAIL = "ana@example.com"
        const val PASSWORD = "secret-123"
    }
}
