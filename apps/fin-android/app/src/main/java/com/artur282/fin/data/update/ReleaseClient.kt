package com.artur282.fin.data.update

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.contentLength
import io.ktor.http.isSuccess
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import java.io.File

/**
 * Talks to the public GitHub Releases API and the release assets.
 *
 * The repo is a compile-time constant: one Fin build updates from one release
 * feed. No token is sent; a rate-limited 403 surfaces as an error in Settings.
 */
class ReleaseClient(engine: HttpClientEngine? = null) {

    private val client = HttpClient(engine ?: OkHttp.create()) {
        expectSuccess = false
        install(HttpTimeout) {
            connectTimeoutMillis = 10_000
            socketTimeoutMillis = 60_000
            requestTimeoutMillis = 5 * 60_000
        }
    }

    suspend fun latestRelease(): ReleaseInfo {
        val response = try {
            client.get(RELEASE_URL) { gitHubHeaders() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw UpdateException("Cannot reach GitHub to check for updates", e)
        }
        if (!response.status.isSuccess()) {
            throw UpdateException(
                "GitHub returned HTTP ${response.status.value} for the latest release",
            )
        }
        return parseRelease(response.bodyAsText())
    }

    /** Reads a small release asset such as SHA256SUMS into memory. */
    suspend fun downloadText(url: String): String {
        val response = try {
            client.get(url) { gitHubHeaders() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw UpdateException("Cannot download the release checksums", e)
        }
        if (!response.status.isSuccess()) {
            throw UpdateException("Download failed with HTTP ${response.status.value}")
        }
        return response.bodyAsText()
    }

    /**
     * Streams [url] into [destination], reporting (downloadedBytes, totalBytes)
     * as chunks arrive. Total is null when GitHub sends no Content-Length.
     */
    suspend fun download(
        url: String,
        destination: File,
        onProgress: (downloaded: Long, total: Long?) -> Unit = { _, _ -> },
    ) {
        destination.parentFile?.mkdirs()
        try {
            client.prepareGet(url) { gitHubHeaders() }.execute { response ->
                if (!response.status.isSuccess()) {
                    throw UpdateException("Download failed with HTTP ${response.status.value}")
                }
                val total = response.contentLength()
                val channel = response.bodyAsChannel()
                var downloaded = 0L
                destination.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = channel.readAvailable(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        onProgress(downloaded, total)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UpdateException) {
            throw e
        } catch (e: Exception) {
            throw UpdateException("Cannot download the release APK", e)
        }
    }

    fun close() {
        client.close()
    }

    private fun HttpRequestBuilder.gitHubHeaders() {
        header(HttpHeaders.UserAgent, USER_AGENT)
        header(HttpHeaders.Accept, "application/vnd.github+json")
    }

    companion object {
        const val DEFAULT_REPO = "artur282/fin"
        const val RELEASE_URL = "https://api.github.com/repos/$DEFAULT_REPO/releases/latest"
        const val USER_AGENT = "fin-android-updater"
        const val APK_MIME_TYPE = "application/vnd.android.package-archive"
    }
}
