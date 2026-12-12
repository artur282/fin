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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.artur282.fin.AppContainer
import com.artur282.fin.BuildConfig
import com.artur282.fin.data.SessionState
import com.artur282.fin.ui.accounts.AccountDetailScreen
import com.artur282.fin.ui.accounts.AccountDetailViewModel
import com.artur282.fin.ui.components.SenalBottomBar
import com.artur282.fin.ui.home.HomeScreen
import com.artur282.fin.ui.home.HomeViewModel
import com.artur282.fin.ui.login.LoginScreen
import com.artur282.fin.ui.login.LoginViewModel
import com.artur282.fin.ui.moves.MovesScreen
import com.artur282.fin.ui.moves.MovesViewModel
import com.artur282.fin.ui.moves.TransactionDetailScreen
import com.artur282.fin.ui.reports.ReportsScreen
import com.artur282.fin.ui.reports.ReportsViewModel
import com.artur282.fin.ui.settings.SettingsScreen
import com.artur282.fin.ui.sync.SyncStatusViewModel
import com.artur282.fin.ui.theme.Paper

@Composable
fun FinRoot(container: AppContainer) {
    val sessionState by container.session.state.collectAsStateWithLifecycle()
    when (val current = sessionState) {
        SessionState.SignedIn -> MainShell(container)
        is SessionState.SignedOut -> {
            val loginViewModel: LoginViewModel = viewModel(
                factory = LoginViewModel.factory(
                    api = container.api,
                    tokenStore = container.tokenStore,
                    session = container.session,
                    onSignedIn = container::onSignedIn,
                ),
            )
            LoginScreen(viewModel = loginViewModel, expired = current.expired)
        }
    }
}

@Composable
private fun MainShell(container: AppContainer) {
    var selectedTab by rememberSaveable { mutableStateOf(FinTab.HOME) }
    var detail by rememberSaveable(stateSaver = DetailTargetSaver) {
        mutableStateOf<DetailTarget?>(null)
    }
    val email = remember { container.tokenStore.email() }
    val baseUrl = remember { container.tokenStore.baseUrl() }
    val syncStatus: SyncStatusViewModel = viewModel(
        factory = SyncStatusViewModel.factory(container.localStore, container.syncEngine),
    )
    // Hoisted so the Moves list and the move detail share one instance, its
    // form/delete state and its notices.
    val movesViewModel: MovesViewModel = viewModel(
        factory = MovesViewModel.factory(
            repository = container.movesRepository,
            store = container.localStore,
        ),
    )

    BackHandler(enabled = detail != null) { detail = null }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = Paper,
        contentWindowInsets = WindowInsets.safeDrawing.only(
            WindowInsetsSides.Horizontal + WindowInsetsSides.Top,
        ),
        bottomBar = {
            if (detail == null) {
                SenalBottomBar(selected = selectedTab, onSelect = { selectedTab = it })
            }
        },
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            val target = detail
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
                        onBack = { detail = null },
                    )
                }

                is DetailTarget.Move -> TransactionDetailScreen(
                    viewModel = movesViewModel,
                    moveId = target.id,
                    onBack = { detail = null },
                )

                null -> when (selectedTab) {
                    FinTab.HOME -> {
                        val homeViewModel: HomeViewModel = viewModel(
                            factory = HomeViewModel.factory(container.api, container.session),
                        )
                        HomeScreen(
                            viewModel = homeViewModel,
                            onAccountClick = { detail = DetailTarget.Account(it) },
                        )
                    }

                    FinTab.MOVES -> MovesScreen(
                        viewModel = movesViewModel,
                        syncStatus = syncStatus,
                        onOpenMove = { detail = DetailTarget.Move(it) },
                    )

                    FinTab.REPORTS -> {
                        val reportsViewModel: ReportsViewModel = viewModel(
                            factory = ReportsViewModel.factory(container.api, container.session),
                        )
                        ReportsScreen(reportsViewModel)
                    }

                    FinTab.SETTINGS -> SettingsScreen(
                        email = email,
                        baseUrl = baseUrl,
                        versionName = BuildConfig.VERSION_NAME,
                        onSignOut = { container.session.signOut() },
                        syncStatus = syncStatus,
                    )
                }
            }
        }
    }
}
