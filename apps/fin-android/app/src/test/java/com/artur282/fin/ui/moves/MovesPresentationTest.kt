package com.artur282.fin.ui.moves

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MovesPresentationTest {

    @Test
    fun groupMovesByDateReturnsEmptyForEmptyInput() {
        assertTrue(groupMovesByDate(emptyList()).isEmpty())
    }

    @Test
    fun groupMovesByDateKeepsSingleDayOrder() {
        val items = listOf(
            move("a", "2026-12-21"),
            move("b", "2026-12-21"),
            move("c", "2026-12-21"),
        )

        val groups = groupMovesByDate(items)

        assertEquals(listOf("2026-12-21"), groups.map { it.date })
        assertEquals(listOf("a", "b", "c"), groups.single().items.map { it.id })
    }

    @Test
    fun groupMovesByDatePreservesFirstSeenSectionOrder() {
        val items = listOf(
            move("a", "2026-12-20"),
            move("b", "2026-12-18"),
            move("c", "2026-12-19"),
            move("d", "2026-12-20"),
        )

        val groups = groupMovesByDate(items)

        assertEquals(listOf("2026-12-20", "2026-12-18", "2026-12-19"), groups.map { it.date })
        assertEquals(listOf("a", "d"), groups[0].items.map { it.id })
        assertEquals(listOf("b"), groups[1].items.map { it.id })
        assertEquals(listOf("c"), groups[2].items.map { it.id })
    }

    @Test
    fun groupMovesByDateGroupsNonAdjacentSameDayItems() {
        val items = listOf(
            move("a", "2026-12-21"),
            move("b", "2026-12-20"),
            move("c", "2026-12-21"),
            move("d", "2026-12-20"),
            move("e", "2026-12-21"),
        )

        val groups = groupMovesByDate(items)

        assertEquals(listOf("2026-12-21", "2026-12-20"), groups.map { it.date })
        assertEquals(listOf("a", "c", "e"), groups[0].items.map { it.id })
        assertEquals(listOf("b", "d"), groups[1].items.map { it.id })
    }

    @Test
    fun moveAmountToneClassifiesExpenseAndIncome() {
        assertEquals(MoveAmountTone.Expense, moveAmountTone(-1))
        assertEquals(MoveAmountTone.Expense, moveAmountTone(-1250))
        assertEquals(MoveAmountTone.Income, moveAmountTone(0))
        assertEquals(MoveAmountTone.Income, moveAmountTone(1250))
    }

    @Test
    fun dayNetMinorSumsEveryMoveInTheDay() {
        val items = listOf(
            move("a", "2026-12-29").copy(amountMinor = 150000),
            move("b", "2026-12-29").copy(amountMinor = -2450),
        )

        assertEquals(147550L, dayNetMinor(items))
        assertEquals(0L, dayNetMinor(emptyList()))
    }

    @Test
    fun moveBadgeTextPrefersTransferThenCategoryThenCounterparty() {
        assertEquals("TR", moveBadgeText("Food", "Shop", transfer = true, amountMinor = -100))
        assertEquals("F", moveBadgeText("food", "Shop", transfer = false, amountMinor = -100))
        assertEquals("S", moveBadgeText(null, "shop", transfer = false, amountMinor = -100))
        assertEquals("S", moveBadgeText("   ", "shop", transfer = false, amountMinor = -100))
        assertEquals("+", moveBadgeText(null, null, transfer = false, amountMinor = 1500))
        assertEquals("-", moveBadgeText("", "  ", transfer = false, amountMinor = -2450))
    }

    private fun move(id: String, date: String) = MoveItem(
        id = id,
        date = date,
        amountMinor = -1000,
        currency = "EUR",
        accountId = "account-1",
        accountName = "Cash",
        categoryId = null,
        categoryName = null,
        counterparty = null,
        description = null,
        notes = null,
        pending = false,
        conflict = false,
        unsyncedCreate = false,
    )
}
