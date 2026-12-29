package com.artur282.fin.ui

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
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
import androidx.compose.ui.platform.LocalDensity
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.artur282.fin.AppContainer
import com.artur282.fin.data.LedgerReader
import com.artur282.fin.data.SessionState
import com.artur282.fin.data.api.TransferCreateRequest
import com.artur282.fin.data.api.TransferDto
import com.artur282.fin.data.auth.LocalProfile
import com.artur282.fin.data.local.LocalBackupRepository
import com.artur282.fin.ui.accounts.AccountDetailScreen
import com.artur282.fin.ui.accounts.AccountDetailViewModel
import com.artur282.fin.ui.accounts.AccountFormDialog
import com.artur282.fin.ui.accounts.AccountsScreen
import com.artur282.fin.ui.accounts.AccountsViewModel
import com.artur282.fin.ui.accounts.normalizeFilter
import com.artur282.fin.ui.components.SenalBottomBar
import com.artur282.fin.ui.components.SenalNavigationRail
import com.artur282.fin.ui.connect.ConnectScreen
import com.artur282.fin.ui.connect.ConnectViewModel
import com.artur282.fin.ui.features.AiProvidersScreen
import com.artur282.fin.ui.features.AiProvidersViewModel
import com.artur282.fin.ui.features.AskScreen
import com.artur282.fin.ui.features.AskViewModel
import com.artur282.fin.ui.features.BudgetsScreen
import com.artur282.fin.ui.features.BudgetsViewModel
import com.artur282.fin.ui.features.CategoriesScreen
import com.artur282.fin.ui.features.CategoriesViewModel
import com.artur282.fin.ui.features.FeatureIds
import com.artur282.fin.ui.features.ForecastScreen
import com.artur282.fin.ui.features.ForecastViewModel
import com.artur282.fin.ui.features.FrameworkScreen
import com.artur282.fin.ui.features.FrameworkViewModel
import com.artur282.fin.ui.features.GoalsScreen
import com.artur282.fin.ui.features.GoalsViewModel
import com.artur282.fin.ui.features.ImportsScreen
import com.artur282.fin.ui.features.ImportsViewModel
import com.artur282.fin.ui.features.MORE_SETTINGS_ID
import com.artur282.fin.ui.features.MoreScreen
import com.artur282.fin.ui.features.PlanScreen
import com.artur282.fin.ui.features.PlanViewModel
import com.artur282.fin.ui.features.ReceiptsScreen
import com.artur282.fin.ui.features.ReceiptsViewModel
import com.artur282.fin.ui.features.SubscriptionsScreen
import com.artur282.fin.ui.features.SubscriptionsViewModel
import com.artur282.fin.ui.home.HomeScreen
import com.artur282.fin.ui.home.HomeViewModel
import com.artur282.fin.ui.i18n.UiLanguage
import com.artur282.fin.ui.login.LoginScreen
import com.artur282.fin.ui.login.LoginViewModel
import com.artur282.fin.ui.moves.MovesScreen
import com.artur282.fin.ui.moves.MovesViewModel
import com.artur282.fin.ui.moves.TransactionDetailScreen
import com.artur282.fin.ui.moves.TransferActions
import com.artur282.fin.ui.navigation.AccountDetailRoute
import com.artur282.fin.ui.navigation.AccountListRoute
import com.artur282.fin.ui.navigation.AskRoute
import com.artur282.fin.ui.navigation.ConnectRoute
import com.artur282.fin.ui.navigation.FeatureDetailRoute
import com.artur282.fin.ui.navigation.HomeRoute
import com.artur282.fin.ui.navigation.MoreRoute
import com.artur282.fin.ui.navigation.MoveDetailRoute
import com.artur282.fin.ui.navigation.MovesRoute
import com.artur282.fin.ui.navigation.ReportsRoute
import com.artur282.fin.ui.navigation.SettingsRoute
import com.artur282.fin.ui.navigation.isTopLevelDestination
import com.artur282.fin.ui.navigation.routeForTab
import com.artur282.fin.ui.navigation.shouldUseNavigationRail
import com.artur282.fin.ui.navigation.topLevelTab
import com.artur282.fin.ui.onboarding.OnboardingScreen
import com.artur282.fin.ui.onboarding.OnboardingViewModel
import com.artur282.fin.ui.reports.ReportsScreen
import com.artur282.fin.ui.reports.ReportsViewModel
import com.artur282.fin.ui.settings.BackupViewModel
import com.artur282.fin.ui.settings.DevicesViewModel
import com.artur282.fin.ui.settings.FxRatesViewModel
import com.artur282.fin.ui.settings.PreferencesViewModel
import com.artur282.fin.ui.settings.ServerExportViewModel
import com.artur282.fin.ui.settings.ServerToolsSection
import com.artur282.fin.ui.settings.SettingsScreen
import com.artur282.fin.ui.settings.currentDeviceIdFromAccessToken
import com.artur282.fin.ui.sync.SyncStatusViewModel
import com.artur282.fin.ui.theme.Paper
import com.artur282.fin.ui.welcome.WelcomeScreen
import com.artur282.fin.ui.welcome.WelcomeViewModel
import kotlin.math.roundToInt

@Composable
fun FinRoot(container: AppContainer) {
    when (val current = container.session.state.collectAsStateWithLifecycle().value) {
        SessionState.SignedIn -> SessionViewModels {
            var onboardingDone by remember {
                mutableStateOf(container.tokenStore.onboardingCompleted())
            }
            var onboardingRun by remember { mutableStateOf(0) }
            if (!onboardingDone) {
                val onboardingViewModel: OnboardingViewModel = viewModel(
                    key = "onboarding-server-$onboardingRun",
                    factory = OnboardingViewModel.factory(
                        api = container.api,
                        profiles = container.tokenStore,
                        localProfiles = null,
                        local = false,
                        onComplete = { onboardingDone = true },
                    ),
                )
                OnboardingScreen(onboardingViewModel)
            } else {
                key(MODE_SERVER) {
                    MainShell(
                        container,
                        local = false,
                        onReplayOnboarding = {
                            onboardingRun += 1
                            onboardingDone = false
                        },
                    )
                }
            }
        }
        SessionState.Local -> SessionViewModels {
            // Repairs a first run that was killed between the profile and the seed.
            LaunchedEffect(Unit) { runCatching { container.localProfiles.ensureSeeded() } }
            var onboardingDone by remember {
                mutableStateOf(container.tokenStore.localProfile()?.onboardingCompleted != false)
            }
            var onboardingRun by remember { mutableStateOf(0) }
            if (!onboardingDone) {
                val onboardingViewModel: OnboardingViewModel = viewModel(
                    key = "onboarding-local-$onboardingRun",
                    factory = OnboardingViewModel.factory(
                        api = container.localFeatureApi,
                        profiles = container.tokenStore,
                        localProfiles = container.localProfiles,
                        local = true,
                        onComplete = { onboardingDone = true },
                    ),
                )
                OnboardingScreen(onboardingViewModel)
            } else {
                key(MODE_LOCAL) {
                    MainShell(
                        container,
                        local = true,
                        onReplayOnboarding = {
                            onboardingRun += 1
                            onboardingDone = false
                        },
                    )
                }
            }
        }
        is SessionState.SignedOut -> SessionViewModels {
            LaunchedEffect(Unit) { UiLanguage.set(container.tokenStore.preferredLanguage()) }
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
private fun MainShell(
    container: AppContainer,
    local: Boolean,
    onReplayOnboarding: () -> Unit = {},
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination
    val selectedTab = currentDestination?.topLevelTab() ?: FinTab.AI
    val isTopLevel = currentDestination?.isTopLevelDestination() ?: true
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
    val transferActions = object : TransferActions {
        override suspend fun create(request: TransferCreateRequest): TransferDto =
            if (local) container.localFeatureApi.createTransfer(request)
            else container.api.createTransfer(request)

        override suspend fun delete(transferId: String) {
            if (local) container.localFeatureApi.deleteTransfer(transferId)
            else container.api.deleteTransfer(transferId)
        }
    }
    val movesViewModel: MovesViewModel = viewModel(
        factory = MovesViewModel.factory(
            repository = container.movesRepository,
            store = container.localStore,
            onWritten = { syncStatus?.syncNow() },
            transfers = transferActions,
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
    // Hoisted so the AI chat stays alive while switching tabs; New chat resets it.
    val featureApi = if (local) container.localFeatureApi else container.api
    val askViewModel: AskViewModel = viewModel(
        key = if (local) "ask-local" else "ask-server",
        factory = AskViewModel.factory(featureApi, { container.session.onExpired() }),
    )
    val preferencesViewModel: PreferencesViewModel? = if (local) {
        null
    } else {
        viewModel(
            key = "preferences-server",
            factory = PreferencesViewModel.factory(container.api, container.tokenStore),
        )
    }
    val preferencesState = preferencesViewModel?.state?.collectAsStateWithLifecycle()?.value
    LaunchedEffect(
        local,
        localProfile?.preferredLanguage,
        preferencesState?.language,
        preferencesState?.saving,
    ) {
        val language = when {
            local -> localProfile?.preferredLanguage ?: container.tokenStore.localProfile()?.preferredLanguage
            preferencesState != null -> preferencesState.language
            else -> container.tokenStore.preferredLanguage()
        }
        if (!language.isNullOrBlank()) {
            UiLanguage.set(language)
        }
    }

    val onSelectTab: (FinTab) -> Unit = { tab ->
        if (tab != selectedTab) {
            navController.navigate(routeForTab(tab)) {
                popUpTo(navController.graph.findStartDestination().id) {
                    saveState = true
                }
                launchSingleTop = true
                restoreState = true
            }
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = shouldUseNavigationRail(maxWidth.value.roundToInt())
        val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
        val showBottomBar = !useRail && isTopLevel && !imeVisible

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = Paper,
            contentWindowInsets = WindowInsets.safeDrawing.only(
                WindowInsetsSides.Horizontal + WindowInsetsSides.Top,
            ),
            bottomBar = {
                if (showBottomBar) {
                    SenalBottomBar(selected = selectedTab, onSelect = onSelectTab)
                }
            },
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                if (useRail && isTopLevel) {
                    SenalNavigationRail(selected = selectedTab, onSelect = onSelectTab)
                }
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .then(
                            if (showBottomBar) {
                                Modifier
                            } else {
                                Modifier.windowInsetsPadding(
                                    WindowInsets.navigationBars.only(WindowInsetsSides.Bottom),
                                )
                            },
                        ),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    NavHost(
                        navController = navController,
                        startDestination = AskRoute,
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.TopCenter,
                        enterTransition = navFadeEnter,
                        exitTransition = navFadeExit,
                        popEnterTransition = navFadeEnter,
                        popExitTransition = navFadeExit,
                    ) {
                        composable<AskRoute> {
                            AskScreen(
                                viewModel = askViewModel,
                                onBack = null,
                                onOpenProviders = {
                                    navController.navigate(FeatureDetailRoute(FeatureIds.AI_PROVIDERS))
                                },
                            )
                        }

                        composable<HomeRoute> {
                            val homeViewModel: HomeViewModel = viewModel(
                                key = if (local) "home-local" else "home-server",
                                factory = HomeViewModel.factory(ledger, container.session),
                            )
                            HomeScreen(
                                viewModel = homeViewModel,
                                accountsViewModel = accountsViewModel,
                                onAccountClick = { accountId ->
                                    accountsViewModel.clearNotice()
                                    navController.navigate(AccountDetailRoute(accountId))
                                },
                                onOpenAccounts = { filter ->
                                    navController.navigate(AccountListRoute(filter))
                                },
                            )
                        }

                        composable<MovesRoute> {
                            MovesScreen(
                                viewModel = movesViewModel,
                                syncStatus = syncStatus,
                                onOpenMove = { moveId ->
                                    movesViewModel.clearNotice()
                                    navController.navigate(MoveDetailRoute(moveId))
                                },
                            )
                        }

                        composable<ReportsRoute> {
                            val reportsViewModel: ReportsViewModel = viewModel(
                                key = if (local) "reports-local" else "reports-server",
                                factory = ReportsViewModel.factory(
                                    ledger = ledger,
                                    session = container.session,
                                    features = if (local) container.localFeatureApi else container.api,
                                ),
                            )
                            ReportsScreen(reportsViewModel, showAi = true)
                        }

                        composable<MoreRoute> {
                            MoreScreen(
                                onOpenFeature = { feature ->
                                    if (feature == MORE_SETTINGS_ID) {
                                        navController.navigate(SettingsRoute)
                                    } else {
                                        navController.navigate(FeatureDetailRoute(feature))
                                    }
                                },
                            )
                        }

                        composable<SettingsRoute>(
                            enterTransition = detailSlideEnter,
                            exitTransition = detailFadeExit,
                            popEnterTransition = detailPopEnter,
                            popExitTransition = detailSlideExit,
                        ) {
                            val serverToolsContent: (@Composable () -> Unit)? = if (!local) {
                                val exportViewModel: ServerExportViewModel = viewModel(
                                    key = "server-export",
                                    factory = ServerExportViewModel.factory(
                                        exportData = { container.api.exportData() },
                                    ),
                                )
                                val devicesViewModel: DevicesViewModel = viewModel(
                                    key = "server-devices",
                                    factory = DevicesViewModel.factory(
                                        devices = { container.api.devices() },
                                        revoke = { container.api.revokeDevice(it) },
                                        currentDeviceId = {
                                            currentDeviceIdFromAccessToken(
                                                container.tokenStore.accessToken(),
                                            )
                                        },
                                        onCurrentDeviceRevoked = { container.session.onExpired() },
                                    ),
                                )
                                val content: @Composable () -> Unit = {
                                    ServerToolsSection(exportViewModel, devicesViewModel)
                                }
                                content
                            } else {
                                null
                            }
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
                                onChangeLanguage = { raw ->
                                    val result = runCatching {
                                        container.localProfiles.changeLanguage(raw)
                                    }
                                    result.onSuccess { localProfile = it }
                                    result.exceptionOrNull()?.message
                                },
                                onReplayOnboarding = onReplayOnboarding,
                                preferences = preferencesViewModel,
                                onConnectServer = { navController.navigate(ConnectRoute) },
                                serverToolsContent = serverToolsContent,
                                onBack = { navController.popBackStack() },
                            )
                        }

                        composable<ConnectRoute>(
                            enterTransition = detailSlideEnter,
                            exitTransition = detailFadeExit,
                            popEnterTransition = detailPopEnter,
                            popExitTransition = detailSlideExit,
                        ) {
                            val connectViewModel: ConnectViewModel = viewModel(
                                factory = ConnectViewModel.factory(
                                    repository = container.connectRepository,
                                    defaultBaseUrl = baseUrl,
                                ),
                            )
                            ConnectScreen(
                                viewModel = connectViewModel,
                                onBack = { navController.popBackStack() },
                                backup = backup,
                            )
                        }

                        composable<AccountListRoute>(
                            enterTransition = detailSlideEnter,
                            exitTransition = detailFadeExit,
                            popEnterTransition = detailPopEnter,
                            popExitTransition = detailSlideExit,
                        ) { entry ->
                            val route = entry.toRoute<AccountListRoute>()
                            AccountsScreen(
                                viewModel = accountsViewModel,
                                filter = route.filter,
                                onFilterChange = { filter ->
                                    val normalized = normalizeFilter(filter)
                                    if (normalized != route.filter) {
                                        navController.navigate(AccountListRoute(normalized)) {
                                            popUpTo<AccountListRoute> { inclusive = true }
                                        }
                                    }
                                },
                                onOpenAccount = { accountId ->
                                    accountsViewModel.clearNotice()
                                    navController.navigate(AccountDetailRoute(accountId))
                                },
                                onBack = { navController.popBackStack() },
                                showSyncState = !local,
                            )
                        }

                        composable<AccountDetailRoute>(
                            enterTransition = detailSlideEnter,
                            exitTransition = detailFadeExit,
                            popEnterTransition = detailPopEnter,
                            popExitTransition = detailSlideExit,
                        ) { entry ->
                            val route = entry.toRoute<AccountDetailRoute>()
                            val accountViewModel: AccountDetailViewModel = viewModel(
                                key = "account-${route.id}",
                                factory = AccountDetailViewModel.factory(
                                    container.localStore,
                                    route.id,
                                ),
                            )
                            AccountDetailScreen(
                                viewModel = accountViewModel,
                                accountsViewModel = accountsViewModel,
                                onBack = { navController.popBackStack() },
                                showSyncState = !local,
                            )
                        }

                        composable<MoveDetailRoute>(
                            enterTransition = detailSlideEnter,
                            exitTransition = detailFadeExit,
                            popEnterTransition = detailPopEnter,
                            popExitTransition = detailSlideExit,
                        ) { entry ->
                            val route = entry.toRoute<MoveDetailRoute>()
                            TransactionDetailScreen(
                                viewModel = movesViewModel,
                                moveId = route.id,
                                onBack = { navController.popBackStack() },
                                showSyncState = !local,
                            )
                        }

                        composable<FeatureDetailRoute>(
                            enterTransition = detailSlideEnter,
                            exitTransition = detailFadeExit,
                            popEnterTransition = detailPopEnter,
                            popExitTransition = detailSlideExit,
                        ) { entry ->
                            val route = entry.toRoute<FeatureDetailRoute>()
                            FeatureDetail(
                                container = container,
                                feature = route.id,
                                local = local,
                                onBack = { navController.popBackStack() },
                            )
                        }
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


@Composable
private fun FeatureDetail(
    container: AppContainer,
    feature: String,
    local: Boolean,
    onBack: () -> Unit,
) {
    val api = if (local) container.localFeatureApi else container.api
    val onExpired = { container.session.onExpired() }
    val baseCurrency = {
        if (local) {
            container.tokenStore.localProfile()?.baseCurrency
                ?: com.artur282.fin.data.auth.LocalProfile.DEFAULT_BASE_CURRENCY
        } else {
            container.tokenStore.baseCurrency()
        }
    }
    when (feature) {
        FeatureIds.BUDGETS -> {
            val vm: BudgetsViewModel = viewModel(
                factory = BudgetsViewModel.factory(api, baseCurrency, onExpired),
            )
            BudgetsScreen(vm, onBack)
        }
        FeatureIds.GOALS -> {
            val vm: GoalsViewModel = viewModel(
                factory = GoalsViewModel.factory(api, baseCurrency, onExpired),
            )
            GoalsScreen(vm, onBack)
        }
        FeatureIds.SUBSCRIPTIONS -> {
            val vm: SubscriptionsViewModel = viewModel(
                factory = SubscriptionsViewModel.factory(api, baseCurrency, onExpired),
            )
            SubscriptionsScreen(vm, onBack)
        }
        FeatureIds.FORECAST -> {
            val vm: ForecastViewModel = viewModel(
                factory = ForecastViewModel.factory(api, onExpired),
            )
            ForecastScreen(vm, onBack)
        }
        FeatureIds.ASK -> {
            val vm: AskViewModel = viewModel(
                factory = AskViewModel.factory(api, onExpired),
            )
            AskScreen(viewModel = vm, onBack = onBack)
        }
        FeatureIds.AI_PROVIDERS -> {
            val vm: AiProvidersViewModel = viewModel(
                factory = AiProvidersViewModel.factory(api, onExpired),
            )
            AiProvidersScreen(vm, onBack)
        }
        FeatureIds.RECEIPTS -> {
            val vm: ReceiptsViewModel = viewModel(
                factory = ReceiptsViewModel.factory(api, onExpired),
            )
            ReceiptsScreen(vm, onBack)
        }
        FeatureIds.IMPORTS -> {
            val vm: ImportsViewModel = viewModel(
                factory = ImportsViewModel.factory(api, onExpired),
            )
            ImportsScreen(vm, onBack)
        }
        FeatureIds.PLAN -> {
            val vm: PlanViewModel = viewModel(
                factory = PlanViewModel.factory(api, baseCurrency, onExpired),
            )
            PlanScreen(vm, onBack)
        }
        FeatureIds.FRAMEWORK -> {
            val vm: FrameworkViewModel = viewModel(
                factory = FrameworkViewModel.factory(api, onExpired),
            )
            FrameworkScreen(vm, onBack)
        }
        FeatureIds.CATEGORIES -> {
            val vm: CategoriesViewModel = viewModel(
                factory = CategoriesViewModel.factory(api, onExpired),
            )
            CategoriesScreen(vm, onBack)
        }
    }
}

private const val MODE_LOCAL = "local"
private const val MODE_SERVER = "server"

// Navigation motion: tabs cross-fade quickly; detail destinations slide in
// from the end and slide back out on pop. Flat Señal surfaces, no scale.
private val navFadeEnter: AnimatedContentTransitionScope<NavBackStackEntry>.() -> EnterTransition = {
    fadeIn(animationSpec = tween(180))
}
private val navFadeExit: AnimatedContentTransitionScope<NavBackStackEntry>.() -> ExitTransition = {
    fadeOut(animationSpec = tween(140))
}
private val detailSlideEnter: AnimatedContentTransitionScope<NavBackStackEntry>.() -> EnterTransition = {
    slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Start, tween(220)) +
        fadeIn(animationSpec = tween(220))
}
private val detailFadeExit: AnimatedContentTransitionScope<NavBackStackEntry>.() -> ExitTransition = {
    fadeOut(animationSpec = tween(120))
}
private val detailPopEnter: AnimatedContentTransitionScope<NavBackStackEntry>.() -> EnterTransition = {
    fadeIn(animationSpec = tween(180))
}
private val detailSlideExit: AnimatedContentTransitionScope<NavBackStackEntry>.() -> ExitTransition = {
    slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.End, tween(200)) +
        fadeOut(animationSpec = tween(200))
}
