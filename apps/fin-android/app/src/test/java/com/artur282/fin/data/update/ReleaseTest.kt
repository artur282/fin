package com.artur282.fin.data.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Parsing the GitHub latest-release payload and picking the Android assets. */
class ReleaseTest {

    private val fixture = """
        {
          "url": "https://api.github.com/repos/artur282/fin/releases/42",
          "html_url": "https://github.com/artur282/fin/releases/tag/v0.2.0",
          "tag_name": "v0.2.0",
          "name": "Fin 0.2.0",
          "draft": false,
          "prerelease": false,
          "assets": [
            {
              "name": "Fin_0.2.0_amd64.AppImage",
              "browser_download_url": "https://github.com/artur282/fin/releases/download/v0.2.0/Fin_0.2.0_amd64.AppImage",
              "size": 81234567
            },
            {
              "name": "Fin_0.2.0_amd64.deb",
              "browser_download_url": "https://github.com/artur282/fin/releases/download/v0.2.0/Fin_0.2.0_amd64.deb",
              "size": 71234567
            },
            {
              "name": "fin-android-0.2.0.apk",
              "browser_download_url": "https://github.com/artur282/fin/releases/download/v0.2.0/fin-android-0.2.0.apk",
              "size": 12345678
            },
            {
              "name": "fin-android-0.2.0.apk.sha256",
              "browser_download_url": "https://github.com/artur282/fin/releases/download/v0.2.0/fin-android-0.2.0.apk.sha256",
              "size": 65
            },
            {
              "name": "SHA256SUMS",
              "browser_download_url": "https://github.com/artur282/fin/releases/download/v0.2.0/SHA256SUMS",
              "size": 400
            }
          ]
        }
    """.trimIndent()

    @Test
    fun parsesTagVersionPageAndAssets() {
        val release = parseRelease(fixture)

        assertEquals("v0.2.0", release.tagName)
        assertEquals(Semver(0, 2, 0), release.version)
        assertEquals("https://github.com/artur282/fin/releases/tag/v0.2.0", release.pageUrl)
        assertEquals(5, release.assets.size)
    }

    @Test
    fun selectsTheApkAndIgnoresTheDesktopAndChecksumSidecarAssets() {
        val release = parseRelease(fixture)

        val apk = apkAsset(release)
        assertEquals("fin-android-0.2.0.apk", apk?.name)
        assertEquals(
            "https://github.com/artur282/fin/releases/download/v0.2.0/fin-android-0.2.0.apk",
            apk?.downloadUrl,
        )
        assertEquals(12345678L, apk?.size)

        assertFalse(isApkName("fin-android-0.2.0.apk.sha256"))
        assertFalse(isApkName("Fin_0.2.0_amd64.AppImage"))
        assertFalse(isApkName("Fin_0.2.0_amd64.deb"))
        assertFalse(isApkName("SHA256SUMS"))
        assertFalse(isApkName("apk"))
        assertFalse(isApkName(""))
        assertTrue(isApkName("fin-android-0.2.0.APK"))
    }

    @Test
    fun findsTheChecksumsAssetCaseInsensitively() {
        val release = parseRelease(fixture)
        assertEquals("SHA256SUMS", checksumsAsset(release)?.name)

        val lowerCase = parseRelease(fixture.replace("\"SHA256SUMS\"", "\"sha256sums\""))
        assertEquals("sha256sums", checksumsAsset(lowerCase)?.name)
    }

    @Test
    fun aReleaseWithoutAssetsHasNoDownloadTarget() {
        val release = parseRelease("""{"tag_name":"v0.3.0","html_url":"https://example.test/release"}""")

        assertTrue(release.assets.isEmpty())
        assertNull(apkAsset(release))
        assertNull(checksumsAsset(release))
    }

    @Test
    fun draftsPrereleasesAndBrokenTagsAreRejected() {
        val draft = runCatching { parseRelease("""{"tag_name":"v9.9.9","draft":true,"assets":[]}""") }
        assertTrue(draft.isFailure)
        assertTrue(draft.exceptionOrNull()!!.message!!.contains("draft"))

        val prerelease = runCatching {
            parseRelease("""{"tag_name":"v9.9.9","prerelease":true,"assets":[]}""")
        }
        assertTrue(prerelease.isFailure)
        assertTrue(prerelease.exceptionOrNull()!!.message!!.contains("prerelease"))

        val noTag = runCatching { parseRelease("""{"assets":[]}""") }
        assertTrue(noTag.isFailure)
        assertTrue(noTag.exceptionOrNull()!!.message!!.contains("tag_name"))

        val badVersion = runCatching { parseRelease("""{"tag_name":"nightly","assets":[]}""") }
        assertTrue(badVersion.isFailure)
        assertTrue(badVersion.exceptionOrNull()!!.message!!.contains("invalid version"))

        val notJson = runCatching { parseRelease("not json") }
        assertTrue(notJson.isFailure)
    }
}