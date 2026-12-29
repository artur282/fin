package com.artur282.fin.ui.navigation

import com.artur282.fin.ui.FinTab
import com.artur282.fin.ui.accounts.AccountListFilter
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppRoutesTest {

    private inline fun <reified T> roundTrip(value: T): T =
        Json.decodeFromString<T>(Json.encodeToString(value))

    @Test
    fun parameterizedRoutesSurviveSerializationRoundTrip() {
        assertEquals(AccountDetailRoute("acc-1"), roundTrip(AccountDetailRoute("acc-1")))
        assertEquals(MoveDetailRoute("move-1"), roundTrip(MoveDetailRoute("move-1")))
        assertEquals(FeatureDetailRoute("budgets"), roundTrip(FeatureDetailRoute("budgets")))

        val defaultFilter = roundTrip(AccountListRoute())
        assertEquals(AccountListFilter.ALL, defaultFilter.filter)

        val archived = roundTrip(AccountListRoute(AccountListFilter.ARCHIVED))
        assertEquals(AccountListRoute(AccountListFilter.ARCHIVED), archived)
    }

    @Test
    fun topLevelRoutesSurviveSerializationRoundTrip() {
        assertEquals(AskRoute, roundTrip(AskRoute))
        assertEquals(HomeRoute, roundTrip(HomeRoute))
        assertEquals(MovesRoute, roundTrip(MovesRoute))
        assertEquals(ReportsRoute, roundTrip(ReportsRoute))
        assertEquals(MoreRoute, roundTrip(MoreRoute))
        assertEquals(SettingsRoute, roundTrip(SettingsRoute))
        assertEquals(ConnectRoute, roundTrip(ConnectRoute))
    }

    @Test
    fun tabRouteMappingCoversAllFiveTabs() {
        val expected = mapOf(
            FinTab.AI to AskRoute,
            FinTab.HOME to HomeRoute,
            FinTab.MOVES to MovesRoute,
            FinTab.REPORTS to ReportsRoute,
            FinTab.MORE to MoreRoute,
        )
        assertEquals(FinTab.entries.toSet(), expected.keys)
        expected.forEach { (tab, route) ->
            assertEquals(route, routeForTab(tab))
            assertEquals(tab, topLevelTabForRoute(route))
            assertTrue(isTopLevelRoute(route))
        }
    }

    @Test
    fun aiChatIsTheFirstAndDefaultTab() {
        assertEquals(FinTab.AI, FinTab.entries.first())
        assertEquals(AskRoute, routeForTab(FinTab.entries.first()))
        assertEquals(
            listOf(FinTab.AI, FinTab.HOME, FinTab.MOVES, FinTab.REPORTS, FinTab.MORE),
            FinTab.entries,
        )
    }

    @Test
    fun detailRoutesAreNotTopLevel() {
        val details = listOf(
            SettingsRoute,
            AccountListRoute(),
            AccountListRoute(AccountListFilter.ACTIVE),
            AccountListRoute(AccountListFilter.ARCHIVED),
            AccountDetailRoute("acc-1"),
            MoveDetailRoute("move-1"),
            FeatureDetailRoute("budgets"),
            ConnectRoute,
        )
        details.forEach { route ->
            assertFalse(isTopLevelRoute(route))
            assertNull(topLevelTabForRoute(route))
        }
    }

    @Test
    fun navigationRailBreakpointIsSixHundredDp() {
        assertFalse(shouldUseNavigationRail(0))
        assertFalse(shouldUseNavigationRail(360))
        assertFalse(shouldUseNavigationRail(599))
        assertTrue(shouldUseNavigationRail(600))
        assertTrue(shouldUseNavigationRail(840))
        assertTrue(shouldUseNavigationRail(1280))
    }
}
