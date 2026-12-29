package com.artur282.fin.ui.moves

/** Moves sharing one date, in the order the ViewModel provided them. */
data class MoveDayGroup(
    val date: String,
    val items: List<MoveItem>,
)

/**
 * Groups [items] by day keeping first-seen group order and item order within
 * each group, so the screen never re-sorts dates unexpectedly.
 */
fun groupMovesByDate(items: List<MoveItem>): List<MoveDayGroup> {
    val grouped = LinkedHashMap<String, MutableList<MoveItem>>()
    items.forEach { item ->
        grouped.getOrPut(item.date) { mutableListOf() }.add(item)
    }
    return grouped.map { (date, groupItems) -> MoveDayGroup(date, groupItems) }
}

/** Sign treatment used to color amounts in the list. */
enum class MoveAmountTone { Income, Expense }

fun moveAmountTone(amountMinor: Long): MoveAmountTone =
    if (amountMinor < 0) MoveAmountTone.Expense else MoveAmountTone.Income

/** Sum of every move amount in one day group, in minor units. */
internal fun dayNetMinor(items: List<MoveItem>): Long = items.sumOf { it.amountMinor }

/**
 * Monogram plate text for a move row: "TR" for transfers, otherwise the first
 * letter of the category (falling back to the counterparty), or the amount
 * sign ("+" income, "-" expense) when neither is present.
 */
internal fun moveBadgeText(
    categoryName: String?,
    counterparty: String?,
    transfer: Boolean,
    amountMinor: Long,
): String {
    if (transfer) return "TR"
    val source = categoryName?.trim()?.takeIf { it.isNotEmpty() }
        ?: counterparty?.trim()?.takeIf { it.isNotEmpty() }
    return source?.firstOrNull()?.uppercaseChar()?.toString()
        ?: if (amountMinor < 0) "-" else "+"
}
