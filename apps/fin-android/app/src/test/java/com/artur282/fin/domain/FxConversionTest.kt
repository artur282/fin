package com.artur282.fin.domain

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S2/S4 parity: the same integer conversion rules as
 * apps/fin-api/src/fin_api/services/fx.py. Pure JVM, no Android.
 */
class FxConversionTest {

    @Test
    fun directAndReciprocalRoundHalfAwayFromZero() {
        assertEquals(125L, FxConversion.convertMinor(100, 1_250_000))
        assertEquals(1L, FxConversion.convertMinor(1, 500_000))
        assertEquals(-1L, FxConversion.convertMinor(-1, 500_000))
        assertEquals(2L, FxConversion.convertMinor(3, 500_000))
        assertEquals(-2L, FxConversion.convertMinor(-3, 500_000))
        assertEquals(0L, FxConversion.convertMinor(1, 333_333))
        assertEquals(0L, FxConversion.convertMinor(-1, 333_333))

        assertEquals(1L, FxConversion.convertMinor(1, 2_000_000, reciprocal = true))
        assertEquals(-1L, FxConversion.convertMinor(-1, 2_000_000, reciprocal = true))
        assertEquals(2L, FxConversion.convertMinor(3, 2_000_000, reciprocal = true))
        assertEquals(-2L, FxConversion.convertMinor(-3, 2_000_000, reciprocal = true))
        assertEquals(0L, FxConversion.convertMinor(1, 3_000_000, reciprocal = true))
        assertEquals(0L, FxConversion.convertMinor(-1, 3_000_000, reciprocal = true))
    }

    @Test
    fun largeProductsDoNotOverflowLong() {
        assertEquals(
            9_000_000_000_000_000_000L,
            FxConversion.convertMinor(9_000_000_000_000_000_000L, 1_000_000),
        )
        assertEquals(
            Long.MAX_VALUE,
            FxConversion.convertMinor(Long.MAX_VALUE, 1_000_000),
        )
    }

    @Test
    fun aNonPositiveRateIsRejected() {
        val zero = runCatching { FxConversion.convertMinor(100, 0) }.exceptionOrNull()
        val negative = runCatching { FxConversion.convertMinor(100, -1) }.exceptionOrNull()

        assertTrue(zero is IllegalArgumentException)
        assertEquals("rate_micros must be positive", zero?.message)
        assertTrue(negative is IllegalArgumentException)
    }

    @Test
    fun resolverPrefersTheDirectPairThenTheReciprocalAtTheLatestDate() {
        val resolver = FxResolver(
            listOf(
                RateQuote("EUR", "USD", LocalDate.parse("2026-05-01"), 2_000_000),
                RateQuote("EUR", "USD", LocalDate.parse("2026-05-20"), 4_000_000),
            ),
        )

        assertNull(resolver.resolve("USD", "EUR", LocalDate.parse("2026-04-30")))
        assertEquals(
            ResolvedRate(
                fromCurrency = "EUR",
                toCurrency = "USD",
                rateDate = LocalDate.parse("2026-05-01"),
                rateMicros = 2_000_000,
                reciprocal = true,
            ),
            resolver.resolve("USD", "EUR", LocalDate.parse("2026-05-10")),
        )
        val later = resolver.resolve("USD", "EUR", LocalDate.parse("2026-05-20"))
        assertEquals(4_000_000L, later?.rateMicros)
        assertEquals(LocalDate.parse("2026-05-20"), later?.rateDate)
        assertEquals(true, later?.reciprocal)

        val direct = FxResolver(
            listOf(
                RateQuote("USD", "EUR", LocalDate.parse("2026-05-01"), 800_000),
                RateQuote("EUR", "USD", LocalDate.parse("2026-05-02"), 2_000_000),
            ),
        ).resolve("USD", "EUR", LocalDate.parse("2026-05-10"))
        assertEquals(
            ResolvedRate(
                fromCurrency = "USD",
                toCurrency = "EUR",
                rateDate = LocalDate.parse("2026-05-01"),
                rateMicros = 800_000,
                reciprocal = false,
            ),
            direct,
        )

        val identity = resolver.resolve("EUR", "EUR", LocalDate.parse("2026-05-10"))
        assertEquals(1_000_000L, identity?.rateMicros)
        assertEquals(false, identity?.reciprocal)
        assertEquals(LocalDate.parse("2026-05-10"), identity?.rateDate)
    }

    @Test
    fun resolverConvertsAtTheTransactionDateAndReportsTheAppliedQuote() {
        val resolver = FxResolver(
            listOf(RateQuote("EUR", "USD", LocalDate.parse("2026-05-01"), 2_000_000)),
        )

        val converted = resolver.convert(-1_000, "USD", "EUR", LocalDate.parse("2026-05-10"))

        assertEquals(-500L, converted?.first)
        assertEquals("EUR", converted?.second?.fromCurrency)
        assertEquals("USD", converted?.second?.toCurrency)
        assertEquals(true, converted?.second?.reciprocal)
        assertNull(resolver.convert(-100, "VES", "EUR", LocalDate.parse("2026-05-10")))
    }

    @Test
    fun trackerDeduplicatesAndSortsAppliedRatesLikeTheServer() {
        val tracker = ConversionTracker()
        val mayOne = ResolvedRate(
            "EUR", "USD", LocalDate.parse("2026-05-01"), 2_000_000, reciprocal = true,
        )
        val mayTwenty = ResolvedRate(
            "EUR", "USD", LocalDate.parse("2026-05-20"), 4_000_000, reciprocal = true,
        )
        val direct = ResolvedRate(
            "USD", "EUR", LocalDate.parse("2026-05-01"), 800_000, reciprocal = false,
        )

        tracker.recordConversion(mayTwenty)
        tracker.recordRate(direct)
        tracker.recordConversion(mayOne)
        tracker.recordConversion(mayOne)
        tracker.recordExcluded()

        assertEquals(3, tracker.converted)
        assertEquals(1, tracker.excluded)
        assertEquals(listOf(mayOne, mayTwenty, direct), tracker.appliedRates())
    }
}
