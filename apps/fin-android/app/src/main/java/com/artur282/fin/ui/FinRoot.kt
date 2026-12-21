package com.artur282.fin.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.artur282.fin.AppContainer
import com.artur282.fin.data.LedgerReader
import com.artur282.fin.data.SessionState
import com.artur282.fin.data.auth.LocalProfile
import com.artur282.fin.data.local.LocalBackupRepository
import com.artur282.fin.ui.accounts.AccountDetailScreen
import com.artur282.fin.ui.accounts.AccountDetailViewModel
import com.artur282.fin.ui.accounts.AccountFormDialog
import com.artur282.fin.ui.accounts.AccountsScreen
import com.artur282.fin.ui.accounts.AccountsViewModel
import com.artur282.fin.ui.accounts.normalizeFilter
import com.artur282.fin.ui.components.SenalBottomBar
import com.artur282.fin.ui.connect.ConnectScreen
import com.artur282.fin.ui.connect.ConnectViewModel
import com.artur282.fin.ui.home.HomeScreen
import com.artur282.fin.ui.home.HomeViewModel
import com.artur282.fin.ui.login.LoginScreen
import com.artur282.fin.ui.login.LoginViewModel
import com.artur282.fin.ui.moves.MovesScreen
import com.artur282.fin.ui.moves.MovesViewModel
import com.artur282.fin.ui.moves.TransactionDetailScreen
import com.artur282.fin.ui.reports.ReportsScreen
import com.artur282.fin.ui.reports.ReportsViewModel
import com.artur282.fin.ui.settings.BackupViewModel
import com.artur282.fin.ui.settings.FxRatesViewModel
import com.artur282.fin.ui.settings.SettingsScreen
import com.artur282.fin.ui.sync.SyncStatusViewModel
import com.artur282.fin.ui.theme.Paper
import com.artur282.fin.ui.welcome.WelcomeScreen
import com.artur282.fin.ui.welcome.WelcomeViewModel

@Composable
fun FinRoot(container: AppContainer) {
    when (val current = container.session.state.collectAsStateWithLifecycle().value) {
        SessionState.SignedIn -> SessionViewModels {
            key(MODE_SERVER) { MainShell(container, local = false) }
        }
        SessionState.Local -> SessionViewModels {
            // Repairs a first run that was killed between the profile and the seed.
            LaunchedEffect(Unit) { runCatching { container.localProfiles.ensureSeeded() } }
            key(MODE_LOCAL) { MainShell(container, local = true) }
        }
        is SessionState.SignedOut -> SessionViewModels {
            var showLogin by rememberSaveable { mutableStateOf(false) }
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                if (showLogin) {
                    val loginViewModel: LoginViewModel = viewModel(
                        factory = LoginViewModel.factory(
                            api = container.api,
                            tokenStore = container.tokenStore,
                            session = container.session,
                            onSignedIn = container::onSignedIn,
                        ),
                    )
                    LoginScreen(
                        viewModel = loginViewModel,
                        expired = current.expired,
                        onBack = { showLogin = false },
                    )
                } else {
                    val welcomeViewModel: WelcomeViewModel = viewModel(
                        factory = WelcomeViewModel.factory(
                            profiles = container.localProfiles,
                            session = container.session,
                        ),
                    )
                    WelcomeScreen(
                        viewModel = welcomeViewModel,
                        onConnectServer = { showLogin = true },
                    )
                }
            }
        }
    }
}

/**
 * Gives every session branch its own [ViewModelStore]. Switching between
 * local, server and signed-out sessions disposes the previous store, so
 * ViewModels never carry callbacks, notices or form state across sessions.
 */
@Composable
private fun SessionViewModels(content: @Composable () -> Unit) {
    val owner = remember { SessionViewModelOwner() }
    DisposableEffect(owner) {
        onDispose { owner.viewModelStore.clear() }
    }
    CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
        content()
    }
}

private class SessionViewModelOwner : ViewModelStoreOwner {
    override val viewModelStore: ViewModelStore = ViewModelStore()
}

@Composable
private fun MainShell(container: AppContainer, local: Boolean) {
    var selectedTab by rememberSaveable { mutableStateOf(FinTab.HOME) }
    var details by rememberSaveable(stateSaver = DetailTargetStackSaver) {
        mutableStateOf(emptyList<DetailTarget>())
    }
    var showConnect by rememberSaveable { mutableStateOf(false) }
    val email = remember { container.tokenStore.email() }
    val baseUrl = remember { container.tokenStore.baseUrl() }
    var localProfile by remember(local) {
        mutableStateOf(if (local) container.tokenStore.localProfile() else null)
    }
    // Local mode has nothing to sync and must never call the API.
    val syncStatus: SyncStatusViewModel? = if (local) {
        null
    } else {
        viewModel(factory = SyncStatusViewModel.factory(container.localStore, container.syncEngine))
    }
    val fxRatesViewModel: FxRatesViewModel = viewModel(
        key = if (local) "fx-local" else "fx-server",
        factory = FxRatesViewModel.factory(
            repository = container.fxRatesRepository,
            store = container.localStore,
            baseCurrency = {
                if (local) {
                    container.tokenStore.localProfile()?.baseCurrency
                        ?: LocalProfile.DEFAULT_BASE_CURRENCY
                } else {
                    container.tokenStore.baseCurrency()
                }
            },
            onWritten = { syncStatus?.syncNow() },
        ),
    )
    // S6: the Backup card exists only for a local profile.
    val backup: BackupViewModel? = if (local) {
        viewModel(
            key = "backup-local",
            factory = BackupViewModel.factory(
                LocalBackupRepository(
                    store = container.localStore,
                    profiles = container.tokenStore,
                ),
            ),
        )
    } else {
        null
    }
    // Hoisted so the Moves list and the move detail share one instance, its
    // form/delete state and its notices.
    val movesViewModel: MovesViewModel = viewModel(
        factory = MovesViewModel.factory(
            repository = container.movesRepository,
            store = container.localStore,
            onWritten = { syncStatus?.syncNow() },
        ),
    )
    // Hoisted so Home, the accounts list and the account detail share one form
    // and notice state; server mode triggers a sync after each queued write.
    val accountsViewModel: AccountsViewModel = viewModel(
        factory = AccountsViewModel.factory(
            repository = container.accountsRepository,
            store = container.localStore,
            defaultCurrency = { container.tokenStore.baseCurrency() },
            onWritten = { syncStatus?.syncNow() },
        ),
    )
    val accountsState by accountsViewModel.state.collectAsStateWithLifecycle()
    val ledger: LedgerReader = if (local) container.localLedger else container.api

    val popDetail = { details = details.dropLast(1) }
    BackHandler(enabled = details.isNotEmpty()) { popDetail() }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = Paper,
        contentWindowInsets = WindowInsets.safeDrawing.only(
            WindowInsetsSides.Horizontal + WindowInsetsSides.Top,
        ),
        bottomBar = {
            if (details.isEmpty()) {
                SenalBottomBar(selected = selectedTab, onSelect = { selectedTab = it })
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier.fillMaxSize().padding(innerPadding),
            contentAlignment = Alignment.TopCenter,
        ) {
            val target = details.lastOrNull()
            when (target) {
                is DetailTarget.Account -> {
                    val accountViewModel: AccountDetailViewModel = viewModel(
                        key = "account-${target.id}",
                        factory = AccountDetailViewModel.factory(
                            container.localStore,
                            target.id,
                        ),
                    )
                    AccountDetailScreen(
                        viewModel = accountViewModel,
                        accountsViewModel = accountsViewModel,
                        onBack = popDetail,
                        showSyncState = !local,
                    )
                }

                is DetailTarget.AccountList -> AccountsScreen(
                    viewModel = accountsViewModel,
                    filter = target.filter,
                    onFilterChange = { filter ->
                        details = details.dropLast(1) +
                            DetailTarget.AccountList(normalizeFilter(filter))
                    },
                    onOpenAccount = {
                        accountsViewModel.clearNotice()
                        details = details + DetailTarget.Account(it)
                    },
                    onBack = popDetail,
                    showSyncState = !local,
                )

                is DetailTarget.Move -> TransactionDetailScreen(
                    viewModel = movesViewModel,
                    moveId = target.id,
                    onBack = popDetail,
                    showSyncState = !local,
                )

                null -> when (selectedTab) {
                    FinTab.HOME -> {
                        val homeViewModel: HomeViewModel = viewModel(
                            key = if (local) "home-local" else "home-server",
                            factory = HomeViewModel.factory(ledger, container.session),
                        )
                        HomeScreen(
                            viewModel = homeViewModel,
                            accountsViewModel = accountsViewModel,
                            onAccountClick = {
                                accountsViewModel.clearNotice()
                                details = details + DetailTarget.Account(it)
                            },
                            onOpenAccounts = { filter ->
                                details = details + DetailTarget.AccountList(filter)
                            },
                        )
                    }

                    FinTab.MOVES -> MovesScreen(
                        viewModel = movesViewModel,
                        syncStatus = syncStatus,
                        onOpenMove = {
                            movesViewModel.clearNotice()
                            details = details + DetailTarget.Move(it)
                        },
                    )

                    FinTab.REPORTS -> {
                        val reportsViewModel: ReportsViewModel = viewModel(
                            key = if (local) "reports-local" else "reports-server",
                            factory = ReportsViewModel.factory(ledger, container.session),
                        )
                        ReportsScreen(reportsViewModel)
                    }

                    FinTab.SETTINGS -> if (showConnect) {
                        val connectViewModel: ConnectViewModel = viewModel(
                            factory = ConnectViewModel.factory(
                                repository = container.connectRepository,
                                defaultBaseUrl = baseUrl,
                            ),
                        )
                        ConnectScreen(
                            viewModel = connectViewModel,
                            onBack = { showConnect = false },
                            backup = backup,
                        )
                    } else {
                        SettingsScreen(
                            email = email,
                            baseUrl = baseUrl,
                            onSignOut = {
                                if (local) {
                                    container.session.signOutLocal()
                                } else {
                                    container.session.signOut()
                                }
                            },
                            syncStatus = syncStatus,
                            updates = container.updateManager,
                            backup = backup,
                            fxRates = fxRatesViewModel,
                            localProfile = localProfile,
                            onChangeBaseCurrency = { raw ->
                                val result = runCatching {
                                    container.localProfiles.changeBaseCurrency(raw)
                                }
                                result.onSuccess { localProfile = it }
                                result.exceptionOrNull()?.message
                            },
                            onConnectServer = { showConnect = true },
                        )
                    }
                }
            }
        }
    }

    accountsState.form?.let { form ->
        AccountFormDialog(
            form = form,
            onNameChange = accountsViewModel::onNameChange,
            onTypeChange = accountsViewModel::onTypeChange,
            onCurrencyChange = accountsViewModel::onCurrencyChange,
            onInstitutionChange = accountsViewModel::onInstitutionChange,
            onOpeningBalanceChange = accountsViewModel::onOpeningBalanceChange,
            onSave = accountsViewModel::save,
            onDismiss = accountsViewModel::dismissForm,
        )
    }
}

private const val MODE_LOCAL = "local"
private const val MODE_SERVER = "server"
