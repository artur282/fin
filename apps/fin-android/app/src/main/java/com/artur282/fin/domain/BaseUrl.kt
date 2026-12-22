package com.artur282.fin.domain

import java.util.Locale

/** Normalises the API base URL typed on the login screen. */
object BaseUrl {

    private const val HTTP = "http://"
    private const val HTTPS = "https://"

    /**
     * Returns the URL without a trailing slash, or null when it is missing a
     * scheme or a host. Only http and https are accepted; when [allowCleartext]
     * is false (release builds), plain http is rejected as well.
     */
    fun normalize(raw: String, allowCleartext: Boolean = true): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase(Locale.ROOT)
        if (!lower.startsWith(HTTP) && !lower.startsWith(HTTPS)) return null
        if (!allowCleartext && lower.startsWith(HTTP)) return null
        val withoutTrailingSlashes = trimmed.trimEnd('/')
        val schemeLength = if (lower.startsWith(HTTPS)) HTTPS.length else HTTP.length
        if (withoutTrailingSlashes.length <= schemeLength) return null
        return withoutTrailingSlashes
    }
}
