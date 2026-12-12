package com.artur282.fin.ui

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
import com.artur282.fin.ui.components.SenalBottomBar
import com.artur282.fin.ui.home.HomeScreen
import com.artur282.fin.ui.home.HomeViewModel
import com.artur282.fin.ui.login.LoginScreen
import com.artur282.fin.ui.login.LoginViewModel
import com.artur282.fin.ui.moves.MovesScreen
import com.artur282.fin.ui.moves.MovesViewModel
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
    val email = remember { container.tokenStore.email() }
    val baseUrl = remember { container.tokenStore.baseUrl() }
    val syncStatus: SyncStatusViewModel = viewModel(
        factory = SyncStatusViewModel.factory(container.localStore, container.syncEngine),
    )

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = Paper,
        contentWindowInsets = WindowInsets.safeDrawing.only(
            WindowInsetsSides.Horizontal + WindowInsetsSides.Top,
        ),
        bottomBar = {
            SenalBottomBar(selected = selectedTab, onSelect = { selectedTab = it })
        },
    ) { innerPadding ->
        Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
            when (selectedTab) {
                FinTab.HOME -> {
                    val homeViewModel: HomeViewModel = viewModel(
                        factory = HomeViewModel.factory(container.api, container.session),
                    )
                    HomeScreen(homeViewModel)
                }

                FinTab.MOVES -> {
                    val movesViewModel: MovesViewModel = viewModel(
                        factory = MovesViewModel.factory(
                            repository = container.movesRepository,
                            store = container.localStore,
                        ),
                    )
                    MovesScreen(viewModel = movesViewModel, syncStatus = syncStatus)
                }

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
