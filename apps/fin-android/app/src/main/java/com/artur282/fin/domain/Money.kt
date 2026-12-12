package com.artur282.fin.domain

import java.util.Locale

/**
 * Minor-unit money formatting for the amounts the API returns.
 *
 * Deliberately independent of [java.text.NumberFormat]: the UI never changes
 * because of the device locale, so "-$1,234.56" always looks the same. Kept in
 * plain Kotlin so it is covered by a JVM unit test.
 */
object Money {

    private val symbols: Map<String, String> = mapOf(
        "ARS" to "$",
        "BRL" to "R$",
        "CHF" to "CHF ",
        "CLP" to "$",
        "COP" to "$",
        "EUR" to "€",
        "GBP" to "£",
        "JPY" to "¥",
        "MXN" to "$",
        "PEN" to "S/",
        "USD" to "$",
        "UYU" to "\$U ",
    )

    /** Formats [minor] cents as a signed, grouped amount for [currency]. */
    fun format(minor: Long, currency: String): String {
        val code = currency.trim().uppercase(Locale.ROOT)
        val symbol = symbols[code] ?: "$code "
        val negative = minor < 0
        val magnitude = if (negative) -minor else minor
        return buildString {
            if (negative) append('-')
            append(symbol)
            append(grouped(magnitude / 100))
            append('.')
            append((magnitude % 100).toString().padStart(2, '0'))
        }
    }

    /** Formats a signed delta: "+$12.30" or "-$12.30". */
    fun signed(minor: Long, currency: String): String =
        if (minor >= 0) "+${format(minor, currency)}" else format(minor, currency)

    /** Groups a whole amount with commas: 1234567 -> "1,234,567". */
    fun grouped(value: Long): String {
        val digits = value.toString()
        val out = StringBuilder(digits.length + digits.length / 3)
        for ((index, char) in digits.withIndex()) {
            if (index > 0 && (digits.length - index) % 3 == 0) {
                out.append(',')
            }
            out.append(char)
        }
        return out.toString()
    }
}
