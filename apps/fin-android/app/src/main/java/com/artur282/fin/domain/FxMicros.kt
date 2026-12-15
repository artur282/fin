package com.artur282.fin.domain

import java.math.BigInteger

/**
 * Exact decimal <-> micros conversion for FX rates. The UI accepts a human
 * decimal like "1.255" and stores integer micros; no floating point is used.
 */
object FxMicros {

    private const val SCALE = 1_000_000L
    private const val FRACTION_DIGITS = 6
    private val DECIMAL = Regex("[0-9]+(\\.[0-9]+)?")
    private val MAX_MICROS = BigInteger.valueOf(Long.MAX_VALUE)

    fun parseRateMicros(raw: String): Long {
        val value = raw.trim()
        if (!DECIMAL.matches(value)) {
            throw IllegalArgumentException("Rate must be a positive decimal number")
        }
        val parts = value.split(".")
        val fraction = parts.getOrNull(1).orEmpty()
        if (fraction.length > FRACTION_DIGITS) {
            throw IllegalArgumentException("Rate can have at most 6 decimal places")
        }
        val padded = fraction.padEnd(FRACTION_DIGITS, '0')
        val micros = BigInteger(parts[0] + padded)
        if (micros > MAX_MICROS) {
            throw IllegalArgumentException("Rate is too large")
        }
        val result = micros.toLong()
        if (result <= 0L) {
            throw IllegalArgumentException("Rate must be greater than zero")
        }
        return result
    }

    fun formatRateMicros(micros: Long): String {
        require(micros > 0) { "rate_micros must be positive" }
        val whole = micros / SCALE
        val fraction = (micros % SCALE).toString().padStart(FRACTION_DIGITS, '0').trimEnd('0')
        return if (fraction.isEmpty()) whole.toString() else "$whole.$fraction"
    }
}
