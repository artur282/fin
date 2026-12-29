package com.artur282.fin.ui.features

import com.artur282.fin.data.api.SubscriptionDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SubscriptionsPresentationTest {

    private fun subscription(
        id: String,
        merchant: String = id,
        status: String = "confirmed",
        nextRenewal: String = "2027-01-01",
    ) = SubscriptionDto(
        id = id,
        merchant = merchant,
        amountMinor = 1200,
        currency = "EUR",
        cadence = "monthly",
        nextRenewal = nextRenewal,
        status = status,
        confidence = 80,
        direction = "expense",
    )

    @Test
    fun emptyListStaysEmpty() {
        assertTrue(orderSubscriptions(emptyList()).isEmpty())
    }

    @Test
    fun ordersConfirmedByRenewalDateAndKeepsOtherStatusesStable() {
        val detected = subscription(
            id = "detected-1",
            merchant = "Detected",
            status = "detected",
            nextRenewal = "2026-01-01",
        )
        val late = subscription(id = "late", merchant = "Late", nextRenewal = "2027-03-01")
        val ignored = subscription(
            id = "ignored-1",
            merchant = "Ignored",
            status = "ignored",
            nextRenewal = "2026-01-01",
        )
        val early = subscription(id = "early", merchant = "Early", nextRenewal = "2026-12-15")
        val cancelled = subscription(
            id = "cancelled-1",
            merchant = "Cancelled",
            status = "cancelled",
            nextRenewal = "2026-01-01",
        )
        val middle = subscription(id = "middle", merchant = "Middle", nextRenewal = "2027-01-10")

        val ordered = orderSubscriptions(listOf(detected, late, ignored, early, cancelled, middle))

        assertEquals(
            listOf("early", "middle", "late", "detected-1", "ignored-1", "cancelled-1"),
            ordered.map { it.id },
        )
        assertEquals(6, ordered.size)
        assertEquals(
            listOf("detected-1", "ignored-1", "cancelled-1"),
            ordered.drop(3).map { it.id },
        )
    }

    @Test
    fun placesBlankOrInvalidDatesLastAmongConfirmed() {
        val january = subscription(id = "jan", merchant = "January", nextRenewal = "2027-01-01")
        val blank = subscription(id = "blank", merchant = "Zeta", nextRenewal = " ")
        val invalid = subscription(id = "invalid", merchant = "Beta", nextRenewal = "not-a-date")
        val february = subscription(id = "feb", merchant = "February", nextRenewal = "2027-02-01")

        val ordered = orderSubscriptions(listOf(blank, february, january, invalid))

        assertEquals(listOf("jan", "feb", "invalid", "blank"), ordered.map { it.id })
    }

    @Test
    fun breaksTiesByMerchantCaseInsensitivelyThenId() {
        val first = subscription(id = "id-1", merchant = "alpha", nextRenewal = "2027-01-01")
        val second = subscription(id = "id-2", merchant = "Alpha", nextRenewal = "2027-01-01")
        val other = subscription(id = "id-3", merchant = "beta", nextRenewal = "2027-01-01")

        val forward = orderSubscriptions(listOf(other, second, first))
        val reverse = orderSubscriptions(listOf(first, second, other))

        assertEquals(listOf("id-1", "id-2", "id-3"), forward.map { it.id })
        assertEquals(forward.map { it.id }, reverse.map { it.id })
    }

    @Test
    fun doesNotMutateInputList() {
        val late = subscription(id = "late", merchant = "Late", nextRenewal = "2027-03-01")
        val early = subscription(id = "early", merchant = "Early", nextRenewal = "2026-12-15")
        val input = mutableListOf(late, early)
        val snapshot = input.toList()

        val ordered = orderSubscriptions(input)

        assertEquals(snapshot, input)
        assertEquals(listOf("early", "late"), ordered.map { it.id })
        assertNotSame(input, ordered)
    }
}
