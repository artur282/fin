package com.artur282.fin.domain

import java.util.Locale

/** Normalises the API base URL typed on the login screen. */
object BaseUrl {

    private const val HTTP = "http://"
    private const val HTTPS = "https://"

    /**
     * Returns the URL without a trailing slash, or null when it is missing a
     * scheme or a host. Only http and https are accepted: the emulator talks to
     * the host at http://10.0.2.2:8000.
     */
    fun normalize(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase(Locale.ROOT)
        if (!lower.startsWith(HTTP) && !lower.startsWith(HTTPS)) return null
        val withoutTrailingSlashes = trimmed.trimEnd('/')
        val schemeLength = if (lower.startsWith(HTTPS)) HTTPS.length else HTTP.length
        if (withoutTrailingSlashes.length <= schemeLength) return null
        return withoutTrailingSlashes
    }
}
