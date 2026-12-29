package com.artur282.fin.ui.navigation

import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import com.artur282.fin.ui.FinTab
import com.artur282.fin.ui.accounts.AccountListFilter
import kotlinx.serialization.Serializable

// Type-safe destinations for Navigation Compose 2.10.1. The five top-level
// routes map to the shell tabs and keep the shell chrome; everything else
// (including Settings, reached from More) is pushed as a detail destination.

@Serializable
data object AskRoute

@Serializable
data object HomeRoute

@Serializable
data object MovesRoute

@Serializable
data object ReportsRoute

@Serializable
data object MoreRoute

@Serializable
data object SettingsRoute

@Serializable
data class AccountListRoute(val filter: String = AccountListFilter.ALL)

@Serializable
data class AccountDetailRoute(val id: String)

@Serializable
data class MoveDetailRoute(val id: String)

@Serializable
data class FeatureDetailRoute(val id: String)

@Serializable
data object ConnectRoute

/** Maps a shell tab to its top-level navigation route. */
fun routeForTab(tab: FinTab): Any = when (tab) {
    FinTab.AI -> AskRoute
    FinTab.HOME -> HomeRoute
    FinTab.MOVES -> MovesRoute
    FinTab.REPORTS -> ReportsRoute
    FinTab.MORE -> MoreRoute
}

/** Returns the shell tab for a route, or null when it is a detail destination. */
fun topLevelTabForRoute(route: Any): FinTab? = when (route) {
    AskRoute -> FinTab.AI
    HomeRoute -> FinTab.HOME
    MovesRoute -> FinTab.MOVES
    ReportsRoute -> FinTab.REPORTS
    MoreRoute -> FinTab.MORE
    else -> null
}

/** True when the route is one of the five shell tabs. */
fun isTopLevelRoute(route: Any): Boolean = topLevelTabForRoute(route) != null

/** Returns the shell tab for the current navigation destination, if any. */
fun NavDestination.topLevelTab(): FinTab? = when {
    hasRoute<AskRoute>() -> FinTab.AI
    hasRoute<HomeRoute>() -> FinTab.HOME
    hasRoute<MovesRoute>() -> FinTab.MOVES
    hasRoute<ReportsRoute>() -> FinTab.REPORTS
    hasRoute<MoreRoute>() -> FinTab.MORE
    else -> null
}

/** True when the current navigation destination is one of the five shell tabs. */
fun NavDestination.isTopLevelDestination(): Boolean = topLevelTab() != null

/** Width at which the shell swaps the bottom bar for a left navigation rail. */
const val NAVIGATION_RAIL_MIN_WIDTH_DP = 600

/** Adaptive shell breakpoint: wide layouts show the left rail from 600 dp up. */
fun shouldUseNavigationRail(widthDp: Int): Boolean = widthDp >= NAVIGATION_RAIL_MIN_WIDTH_DP
