package com.artur282.fin.data.update

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** A failure the updater reports verbatim in Settings. */
class UpdateException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** One downloadable file attached to a GitHub release. */
data class ReleaseAssetInfo(
    val name: String,
    val downloadUrl: String,
    val size: Long = 0,
)

/** The subset of the GitHub latest-release payload the updater relies on. */
data class ReleaseInfo(
    val tagName: String,
    val version: Semver,
    val pageUrl: String,
    val assets: List<ReleaseAssetInfo>,
)

@Serializable
private data class GitHubAssetDto(
    val name: String = "",
    @SerialName("browser_download_url") val browserDownloadUrl: String = "",
    val size: Long = 0,
)

@Serializable
private data class GitHubReleaseDto(
    @SerialName("tag_name") val tagName: String = "",
    @SerialName("html_url") val htmlUrl: String = "",
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    val assets: List<GitHubAssetDto> = emptyList(),
)

private val releaseJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

/**
 * Parses a GitHub release payload. Drafts and prereleases fail on purpose: the
 * updater never offers work-in-progress builds.
 */
fun parseRelease(body: String): ReleaseInfo {
    val dto = try {
        releaseJson.decodeFromString<GitHubReleaseDto>(body)
    } catch (e: Exception) {
        throw UpdateException("GitHub returned an unreadable release payload", e)
    }
    val tag = dto.tagName.trim()
    if (tag.isEmpty()) throw UpdateException("Release payload has no tag_name")
    if (dto.draft) throw UpdateException("Release $tag is a draft; ignored")
    if (dto.prerelease) throw UpdateException("Release $tag is a prerelease; ignored")
    val version = parseSemver(tag)
        ?: throw UpdateException("Release has an invalid version tag \"$tag\"")
    return ReleaseInfo(
        tagName = tag,
        version = version,
        pageUrl = dto.htmlUrl,
        assets = dto.assets.map {
            ReleaseAssetInfo(name = it.name, downloadUrl = it.browserDownloadUrl, size = it.size)
        },
    )
}

private const val APK_EXTENSION = ".apk"
const val CHECKSUMS_ASSET = "SHA256SUMS"

/** True for `*.apk`; the `*.apk.sha256` sidecar and desktop assets do not match. */
fun isApkName(name: String): Boolean =
    name.length > APK_EXTENSION.length && name.lowercase().endsWith(APK_EXTENSION)

/** The first downloadable .apk asset of a release, if any. */
fun apkAsset(release: ReleaseInfo): ReleaseAssetInfo? =
    release.assets.firstOrNull { isApkName(it.name) && it.downloadUrl.isNotBlank() }

/** The SHA256SUMS asset, matched case-insensitively like the desktop updater. */
fun checksumsAsset(release: ReleaseInfo): ReleaseAssetInfo? =
    release.assets.firstOrNull {
        it.name.equals(CHECKSUMS_ASSET, ignoreCase = true) && it.downloadUrl.isNotBlank()
    }
