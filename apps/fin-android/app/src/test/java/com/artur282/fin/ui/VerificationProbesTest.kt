package com.artur282.fin.ui

import com.artur282.fin.data.api.*
import com.artur282.fin.data.update.UpdatePhase
import com.artur282.fin.ui.components.*
import com.artur282.fin.ui.features.*
import com.artur282.fin.ui.home.*
import com.artur282.fin.ui.i18n.translateUiText
import com.artur282.fin.ui.moves.*
import com.artur282.fin.ui.navigation.*
import com.artur282.fin.ui.onboarding.*
import com.artur282.fin.ui.reports.*
import com.artur282.fin.ui.settings.*
import com.artur282.fin.ui.theme.*
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/** Spec-derived regression probes for the Android UI roadmap (S1-S11). */
class VerificationProbesTest {

    // S11: new roadmap copy and dynamic patterns have Spanish translations.
    @Test
    fun newRoadmapCopyTranslatesToSpanish() {
        assertEquals("Buscar herramientas", translateUiText("Search tools", "es"))
        assertEquals("No hay herramientas que coincidan", translateUiText("No matching tools", "es"))
        assertEquals("Probá preguntar", translateUiText("Try asking", "es"))
        assertEquals(
            "Preguntá sobre tus gastos, presupuestos o próximos vencimientos.",
            translateUiText("Ask about your spending, budgets or upcoming bills.", "es"),
        )
        assertEquals("¿Cuánto gasté este mes?", translateUiText("How much did I spend this month?", "es"))
        assertEquals("Mostrá mis categorías con más gasto", translateUiText("Show my top spending categories", "es"))
        assertEquals(
            "¿Qué suscripciones se renuevan el mes que viene?",
            translateUiText("What subscriptions renew next month?", "es"),
        )
        assertEquals("Flujo de caja mensual", translateUiText("Monthly cashflow", "es"))
        assertEquals("Neto proyectado", translateUiText("Projected net", "es"))
        assertEquals("Todavía no hay un framework analizado", translateUiText("No parsed framework yet", "es"))
        assertEquals("Duplicado", translateUiText("Duplicate", "es"))
        assertEquals("Habilitado", translateUiText("Enabled", "es"))
        assertEquals("Deshabilitado", translateUiText("Disabled", "es"))
        assertEquals("Mostrando 8 de 24 filas", translateUiText("Showing first 8 of 24 rows", "es"))
        assertEquals("Showing first 8 of 24 rows", translateUiText("Showing first 8 of 24 rows", "en"))
        assertEquals("ene", translateUiText("Jan", "es"))
        assertEquals("abr", translateUiText("Apr", "es"))
        assertEquals("ago", translateUiText("Aug", "es"))
        assertEquals("dic", translateUiText("Dec", "es"))
        assertEquals("Jan", translateUiText("Jan", "en"))
        assertEquals(Paper, androidx.compose.ui.graphics.Color(0xFFFFFFFF))
        assertEquals(Ink, androidx.compose.ui.graphics.Color(0xFF111111))
        assertEquals(Signal, androidx.compose.ui.graphics.Color(0xFFE23B2E))
        assertEquals(SignalOnDark, androidx.compose.ui.graphics.Color(0xFFFF8A7A))
        assertEquals(WarningInk, androidx.compose.ui.graphics.Color(0xFF7A4A00))
    }

    // S2: routes, top-level detection and adaptive breakpoint.
    @Test
    fun routesAndBreakpointBoundaries() {
        listOf(AskRoute, HomeRoute, MovesRoute, ReportsRoute, MoreRoute).forEach {
            assertTrue(isTopLevelRoute(it))
        }
        val details = listOf(
            SettingsRoute, AccountListRoute("all"), AccountListRoute("archived"),
            AccountDetailRoute("acc-1"), MoveDetailRoute("move-1"),
            FeatureDetailRoute("budgets"), ConnectRoute,
        )
        details.forEach { assertFalse(isTopLevelRoute(it)); assertNull(topLevelTabForRoute(it)) }
        assertFalse(shouldUseNavigationRail(-1))
        assertTrue(shouldUseNavigationRail(600))
        val route = AccountListRoute("  weird/filter value  ")
        assertEquals(route, Json.decodeFromString<AccountListRoute>(Json.encodeToString(route)))
        assertEquals("  weird/filter value  ", route.filter)
    }

    // S3: More filter edge cases and complete 11-id catalogue.
    @Test
    fun moreFilterEdges() {
        assertEquals(
            setOf(
                FeatureIds.BUDGETS, FeatureIds.GOALS, FeatureIds.SUBSCRIPTIONS,
                FeatureIds.FORECAST, FeatureIds.PLAN,
                FeatureIds.AI_PROVIDERS, FeatureIds.RECEIPTS, FeatureIds.IMPORTS,
                FeatureIds.FRAMEWORK, FeatureIds.CATEGORIES, MORE_SETTINGS_ID,
            ),
            moreSections.flatMap { it.entries }.map { it.id }.toSet(),
        )
        assertEquals(moreSections, filterMoreSections("   \t "))
        assertEquals(
            listOf(FeatureIds.CATEGORIES),
            filterMoreSections("  CATEGORIES  ").flatMap { it.entries }.map { it.id },
        )
        assertEquals(
            listOf(FeatureIds.GOALS, FeatureIds.RECEIPTS),
            filterMoreSections("·").flatMap { it.entries }.map { it.id },
        )
        assertEquals(listOf("Planning", "AI"), filterMoreSections("·").map { it.title })
        assertTrue(filterMoreSections("zzzz-no-match").isEmpty())
    }

    // S5: Home presentation helpers at boundaries.
    @Test
    fun homeBalanceTotalsAndMonthStatsBoundaries() {
        assertEquals(emptyMap<String, Long>(), balanceTotals(emptyList()))
        val totals = balanceTotals(
            listOf(
                AccountBalanceDto(accountId = "a", name = "A", currency = "eur", balanceMinor = 1),
                AccountBalanceDto(accountId = "b", name = "B", currency = "EUR", balanceMinor = 2),
                AccountBalanceDto(accountId = "c", name = "C", currency = "eur", balanceMinor = -3),
            ),
        )
        assertEquals(mapOf("EUR" to 0L), totals)
        assertEquals(listOf("EUR"), totals.keys.toList())

        val zero = monthStats(
            MonthlyReportDto(month = "2026-01", currency = "EUR", incomeMinor = 0, expensesMinor = 0, netMinor = 0),
        )
        assertEquals(listOf("Income", "Expenses", "Net"), zero.map { it.label })
        assertEquals(listOf("+€0.00", "-€0.00", "+€0.00"), zero.map { it.value })
        assertEquals(
            listOf(MonthStatTone.Positive, MonthStatTone.Signal, MonthStatTone.Positive),
            zero.map { it.tone },
        )
        val negativeNet = monthStats(
            MonthlyReportDto(month = "2026-01", currency = "USD", incomeMinor = 1, expensesMinor = 2, netMinor = -1),
        )
        assertEquals("-$0.01", negativeNet.last().value)
        assertEquals(MonthStatTone.Signal, negativeNet.last().tone)
    }

    // S6: day grouping and amount tone boundary cases.
    @Test
    fun movesGroupingAndToneBoundaries() {
        assertTrue(groupMovesByDate(emptyList()).isEmpty())
        val items = listOf(
            move("a", "2026-01-02"),
            move("b", ""),
            move("c", "2026-01-02"),
            move("d", "2026-01-01"),
        )
        val groups = groupMovesByDate(items)
        assertEquals(listOf("2026-01-02", "", "2026-01-01"), groups.map { it.date })
        assertEquals(listOf("a", "c"), groups[0].items.map { it.id })
        assertEquals(listOf("b"), groups[1].items.map { it.id })
        assertEquals(MoveAmountTone.Expense, moveAmountTone(Long.MIN_VALUE))
        assertEquals(MoveAmountTone.Expense, moveAmountTone(-1))
        assertEquals(MoveAmountTone.Income, moveAmountTone(0))
        assertEquals(MoveAmountTone.Income, moveAmountTone(Long.MAX_VALUE))
    }

    // S7: chart geometry and report/forecast helpers at awkward inputs.
    @Test
    fun chartGeometryNonFiniteAndOverwideGapsStayInBounds() {
        val nanWidth = senalSignedBarGeometry(listOf(SenalBarSpec("A", 10)), Float.NaN, 100f)
        assertTrue(nanWidth.bars.isEmpty())
        assertEquals(0f, nanWidth.width)

        val infiniteHeight = senalSignedBarGeometry(listOf(SenalBarSpec("A", 10)), 100f, Float.POSITIVE_INFINITY)
        assertTrue(infiniteHeight.bars.isEmpty())

        val hugeGap = senalSignedBarGeometry(
            listOf(SenalBarSpec("A", 100), SenalBarSpec("B", -50)),
            300f,
            120f,
            gap = 10_000f,
        )
        assertEquals(2, hugeGap.bars.size)
        hugeGap.bars.forEach { bar ->
            assertTrue(bar.left >= 0f && bar.top >= 0f)
            assertTrue(bar.left + bar.width <= 300.001f)
            assertTrue(bar.top + bar.height <= 120.001f)
            assertTrue(bar.height.isFinite() && bar.width.isFinite())
        }
        assertTrue(hugeGap.bars[0].width > 0f)

        val nanGap = senalSignedBarGeometry(listOf(SenalBarSpec("A", 1)), 100f, 50f, gap = Float.NaN)
        assertEquals(100f, nanGap.bars.single().width)
        assertEquals(0f, nanGap.bars.single().left)
    }

    @Test
    fun meterFractionAndReportChartsHandleEmptyAndZero() {
        assertTrue(abs(senalMeterFraction(0, 0)) < 0.0001f)
        assertTrue(abs(senalMeterFraction(-50, 100) - 0.5f) < 0.0001f)
        assertTrue(abs(senalMeterFraction(100, 100) - 1f) < 0.0001f)
        assertTrue(abs(senalMeterFraction(Long.MIN_VALUE, Long.MAX_VALUE) - 1f) < 0.0001f)

        assertTrue(categoryShareFractions(emptyList()).isEmpty())
        val zeroReport = MonthlyReportDto("2026-01", "EUR", 0, 0, 0)
        assertEquals(listOf(0L, 0L, 0L), monthlyCashflowBars(zeroReport).map { it.value })
        assertTrue(forecastNetBars(emptyList()).isEmpty())
        assertEquals("Jan", compactMonthLabel("2026-01"))
        assertEquals("Dec", compactMonthLabel(" 2026-12 "))
        assertEquals("2026-0", compactMonthLabel("2026-0"))
        assertEquals("2026-00", compactMonthLabel("2026-00"))
        assertEquals("2026-13", compactMonthLabel("2026-13"))
        assertEquals("2026-12-01", compactMonthLabel("2026-12-01"))
        assertEquals("", compactMonthLabel(""))
        assertEquals("2026", compactMonthLabel("2026"))
    }

    // S9: Ask send guards.
    @Test
    fun askSendGuardsHandleWhitespaceAndAttachments() {
        assertFalse(canSend("", false))
        assertFalse(canSend(" \n\t ", false))
        assertTrue(canSend("hi", false))
        assertFalse(canSend("hi", true))
        assertTrue(canSubmit("", false, hasAttachments = true))
        assertFalse(canSubmit(" ", true, hasAttachments = true))
        assertFalse(canSubmit(" ", false, hasAttachments = false))
        assertEquals(3, askSuggestions.size)
    }

    // S10: deterministic subscription order and feature formatting helpers.
    @Test
    fun subscriptionOrderingBoundaries() {
        assertTrue(orderSubscriptions(emptyList()).isEmpty())
        val nonConfirmed = listOf(
            sub("b", "Beta", "ignored", "2025-01-01"),
            sub("a", "Alpha", "detected", "2024-01-01"),
        )
        assertEquals(listOf("b", "a"), orderSubscriptions(nonConfirmed).map { it.id })

        val confirmed = listOf(
            sub("late", "Late", next = "2027-05-01"),
            sub("blank", "Blank", next = "   "),
            sub("early", "Early", next = "2026-01-01"),
            sub("tie-b", "beta", next = "2026-06-01"),
            sub("tie-a", "Alpha", next = "2026-06-01"),
        )
        assertEquals(
            listOf("early", "tie-a", "tie-b", "late", "blank"),
            orderSubscriptions(confirmed).map { it.id },
        )
        assertEquals(listOf("late", "blank", "early", "tie-b", "tie-a"), confirmed.map { it.id })

        assertEquals("Row 7", importPreviewRowSummary(ImportRowDto(rowIndex = 7), "EUR").title)
        assertEquals("", importPreviewRowSummary(ImportRowDto(rowIndex = 8), "   ").detail)
        assertEquals("Accounts: ON", frameworkToggleLabel("Accounts", true))
        assertEquals("Enabled", providerStatusLabel(true))
        assertTrue(providerTestFailed("Failed"))
        assertTrue(providerTestFailed("Failed later"))
        assertEquals("—", formatRunwayMonthsCovered(null))
        assertEquals("12.35", formatRunwayMonthsCovered(12.346))
    }

    // S11: settings formatting boundaries.
    @Test
    fun settingsFormattingBoundaries() {
        assertEquals("1023 B", formatBytes(1023))
        assertEquals("1 KB", formatBytes(1024))
        assertEquals("1024 KB", formatBytes(1024L * 1024L - 1))
        assertEquals("1.0 MB", formatBytes(1024L * 1024L))
        UpdatePhase.entries.forEach { phase -> assertTrue(updatePhaseLabel(phase).isNotBlank()) }
    }

    // S10/S11: onboarding accessibility helpers at boundaries.
    @Test
    fun onboardingProgressAndChoiceDescriptions() {
        assertEquals(0.2f, onboardingProgress(OnboardingStep.WELCOME).fraction, 0.0001f)
        assertEquals(1f, onboardingProgress(OnboardingStep.DONE).fraction, 0.0001f)
        assertEquals("Step 3 of 5 · Personal ledger", onboardingProgress(OnboardingStep.AI).label)
        assertEquals("Language: English", choiceFieldDescription("Language", "English"))
        assertEquals("Account type: ", choiceFieldDescription("Account type", ""))
    }

    private fun move(id: String, date: String) = MoveItem(
        id = id, date = date, amountMinor = -1000, currency = "EUR",
        accountId = "account-1", accountName = "Cash",
        categoryId = null, categoryName = null, counterparty = null,
        description = null, notes = null,
        pending = false, conflict = false, unsyncedCreate = false,
    )

    private fun sub(
        id: String,
        merchant: String,
        status: String = "confirmed",
        next: String = "2027-01-01",
    ) = SubscriptionDto(
        id = id, merchant = merchant, amountMinor = 1200, currency = "EUR",
        cadence = "monthly", nextRenewal = next, status = status,
        confidence = 80, direction = "expense",
    )
}
