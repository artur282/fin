package com.artur282.fin.ui.features

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MoreEntriesTest {

    @Test
    fun exposesElevenDestinationsInFourOrderedSections() {
        assertEquals(listOf("Planning", "AI", "Data", "App"), moreSections.map { it.title })
        assertEquals(listOf(5, 2, 3, 1), moreSections.map { it.entries.size })

        val entries = moreSections.flatMap { it.entries }
        assertEquals(11, entries.size)
        assertEquals(
            listOf(
                FeatureIds.BUDGETS,
                FeatureIds.GOALS,
                FeatureIds.SUBSCRIPTIONS,
                FeatureIds.FORECAST,
                FeatureIds.PLAN,
                FeatureIds.AI_PROVIDERS,
                FeatureIds.RECEIPTS,
                FeatureIds.IMPORTS,
                FeatureIds.FRAMEWORK,
                FeatureIds.CATEGORIES,
                MORE_SETTINGS_ID,
            ),
            entries.map { it.id },
        )
        assertEquals(
            listOf("BU", "GO", "SU", "FO", "PL", "PR", "RE", "IM", "FW", "CA", "SE"),
            entries.map { it.monogram },
        )
        assertTrue(entries.none { it.id == FeatureIds.ASK })
        assertTrue(entries.all { it.title.isNotBlank() && it.detail.isNotBlank() })
        assertTrue(entries.all { it.monogram.length in 2..3 && it.monogram == it.monogram.uppercase() })
    }

    @Test
    fun settingsEntryIsReachableAndSearchable() {
        val settings = filterMoreSections("  bAcKuP  ").single()
        assertEquals("App", settings.title)
        assertEquals(listOf(MORE_SETTINGS_ID), settings.entries.map { it.id })
        assertEquals("Settings", settings.entries.single().title)
    }

    @Test
    fun blankQueryReturnsAllEntriesInTheirOriginalOrder() {
        assertEquals(moreSections, filterMoreSections(""))
        assertEquals(moreSections, filterMoreSections("   "))
        assertEquals(moreSections, filterMoreSections("\n\t "))
        assertEquals(11, filterMoreSections("").sumOf { it.entries.size })
    }

    @Test
    fun matchesTitleCaseInsensitively() {
        val result = filterMoreSections("  sUbScRiPtIoNs ")
        assertEquals(listOf("Planning"), result.map { it.title })
        assertEquals(listOf(FeatureIds.SUBSCRIPTIONS), result.single().entries.map { it.id })
    }

    @Test
    fun matchesDetailCaseInsensitively() {
        val result = filterMoreSections("PHOTO")
        assertEquals(listOf("AI"), result.map { it.title })
        assertEquals(listOf(FeatureIds.RECEIPTS), result.single().entries.map { it.id })
    }

    @Test
    fun noMatchReturnsEmptyList() {
        assertTrue(filterMoreSections("no-such-tool").isEmpty())
    }

    @Test
    fun omitsSectionsWithoutMatches() {
        val result = filterMoreSections("budget")
        assertEquals(listOf("Planning"), result.map { it.title })
        assertEquals(listOf(FeatureIds.BUDGETS), result.single().entries.map { it.id })
        assertEquals(
            listOf(moreSections.first().copy(entries = moreSections.first().entries.take(1))),
            result,
        )
    }

    @Test
    fun keepsSectionAndEntryOrderAcrossMatches() {
        val ledger = filterMoreSections("LEDGER")
        assertEquals(listOf("Data"), ledger.map { it.title })
        assertEquals(listOf(FeatureIds.FRAMEWORK), ledger.single().entries.map { it.id })

        val plan = filterMoreSections("plan")
        assertEquals(listOf("Planning"), plan.map { it.title })
        assertEquals(
            listOf(FeatureIds.GOALS, FeatureIds.PLAN),
            plan.single().entries.map { it.id },
        )
    }
}
