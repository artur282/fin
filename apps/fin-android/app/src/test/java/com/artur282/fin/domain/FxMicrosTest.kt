package com.artur282.fin.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Exact decimal -> micros parsing and display; never floats. */
class FxMicrosTest {

    @Test
    fun parsesDecimalsExactlyToMicros() {
        assertEquals(1_000_000L, FxMicros.parseRateMicros("1"))
        assertEquals(1_250_000L, FxMicros.parseRateMicros("1.25"))
        assertEquals(800_000L, FxMicros.parseRateMicros("0.8"))
        assertEquals(1L, FxMicros.parseRateMicros("0.000001"))
        assertEquals(1_500_000L, FxMicros.parseRateMicros("001.500000"))
        assertEquals(Long.MAX_VALUE, FxMicros.parseRateMicros("9223372036854.775807"))
    }

    @Test
    fun rejectsMalformedZeroNegativeAndOverflowingRates() {
        val cases = listOf(
            "" to "Rate must be a positive decimal number",
            "abc" to "Rate must be a positive decimal number",
            "-1" to "Rate must be a positive decimal number",
            "1." to "Rate must be a positive decimal number",
            ".5" to "Rate must be a positive decimal number",
            "1,25" to "Rate must be a positive decimal number",
            "0" to "Rate must be greater than zero",
            "0.000000" to "Rate must be greater than zero",
            "1.2345678" to "Rate can have at most 6 decimal places",
            "9223372036854.775808" to "Rate is too large",
        )

        cases.forEach { (raw, expected) ->
            val failure = runCatching { FxMicros.parseRateMicros(raw) }.exceptionOrNull()
            assertTrue("expected IllegalArgumentException for $raw, got $failure", failure is IllegalArgumentException)
            assertEquals(expected, failure?.message)
        }
    }

    @Test
    fun formatsMicrosWithoutTrailingZeros() {
        assertEquals("1", FxMicros.formatRateMicros(1_000_000))
        assertEquals("1.25", FxMicros.formatRateMicros(1_250_000))
        assertEquals("0.8", FxMicros.formatRateMicros(800_000))
        assertEquals("0.000001", FxMicros.formatRateMicros(1))
        assertEquals("1.255", FxMicros.formatRateMicros(1_255_000))
        assertEquals("9223372036854.775807", FxMicros.formatRateMicros(Long.MAX_VALUE))
    }

    @Test
    fun formattedRatesRoundTripThroughTheParser() {
        val samples = listOf(1L, 800_000L, 1_255_000L, 2_000_000L, Long.MAX_VALUE)
        samples.forEach { micros ->
            assertEquals(micros, FxMicros.parseRateMicros(FxMicros.formatRateMicros(micros)))
        }
    }
}
