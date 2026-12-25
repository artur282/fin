package com.artur282.fin.domain

/**
 * Android 16+ Local Network Protection requires the runtime
 * ACCESS_LOCAL_NETWORK permission before an app targeting 36+ can reach a
 * local-network peer. Loopback stays exempt, so an adb-forwarded
 * 127.0.0.1 URL never prompts.
 */
object LocalNetwork {
    const val PERMISSION_DENIED_MESSAGE =
        "Local network permission is required to reach this server. " +
            "Allow nearby devices for Fin in Android settings and try again."

    /**
     * ACCESS_LOCAL_NETWORK is a runtime permission from API 37. On older
     * releases (including API 36) the OS does not know the permission, so the
     * permission check would always be denied and block LAN logins.
     */
    fun requiresRuntimePermission(sdkInt: Int): Boolean = sdkInt >= 37

    /** True when [rawUrl] points at a private/link-local LAN host (not loopback). */
    fun requiresLocalNetworkPermission(rawUrl: String): Boolean {
        val host = extractHost(rawUrl) ?: return false
        return hostRequiresPermission(host)
    }

    fun hostRequiresPermission(rawHost: String): Boolean {
        val host = rawHost.trim().lowercase().trimEnd('.').removeSurrounding("[", "]")
        if (host.isEmpty()) return false
        if (host == "localhost" || host == "::1") return false
        if (host.endsWith(".local")) return true
        if (host.contains(':')) return isPrivateIpv6(host)
        val parts = host.split('.')
        if (parts.size != 4) return false
        val octets = parts.map { part -> part.toIntOrNull() ?: return false }
        if (octets.any { it !in 0..255 }) return false
        val (a, b) = octets
        if (a == 127) return false
        return a == 10 ||
            (a == 172 && b in 16..31) ||
            (a == 192 && b == 168) ||
            (a == 169 && b == 254) ||
            (a == 100 && b in 64..127)
    }

    private fun extractHost(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        val scheme = trimmed.indexOf("://")
        if (scheme < 0) return null
        var rest = trimmed.substring(scheme + 3)
        val end = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }
        if (end >= 0) rest = rest.substring(0, end)
        if (rest.contains('@')) rest = rest.substringAfterLast('@')
        return if (rest.startsWith("[")) {
            val close = rest.indexOf(']')
            if (close < 0) null else rest.substring(0, close + 1)
        } else {
            rest.substringBefore(':')
        }
    }

    private fun isPrivateIpv6(host: String): Boolean {
        val first = host.substringBefore(':').toIntOrNull(16) ?: return false
        return (first and 0xFE00) == 0xFC00 || (first and 0xFFC0) == 0xFE80
    }
}
