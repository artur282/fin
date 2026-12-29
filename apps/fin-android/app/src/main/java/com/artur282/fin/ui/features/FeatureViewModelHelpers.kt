package com.artur282.fin.ui.features

import java.util.Locale

internal const val FEATURE_CURRENCY_ERROR = "Currency must be a 3-10 character uppercase code"
internal val FEATURE_CURRENCY = Regex("[A-Z0-9]{3,10}")

internal fun normalizeCurrency(raw: String): String = raw.trim().uppercase(Locale.ROOT)

internal fun currencyErrorOrNull(raw: String): String? {
    val value = normalizeCurrency(raw)
    return if (value.isEmpty() || !FEATURE_CURRENCY.matches(value)) FEATURE_CURRENCY_ERROR else null
}
