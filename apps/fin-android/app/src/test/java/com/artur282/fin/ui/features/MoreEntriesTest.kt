package com.artur282.fin.ui.features

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MoreEntriesTest {

    @Test
    fun exposesElevenDestinationsInThreeOrderedSections() {
        assertEquals(listOf("Planning", "AI", "Data"), moreSections.map { it.title })
        assertEquals(listOf(5, 3, 3), moreSections.map { it.entries.size })

        val entries = moreSections.flatMap { it.entries }
        assertEquals(11, entries.size)
        assertEquals(
            listOf(
                FeatureIds.BUDGETS,
                FeatureIds.GOALS,
                FeatureIds.SUBSCRIPTIONS,
                FeatureIds.FORECAST,
                FeatureIds.PLAN,
                FeatureIds.ASK,
                FeatureIds.AI_PROVIDERS,
                FeatureIds.RECEIPTS,
                FeatureIds.IMPORTS,
                FeatureIds.FRAMEWORK,
                FeatureIds.CATEGORIES,
            ),
            entries.map { it.id },
        )
        assertEquals(
            listOf("BU", "GO", "SU", "FO", "PL", "AI", "PR", "RE", "IM", "FW", "CA"),
            entries.map { it.monogram },
        )
        assertTrue(entries.all { it.title.isNotBlank() && it.detail.isNotBlank() })
        assertTrue(entries.all { it.monogram.length in 2..3 && it.monogram == it.monogram.uppercase() })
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
        assertEquals(listOf("AI", "Data"), ledger.map { it.title })
        assertEquals(listOf(FeatureIds.ASK), ledger[0].entries.map { it.id })
        assertEquals(listOf(FeatureIds.FRAMEWORK), ledger[1].entries.map { it.id })

        val plan = filterMoreSections("plan")
        assertEquals(listOf("Planning"), plan.map { it.title })
        assertEquals(
            listOf(FeatureIds.GOALS, FeatureIds.PLAN),
            plan.single().entries.map { it.id },
        )
    }
}
