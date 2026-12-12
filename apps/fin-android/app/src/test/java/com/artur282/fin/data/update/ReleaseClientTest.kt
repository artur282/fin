package com.artur282.fin.data.update

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The GitHub transport: latest-release JSON, error mapping and APK streaming. */
class ReleaseClientTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun readsTheLatestReleaseFromThePublicFeed() = runTest {
        val engine = MockEngine { request ->
            assertEquals("api.github.com", request.url.host)
            assertEquals("/repos/artur282/fin/releases/latest", request.url.encodedPath)
            assertEquals("fin-android-updater", request.headers[HttpHeaders.UserAgent])
            respondJson(
                """
                {
                  "tag_name": "v0.2.0",
                  "html_url": "https://github.com/artur282/fin/releases/tag/v0.2.0",
                  "draft": false,
                  "prerelease": false,
                  "assets": [
                    {
                      "name": "fin-android-0.2.0.apk",
                      "browser_download_url": "https://github.com/artur282/fin/releases/download/v0.2.0/fin-android-0.2.0.apk",
                      "size": 1234
                    },
                    {
                      "name": "SHA256SUMS",
                      "browser_download_url": "https://github.com/artur282/fin/releases/download/v0.2.0/SHA256SUMS",
                      "size": 99
                    }
                  ]
                }
                """.trimIndent(),
            )
        }
        val client = ReleaseClient(engine)

        try {
            val release = client.latestRelease()
            assertEquals("v0.2.0", release.tagName)
            assertEquals(Semver(0, 2, 0), release.version)
            assertEquals("fin-android-0.2.0.apk", apkAsset(release)?.name)
            assertEquals("SHA256SUMS", checksumsAsset(release)?.name)
        } finally {
            client.close()
        }
    }

    @Test
    fun anHttpErrorBecomesAnUpdateException() = runTest {
        val engine = MockEngine {
            respondJson("""{"message":"Not Found"}""", HttpStatusCode.NotFound)
        }
        val client = ReleaseClient(engine)

        try {
            val failure = runCatching { client.latestRelease() }.exceptionOrNull()
            assertTrue(failure is UpdateException)
            assertTrue(failure!!.message!!.contains("404"))
        } finally {
            client.close()
        }
    }

    @Test
    fun downloadStreamsTheAssetToTheDestinationFile() = runTest {
        val bytes = ByteArray(200_000) { (it % 251).toByte() }
        val engine = MockEngine {
            respond(content = bytes, status = HttpStatusCode.OK)
        }
        val client = ReleaseClient(engine)
        val destination = temporaryFolder.newFile("fin-android-0.2.0.apk")
        val seen = mutableListOf<Long>()

        try {
            client.download(
                "https://github.com/artur282/fin/releases/download/v0.2.0/fin-android-0.2.0.apk",
                destination,
            ) { downloaded, _ -> seen += downloaded }
        } finally {
            client.close()
        }

        assertTrue(destination.readBytes().contentEquals(bytes))
        assertEquals(bytes.size.toLong(), seen.last())
    }

    private fun MockRequestHandleScope.respondJson(
        content: String,
        status: HttpStatusCode = HttpStatusCode.OK,
    ) = respond(
        content = content,
        status = status,
        headers = headersOf(HttpHeaders.ContentType, "application/json"),
    )
}