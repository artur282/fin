package com.artur282.fin.data.local

import com.artur282.fin.data.api.ApiException
import com.artur282.fin.data.api.AuthResponseDto
import com.artur282.fin.data.api.BootstrapDto
import com.artur282.fin.data.api.ConflictDto
import com.artur282.fin.data.api.FinApiClient
import com.artur282.fin.data.auth.ProfileStore
import com.artur282.fin.data.auth.TokenSource
import com.artur282.fin.data.db.LocalStore
import com.artur282.fin.data.sync.SyncApi
import com.artur282.fin.data.sync.SyncEngine
import com.artur282.fin.data.sync.SyncGate
import com.artur282.fin.data.sync.SyncResult
import com.artur282.fin.data.sync.toDto
import kotlinx.coroutines.CancellationException
import java.time.Instant

/** What the connect flow needs from the server; a fake stands in for it in JVM tests. */
interface ConnectGateway {
    suspend fun login(baseUrl: String, email: String, password: String): AuthResponseDto
    suspend fun register(
        baseUrl: String,
        email: String,
        password: String,
        baseCurrency: String,
    ): AuthResponseDto

    /** A sync client bound to [auth] for the emptiness check, the push and the pull. */
    fun authorized(baseUrl: String, auth: AuthResponseDto): SyncApi
}

sealed interface ConnectOutcome {
    /** The tokens are stored, the local profile is gone and the data is on the server. */
    data object Connected : ConnectOutcome

    /** The account already has data: the user must choose Use server data or Cancel. */
    data object ServerHasData : ConnectOutcome

    /**
     * A push was rejected during the initial upload. The upload stops before
     * the mirror is marked complete, so nothing bootstrap-replaces the local
     * rows the server refused.
     */
    data class Conflicted(val conflicts: Int, val message: String) : ConnectOutcome

    /** Nothing was cleared; the local profile and its ledger are usable as before. */
    data class Failed(val message: String, val requestId: String? = null) : ConnectOutcome
}

/**
 * S10: turn a local profile into a server profile.
 *
 * Order matters: authenticate, verify the server account is empty, push the
 * whole outbox in bounded batches, mark the mirror complete, then run the
 * normal sync (which now only pulls). Tokens are written to the [ProfileStore]
 * last, so any failure leaves the local profile and its rows untouched.
 *
 * A push conflict aborts the run before the mirror is marked complete: a
 * bootstrap after a conflict would replace the local rows with the server
 * snapshot and drop the row the server just rejected.
 */
class ConnectRepository(
    private val gateway: ConnectGateway,
    private val store: LocalStore,
    private val gate: SyncGate,
    private val profiles: ProfileStore,
    private val onConnected: () -> Unit = {},
    private val now: () -> String = { Instant.now().toString() },
) {

    private class Pending(
        val baseUrl: String,
        val auth: AuthResponseDto,
    )

    /** Internal signal: a push in the initial upload was rejected. */
    private class UploadConflict(
        val conflicts: List<ConflictDto>,
    ) : Exception("The server rejected ${conflicts.size} local changes")

    private var pending: Pending? = null

    suspend fun connect(
        baseUrl: String,
        email: String,
        password: String,
    ): ConnectOutcome = try {
        val auth = authenticate(baseUrl, email, password)
        val client = gateway.authorized(baseUrl, auth)
        if (!client.bootstrap().isEmpty()) {
            pending = Pending(baseUrl, auth)
            ConnectOutcome.ServerHasData
        } else {
            upload(client)
            // The server now holds every local row: the next run pulls instead
            // of replacing the mirror with a bootstrap snapshot.
            gate.run { store.markBootstrapComplete(store.lastSeq()) }
            when (val result = SyncEngine(client, store, gate, now).sync()) {
                is SyncResult.Success -> {
                    persist(baseUrl, auth)
                    ConnectOutcome.Connected
                }
                // The upload already changed the server, but the tokens are
                // only stored on a complete run: the profile stays local.
                is SyncResult.Offline -> ConnectOutcome.Failed(
                    "The upload finished but the first sync could not reach the server: " +
                        "${result.message} Your local data is intact; connect again to finish.",
                )
                is SyncResult.Failed -> ConnectOutcome.Failed(
                    "The upload finished but the first sync failed: ${result.message} " +
                        "Your local data is intact; connect again to finish.",
                )
            }
        }
    } catch (e: UploadConflict) {
        // Before markBootstrapComplete and before any pull: the local profile
        // keeps its rows, and no bootstrap can replace the rejected ones.
        ConnectOutcome.Conflicted(
            conflicts = e.conflicts.size,
            message = conflictMessage(e.conflicts),
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiException) {
        ConnectOutcome.Failed(e.message, e.requestId)
    } catch (e: Exception) {
        ConnectOutcome.Failed(e.message ?: CONNECT_FAILED)
    }

    /** The explicit destructive path: replace the local ledger with the server's. */
    suspend fun useServerData(): ConnectOutcome {
        val current = pending ?: return ConnectOutcome.Failed(NOTHING_PENDING)
        return try {
            val client = gateway.authorized(current.baseUrl, current.auth)
            val snapshot = client.bootstrap()
            gate.run { store.replaceFromBootstrap(snapshot) }
            persist(current.baseUrl, current.auth)
            ConnectOutcome.Connected
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            ConnectOutcome.Failed(e.message, e.requestId)
        } catch (e: Exception) {
            ConnectOutcome.Failed(e.message ?: CONNECT_FAILED)
        }
    }

    /** "Cancel" on the server-has-data prompt. */
    fun cancel() {
        pending = null
    }

    private suspend fun authenticate(
        baseUrl: String,
        email: String,
        password: String,
    ): AuthResponseDto = try {
        gateway.login(baseUrl, email, password)
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiException) {
        // Only a rejected password can mean "no user yet"; an offline server
        // must never be asked to register.
        if (e.isUnauthorized) {
            gateway.register(baseUrl, email, password, localBaseCurrency())
        } else {
            throw e
        }
    }

    /**
     * Pushes every pending mutation in [SyncEngine.MAX_PUSH_BATCH] batches and
     * applies each result. A conflict aborts the upload *before* that batch is
     * applied, so the local outbox and rows stay exactly as they were; the
     * caller reports it and never reaches the bootstrap step.
     */
    private suspend fun upload(client: SyncApi): Unit = gate.run {
        while (true) {
            val batch = store.pendingMutations(SyncEngine.MAX_PUSH_BATCH)
            if (batch.isEmpty()) break
            val response = client.push(batch.map { it.toDto() })
            if (response.conflicts.isNotEmpty()) throw UploadConflict(response.conflicts)
            store.applyPushResult(response)
            // A server that answers with nothing must not loop forever.
            if (response.applied.isEmpty()) break
        }
    }

    private fun conflictMessage(conflicts: List<ConflictDto>): String {
        val count = conflicts.size
        val noun = if (count == 1) "change" else "changes"
        val reasons = conflicts.map { it.reason }.distinct().joinToString(", ")
        return "The server rejected $count local $noun: $reasons. " +
            "Nothing was replaced on this device."
    }

    private fun persist(baseUrl: String, auth: AuthResponseDto) {
        profiles.clearLocalProfile()
        profiles.saveLogin(
            baseUrl = baseUrl,
            email = auth.user.email,
            accessToken = auth.tokens.accessToken,
            refreshToken = auth.tokens.refreshToken,
            baseCurrency = auth.user.baseCurrency,
        )
        profiles.savePreferences(
            preferredLanguage = auth.user.preferredLanguage,
            onboardingCompleted = auth.user.onboardingCompleted,
        )
        pending = null
        onConnected()
    }

    private fun localBaseCurrency(): String =
        profiles.localProfile()?.baseCurrency ?: profiles.baseCurrency()

    private companion object {
        const val CONNECT_FAILED = "The connection failed"
        const val NOTHING_PENDING = "Start the connection again."

        fun BootstrapDto.isEmpty(): Boolean =
            accounts.isEmpty() &&
                categories.isEmpty() &&
                transactions.isEmpty() &&
                subscriptions.isEmpty() &&
                budgets.isEmpty() &&
                goals.isEmpty() &&
                fxRates.isEmpty()
    }
}

/** Production gateway: the app's [FinApiClient] behind an in-memory token source. */
class ApiConnectGateway(
    private val tokens: TokenSource,
    private val api: FinApiClient = FinApiClient(tokens),
) : ConnectGateway {

    override suspend fun login(baseUrl: String, email: String, password: String): AuthResponseDto =
        api.login(baseUrl, email, password)

    override suspend fun register(
        baseUrl: String,
        email: String,
        password: String,
        baseCurrency: String,
    ): AuthResponseDto = api.register(baseUrl, email, password, baseCurrency)

    override fun authorized(baseUrl: String, auth: AuthResponseDto): SyncApi =
        FinApiClient(ConnectedTokens(baseUrl, auth.tokens.accessToken, auth.tokens.refreshToken))
}

/** The tokens of the connection being attempted; never written to the real store here. */
private class ConnectedTokens(
    private val url: String,
    private var access: String,
    private var refresh: String,
) : TokenSource {
    override fun baseUrl(): String = url

    override fun accessToken(): String = access

    override fun refreshToken(): String = refresh

    override fun saveTokens(accessToken: String, refreshToken: String) {
        access = accessToken
        refresh = refreshToken
    }
}

