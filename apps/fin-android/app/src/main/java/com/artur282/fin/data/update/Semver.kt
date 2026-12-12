package com.artur282.fin.data.update

/**
 * Strict MAJOR.MINOR.PATCH, the shape of every Fin release tag. Prereleases and
 * build metadata are rejected on purpose: the updater only offers stable
 * releases.
 */
data class Semver(val major: Int, val minor: Int, val patch: Int) : Comparable<Semver> {

    override fun compareTo(other: Semver): Int {
        val majorDiff = major.compareTo(other.major)
        if (majorDiff != 0) return majorDiff
        val minorDiff = minor.compareTo(other.minor)
        if (minorDiff != 0) return minorDiff
        return patch.compareTo(other.patch)
    }

    override fun toString(): String = "$major.$minor.$patch"
}

private val semverPattern = Regex("""[vV]?(\d+)\.(\d+)\.(\d+)""")

/** Parses `v1.2.3` or `1.2.3`; returns null for anything else. */
fun parseSemver(raw: String): Semver? {
    val match = semverPattern.matchEntire(raw.trim()) ?: return null
    val (major, minor, patch) = match.destructured
    return Semver(
        major = major.toIntOrNull() ?: return null,
        minor = minor.toIntOrNull() ?: return null,
        patch = patch.toIntOrNull() ?: return null,
    )
}

/** True only when both tags parse and [candidate] is strictly newer than [current]. */
fun isNewerVersion(current: String, candidate: String): Boolean {
    val currentVersion = parseSemver(current) ?: return false
    val candidateVersion = parseSemver(candidate) ?: return false
    return candidateVersion > currentVersion
}
