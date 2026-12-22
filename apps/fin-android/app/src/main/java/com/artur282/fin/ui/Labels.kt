package com.artur282.fin.ui

import com.artur282.fin.domain.Money
import java.util.Locale

/**
 * Copy shared by Home and Reports. The count is the API's
 * `excluded_transactions`: transactions in another currency, which v1 never
 * converts. The old "transfers excluded" wording was wrong.
 */
fun excludedTransactionsLabel(count: Int): String =
    "$count transactions in other currencies excluded"

private val CURRENCY_CODE = Regex("[A-Z0-9]{3,10}")

/**
 * Formats a minor-unit input as a readable preview ("-1250" -> "= -€12.50").
 * Returns null while the text is not a whole number or the currency is invalid.
 */
fun minorUnitPreview(raw: String, currency: String, signed: Boolean = true): String? {
    if (raw.isBlank()) return null
    val amount = raw.trim().toLongOrNull() ?: return null
    val code = currency.trim().uppercase(Locale.ROOT)
    if (!CURRENCY_CODE.matches(code)) return null
    val formatted = if (signed) Money.signed(amount, code) else Money.format(amount, code)
    return "= $formatted"
}
