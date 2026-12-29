package com.artur282.fin.ui.features

import com.artur282.fin.data.api.SubscriptionDto
import java.time.LocalDate
import java.util.Locale

internal const val SUBSCRIPTION_STATUS_CONFIRMED = "confirmed"

private fun renewalDateOrNull(item: SubscriptionDto): LocalDate? =
    runCatching { LocalDate.parse(item.nextRenewal.trim()) }.getOrNull()

/**
 * Deterministic display order for subscriptions:
 * - Confirmed items come first, sorted by next renewal date ascending; blank or
 *   invalid dates are treated as missing and placed last.
 * - Ties are broken by merchant (case-insensitive) and then id.
 * - Every other status keeps its incoming relative order after the confirmed
 *   group, so no items are dropped or reordered arbitrarily.
 * The input list is never mutated.
 */
internal fun orderSubscriptions(items: List<SubscriptionDto>): List<SubscriptionDto> {
    val (confirmed, others) = items.partition { it.status == SUBSCRIPTION_STATUS_CONFIRMED }
    val orderedConfirmed = confirmed.sortedWith(
        compareBy<SubscriptionDto> { renewalDateOrNull(it) == null }
            .thenBy { renewalDateOrNull(it) }
            .thenBy { it.merchant.lowercase(Locale.ROOT) }
            .thenBy { it.id },
    )
    return orderedConfirmed + others
}
