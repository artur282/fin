package com.artur282.fin

import android.app.Application
import android.content.Context
import com.artur282.fin.data.AccountsRepository
import com.artur282.fin.data.FxRatesRepository
import com.artur282.fin.data.LedgerReader
import com.artur282.fin.data.MovesRepository
import com.artur282.fin.data.SessionRepository
import com.artur282.fin.data.api.FinApiClient
import com.artur282.fin.data.auth.TokenStore
import com.artur282.fin.data.db.FinDatabase
import com.artur282.fin.data.db.LocalStore
import com.artur282.fin.data.local.AndroidPdfPageRenderer
import com.artur282.fin.data.local.ApiConnectGateway
import com.artur282.fin.data.local.ConnectRepository
import com.artur282.fin.data.local.EncryptedLocalAiKeyStore
import com.artur282.fin.data.local.LocalAiRepository
import com.artur282.fin.data.local.LocalEntityWriter
import com.artur282.fin.data.local.LocalFeatureApi
import com.artur282.fin.data.local.LocalLedgerRepository
import com.artur282.fin.data.local.LocalProfileRepository
import com.artur282.fin.data.local.LocalSeedRepository
import com.artur282.fin.data.sync.SyncEngine
import com.artur282.fin.data.sync.SyncGate
import com.artur282.fin.data.sync.SyncScheduler
import com.artur282.fin.data.update.UpdateManager
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json

/**
 * Hand-rolled composition root. A scaffold this small does not justify a DI
 * framework: the container is created once and read from the activity and the
 * sync worker.
 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val tokenStore: TokenStore = TokenStore(appContext)
    val api: FinApiClient = FinApiClient(tokenStore)

    private val database: FinDatabase = FinDatabase.build(appContext)
    val localStore: LocalStore = LocalStore(database)
    private val syncGate = SyncGate()

    val syncEngine: SyncEngine = SyncEngine(api, localStore, syncGate)
    val movesRepository: MovesRepository = MovesRepository(localStore, syncGate)
    val accountsRepository: AccountsRepository = AccountsRepository(localStore, syncGate)
    val fxRatesRepository: FxRatesRepository = FxRatesRepository(localStore, syncGate)
    val syncScheduler: SyncScheduler = SyncScheduler(appContext)
    val updateManager: UpdateManager = UpdateManager(appContext)

    // Local mode (S1-S6): a profile with no tokens, a seed and Room-backed reads.
    private val localSeed: LocalSeedRepository = LocalSeedRepository(localStore)
    val localProfiles: LocalProfileRepository = LocalProfileRepository(tokenStore, localSeed)
    val localLedgerRepository: LocalLedgerRepository = LocalLedgerRepository(
        store = localStore,
        baseCurrency = { tokenStore.localProfile()?.baseCurrency ?: tokenStore.baseCurrency() },
    )
    val localLedger: LedgerReader = localLedgerRepository

    private val localEntityWriter: LocalEntityWriter = LocalEntityWriter(localStore, syncGate)

    private val localAiHttp: HttpClient = HttpClient(OkHttp.create()) {
        expectSuccess = false
        install(ContentNegotiation) {
            json(
                Json {
                    ignoreUnknownKeys = true
                    explicitNulls = false
                    encodeDefaults = true
                },
            )
        }
        install(HttpTimeout) {
            connectTimeoutMillis = 15_000
            // Align with LocalAiClient.CHAT_TIMEOUT_MILLIS (120 s); the old 60 s
            // request timeout cut long chat completions off as false network errors.
            requestTimeoutMillis = 120_000
            socketTimeoutMillis = 120_000
        }
    }
    private val localAiKeys = EncryptedLocalAiKeyStore(appContext)
    private val localAi: LocalAiRepository = LocalAiRepository(
        store = localStore,
        keys = localAiKeys,
        http = localAiHttp,
        baseCurrency = { tokenStore.localProfile()?.baseCurrency ?: tokenStore.baseCurrency() },
    )
    val localFeatureApi: LocalFeatureApi = LocalFeatureApi(
        store = localStore,
        gate = syncGate,
        writer = localEntityWriter,
        moves = movesRepository,
        accountsRepository = accountsRepository,
        fxRatesRepository = fxRatesRepository,
        ledger = localLedgerRepository,
        ai = localAi,
        localProfiles = localProfiles,
        profiles = tokenStore,
        baseCurrency = { tokenStore.localProfile()?.baseCurrency ?: tokenStore.baseCurrency() },
        pdfRenderer = AndroidPdfPageRenderer(appContext),
    )

    val session: SessionRepository = SessionRepository(
        profiles = tokenStore,
        api = api,
        // Single user per device: a different sign-in must not see the previous
        // ledger, and unsent rows after an explicit sign-out are stale.
        onSessionEnded = {
            syncGate.run { localStore.clearAll() }
            syncScheduler.cancelAll()
        },
    )

    /** S10: the upload succeeded, so background sync starts with the new tokens. */
    val connectRepository: ConnectRepository = ConnectRepository(
        gateway = ApiConnectGateway(tokenStore, api),
        store = localStore,
        gate = syncGate,
        profiles = tokenStore,
        aiKeys = localAiKeys,
        onConnected = {
            session.onSignedIn()
            syncScheduler.onSignedIn()
        },
    )

    fun onSignedIn() {
        syncScheduler.onSignedIn()
    }
}

class FinApp : Application() {

    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        if (container.tokenStore.hasSession()) {
            container.syncScheduler.onAppStart()
        }
        // Public GitHub release feed: no session required.
        container.updateManager.checkOnStart()
    }
}
