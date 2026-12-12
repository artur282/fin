package com.artur282.fin.data.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import com.artur282.fin.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

enum class UpdatePhase { IDLE, CHECKING, UP_TO_DATE, AVAILABLE, DOWNLOADING, READY, ERROR }

data class UpdateUiState(
    val currentVersion: String = BuildConfig.VERSION_NAME,
    val phase: UpdatePhase = UpdatePhase.IDLE,
    val availableVersion: String? = null,
    val downloadedBytes: Long = 0,
    val totalBytes: Long? = null,
    val apkPath: String? = null,
    val error: String? = null,
)

/**
 * App-scoped update surface shared by the start-up check and Settings.
 *
 * The checked release, the downloaded APK and the progress live in one
 * StateFlow owned by the application container, so leaving Settings during a
 * download does not cancel it. Installation is never silent: [installIntent]
 * only builds the system package-installer intent, and Android still asks the
 * user to allow unknown sources.
 */
class UpdateManager(context: Context) {

    private val appContext = context.applicationContext
    private val client = ReleaseClient()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val checkMutex = Mutex()
    private var latest: ReleaseInfo? = null

    private val _state = MutableStateFlow(UpdateUiState())
    val state: StateFlow<UpdateUiState> = _state.asStateFlow()

    /** Silent check on app start; errors stay in the state for Settings. */
    fun checkOnStart() = launchCheck()

    fun checkNow() = launchCheck()

    fun downloadAndVerify() {
        val release = latest ?: return
        if (_state.value.phase == UpdatePhase.DOWNLOADING) return
        scope.launch {
            val apk = apkAsset(release)
            val checksums = checksumsAsset(release)
            if (apk == null || checksums == null) {
                _state.update {
                    it.copy(
                        phase = UpdatePhase.ERROR,
                        error = "This release has no APK or SHA256SUMS asset",
                    )
                }
                return@launch
            }
            val directory = updatesDirectory()
            val target = File(directory, File(apk.name).name)
            _state.update {
                it.copy(
                    phase = UpdatePhase.DOWNLOADING,
                    downloadedBytes = 0,
                    totalBytes = apk.size.takeIf { size -> size > 0 },
                    apkPath = null,
                    error = null,
                )
            }
            try {
                val sums = withContext(Dispatchers.IO) { client.downloadText(checksums.downloadUrl) }
                val expected = parseSha256Sums(sums, apk.name)
                    ?: throw UpdateException("SHA256SUMS has no checksum for ${apk.name}")
                var lastPercent = -1
                withContext(Dispatchers.IO) {
                    directory.listFiles()
                        ?.filter { it.isFile && it != target }
                        ?.forEach { it.delete() }
                    if (target.exists()) target.delete()
                    client.download(apk.downloadUrl, target) { downloaded, total ->
                        val percent = total?.takeIf { it > 0 }
                            ?.let { (downloaded * 100 / it).toInt() }
                            ?: -1
                        if (percent != lastPercent) {
                            lastPercent = percent
                            _state.update {
                                it.copy(downloadedBytes = downloaded, totalBytes = total)
                            }
                        }
                    }
                    verifySha256(target, expected)
                }
                _state.update {
                    it.copy(
                        phase = UpdatePhase.READY,
                        apkPath = target.absolutePath,
                        downloadedBytes = target.length(),
                        totalBytes = target.length(),
                        error = null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                target.delete()
                _state.update {
                    it.copy(
                        phase = UpdatePhase.ERROR,
                        apkPath = null,
                        error = e.message ?: "Download failed",
                    )
                }
            }
        }
    }

    /** The system installer intent for a verified APK, or null if it vanished. */
    fun installIntent(apkPath: String): Intent? {
        val file = File(apkPath)
        if (!file.isFile) return null
        val uri = FileProvider.getUriForFile(
            appContext,
            "${appContext.packageName}.fileprovider",
            file,
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, ReleaseClient.APK_MIME_TYPE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun canInstallPackages(): Boolean =
        appContext.packageManager.canRequestPackageInstalls()

    /** Android's per-app unknown-sources screen; the user grants installs there. */
    fun unknownSourcesIntent(): Intent = Intent(
        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
        Uri.parse("package:${appContext.packageName}"),
    )

    fun reportInstallFailure(message: String) {
        _state.update { it.copy(error = message) }
    }

    private fun launchCheck() {
        if (checkMutex.isLocked) return
        scope.launch { check() }
    }

    private suspend fun check() = checkMutex.withLock {
        _state.update { it.copy(phase = UpdatePhase.CHECKING, error = null) }
        try {
            val release = withContext(Dispatchers.IO) { client.latestRelease() }
            latest = release
            if (isNewerVersion(BuildConfig.VERSION_NAME, release.tagName)) {
                _state.update {
                    it.copy(
                        phase = UpdatePhase.AVAILABLE,
                        availableVersion = release.version.toString(),
                        apkPath = null,
                        downloadedBytes = 0,
                        totalBytes = null,
                        error = null,
                    )
                }
            } else {
                _state.update {
                    it.copy(
                        phase = UpdatePhase.UP_TO_DATE,
                        availableVersion = null,
                        error = null,
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update {
                it.copy(phase = UpdatePhase.ERROR, error = e.message ?: "Update check failed")
            }
        }
    }

    private fun updatesDirectory(): File =
        File(appContext.cacheDir, UPDATES_DIR).apply { mkdirs() }

    private companion object {
        const val UPDATES_DIR = "updates"
    }
}
