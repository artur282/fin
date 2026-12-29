package com.artur282.fin.ui.features

import com.artur282.fin.data.api.ImportRowDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FeaturePolishTest {

    @Test
    fun importRowTitlePrefersCounterpartyThenDescriptionThenRowNumber() {
        val withCounterparty = ImportRowDto(rowIndex = 2, counterparty = "Cafe", description = "Card")
        assertEquals("Cafe", importPreviewRowSummary(withCounterparty, "EUR").title)

        val withDescription = ImportRowDto(rowIndex = 3, counterparty = " ", description = "Card payment")
        assertEquals("Card payment", importPreviewRowSummary(withDescription, "EUR").title)

        val bare = ImportRowDto(rowIndex = 4)
        assertEquals("Row 4", importPreviewRowSummary(bare, "EUR").title)
    }

    @Test
    fun importRowDetailJoinsDateAmountInFallbackCurrencyAndError() {
        val row = ImportRowDto(
            rowIndex = 5,
            date = "2026-12-01",
            amountMinor = -1250,
            currency = null,
            counterparty = "Cafe",
            error = "Invalid date",
        )
        val summary = importPreviewRowSummary(row, "EUR")
        assertEquals("2026-12-01 · -€12.50 · Invalid date", summary.detail)
        assertEquals(ImportPreviewRowStatus.Error, summary.status)
        assertEquals("Error", summary.statusLabel)
    }

    @Test
    fun importRowStatusPrefersErrorThenDuplicateThenOk() {
        val errorRow = ImportRowDto(rowIndex = 1, duplicate = true, error = "Bad row")
        assertEquals(ImportPreviewRowStatus.Error, importPreviewRowSummary(errorRow, "EUR").status)

        val duplicateRow = ImportRowDto(rowIndex = 2, duplicate = true)
        val duplicateSummary = importPreviewRowSummary(duplicateRow, "EUR")
        assertEquals(ImportPreviewRowStatus.Duplicate, duplicateSummary.status)
        assertEquals("Duplicate", duplicateSummary.statusLabel)

        val okRow = ImportRowDto(rowIndex = 6, date = "2026-12-02", amountMinor = 2500, currency = "USD")
        val okSummary = importPreviewRowSummary(okRow, "EUR")
        assertEquals(ImportPreviewRowStatus.Ok, okSummary.status)
        assertEquals("OK", okSummary.statusLabel)
        assertEquals("2026-12-02 · $25.00", okSummary.detail)
    }

    @Test
    fun importRowOmitsAmountWhenNoCurrencyIsAvailable() {
        val row = ImportRowDto(rowIndex = 7, date = "2026-12-03", amountMinor = 990)
        assertEquals("2026-12-03", importPreviewRowSummary(row, " ").detail)
    }

    @Test
    fun providerStatusAndTestResultLabels() {
        assertEquals("Enabled", providerStatusLabel(true))
        assertEquals("Disabled", providerStatusLabel(false))
        assertTrue(providerTestFailed("Failed · timeout"))
        assertFalse(providerTestFailed("OK · ping"))
    }

    @Test
    fun frameworkToggleLabelIncludesState() {
        assertEquals("Accounts: ON", frameworkToggleLabel("Accounts", true))
        assertEquals("FX conversion rate: OFF", frameworkToggleLabel("FX conversion rate", false))
    }

    @Test
    fun runwayMonthsFormatWithTwoDecimalsOrDefaultDash() {
        assertEquals("17.05", formatRunwayMonthsCovered(17.05))
        assertEquals("0.00", formatRunwayMonthsCovered(0.0))
        assertEquals("—", formatRunwayMonthsCovered(null))
    }
}
