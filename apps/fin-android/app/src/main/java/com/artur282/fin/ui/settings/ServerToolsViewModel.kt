package com.artur282.fin.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.artur282.fin.data.api.DeviceDto
import com.artur282.fin.ui.describeFailure
import java.io.OutputStream
import java.time.Instant
import java.time.LocalDate
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** S5: Settings > Server data export state. */
data class ServerExportUiState(
    val busy: Boolean = false,
    val notice: String? = null,
    val error: String? = null,
    /** ISO instant recorded when the last export finished. */
    val exportedAt: String? = null,
)

/**
 * S5: full server account export (`GET /v1/export`). The screen opens the SAF
 * stream and passes it in; the JSON body is streamed as UTF-8 so large
 * exports are not copied into a second in-memory string.
 */
class ServerExportViewModel(
    private val exportData: suspend () -> String,
    private val today: () -> LocalDate = { LocalDate.now() },
    private val now: () -> String = { Instant.now().toString() },
) : ViewModel() {

    private val _state = MutableStateFlow(ServerExportUiState())
    val state: StateFlow<ServerExportUiState> = _state.asStateFlow()

    fun suggestedFileName(): String = "fin-export-${today()}.json"

    fun exportTo(open: suspend () -> OutputStream) {
        if (_state.value.busy) return
        val fileName = suggestedFileName()
        _state.update { it.copy(busy = true, notice = null, error = null, exportedAt = null) }
        viewModelScope.launch {
            val outcome: Result<Unit> = try {
                withContext(Dispatchers.IO) {
                    val document = exportData()
                    if (document.isBlank()) {
                        throw IllegalStateException(EMPTY_EXPORT)
                    }
                    open().use { stream ->
                        document.byteInputStream(Charsets.UTF_8).use { input ->
                            input.copyTo(stream)
                        }
                    }
                }
                Result.success(Unit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            outcome.fold(
                onSuccess = {
                    _state.update {
                        it.copy(
                            busy = false,
                            notice = "Server data exported: $fileName",
                            error = null,
                            exportedAt = now(),
                        )
                    }
                },
                onFailure = { failure ->
                    _state.update {
                        it.copy(
                            busy = false,
                            notice = null,
                            error = describeFailure(failure).message,
                            exportedAt = null,
                        )
                    }
                },
            )
        }
    }

    /** The system picker is missing or refused the intent. */
    fun reportFailure(message: String?) {
        _state.update { it.copy(error = message ?: EXPORT_FAILED) }
    }

    fun dismissMessages() {
        _state.update { it.copy(notice = null, error = null) }
    }

    companion object {
        const val EXPORT_FAILED = "The server data could not be exported"
        const val EMPTY_EXPORT = "The server returned an empty export"

        fun factory(
            exportData: suspend () -> String,
            today: () -> LocalDate = { LocalDate.now() },
            now: () -> String = { Instant.now().toString() },
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { ServerExportViewModel(exportData, today, now) }
        }
    }
}

/** S6: Settings > Devices state. */
data class DevicesUiState(
    val loading: Boolean = false,
    val busyId: String? = null,
    val devices: List<DeviceDto> = emptyList(),
    val error: String? = null,
    val notice: String? = null,
)

/**
 * S6: device/session management (`GET /v1/devices`, `DELETE /v1/devices/{id}`).
 * Revoking the current device delegates the session cleanup to the caller via
 * [onCurrentDeviceRevoked]; failures never clear the session by themselves.
 */
class DevicesViewModel(
    private val devices: suspend () -> List<DeviceDto>,
    private val revoke: suspend (String) -> Unit,
    private val currentDeviceId: () -> String?,
    private val onCurrentDeviceRevoked: () -> Unit,
    private val now: () -> String = { Instant.now().toString() },
) : ViewModel() {

    private val _state = MutableStateFlow(DevicesUiState())
    val state: StateFlow<DevicesUiState> = _state.asStateFlow()

    fun isCurrent(device: DeviceDto): Boolean = device.id == currentDeviceId()

    fun load() {
        if (_state.value.loading) return
        _state.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            try {
                val list = devices()
                _state.update {
                    it.copy(loading = false, devices = list, error = null)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(loading = false, error = describeFailure(e).message)
                }
            }
        }
    }

    fun revokeDevice(device: DeviceDto) {
        if (_state.value.busyId != null) return
        if (device.revokedAt != null) return
        _state.update { it.copy(busyId = device.id, error = null, notice = null) }
        viewModelScope.launch {
            try {
                revoke(device.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(busyId = null, error = describeFailure(e).message)
                }
                return@launch
            }
            if (device.id == currentDeviceId()) {
                markRevokedLocally(device.id)
                _state.update { it.copy(busyId = null, notice = "Device revoked", error = null) }
                onCurrentDeviceRevoked()
                return@launch
            }
            markRevokedLocally(device.id)
            _state.update { it.copy(busyId = null, notice = "Device revoked", error = null) }
            try {
                val refreshed = devices()
                _state.update { it.copy(devices = refreshed, loading = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Revocation succeeded; keep the optimistic revoked row.
            }
        }
    }

    private fun markRevokedLocally(id: String) {
        _state.update { current ->
            current.copy(
                devices = current.devices.map { row ->
                    if (row.id == id && row.revokedAt == null) {
                        row.copy(revokedAt = now())
                    } else {
                        row
                    }
                },
            )
        }
    }

    companion object {
        fun factory(
            devices: suspend () -> List<DeviceDto>,
            revoke: suspend (String) -> Unit,
            currentDeviceId: () -> String?,
            onCurrentDeviceRevoked: () -> Unit,
            now: () -> String = { Instant.now().toString() },
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer {
                DevicesViewModel(devices, revoke, currentDeviceId, onCurrentDeviceRevoked, now)
            }
        }
    }
}

/**
 * Reads the `did` claim from a JWT access token without verifying the
 * signature. The token came straight from our own token store over TLS; this
 * is only used to mark the current row in the device list. Any malformed token
 * yields null so callers degrade to "no current device known".
 */
fun currentDeviceIdFromAccessToken(token: String?): String? {
    val raw = token?.trim().orEmpty()
    if (raw.isEmpty()) return null
    val parts = raw.split('.')
    if (parts.size != 3 || parts.any { it.isEmpty() }) return null
    return try {
        val segment = parts[1]
        val padded = segment + "=".repeat((4 - segment.length % 4) % 4)
        val payload = String(Base64.getUrlDecoder().decode(padded), Charsets.UTF_8)
        val did = Json.parseToJsonElement(payload).jsonObject["did"]?.jsonPrimitive
        if (did == null || !did.isString) null else did.content.trim().takeIf { it.isNotEmpty() }
    } catch (_: Exception) {
        null
    }
}
