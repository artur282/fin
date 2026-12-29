package com.artur282.fin.ui.settings

import com.artur282.fin.data.api.ApiException
import com.artur282.fin.data.api.DeviceDto
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/** S5/S6: server export, device management and JWT device claim decoding. */
@OptIn(ExperimentalCoroutinesApi::class)
class ServerToolsViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    // --- export -------------------------------------------------------------

    @Test
    fun exportWritesUtf8JsonAndSuggestsDatedFileName() = runTest(dispatcher) {
        val document = """{"schema_version":1,"accounts":[{"name":"Ahorro ñ"}]}"""
        val viewModel = ServerExportViewModel(
            exportData = { document },
            today = { LocalDate.of(2026, 12, 29) },
            now = { "2026-12-29T10:00:00Z" },
        )
        val bytes = ByteArrayOutputStream()

        assertEquals("fin-export-2026-12-29.json", viewModel.suggestedFileName())
        viewModel.exportTo { bytes }
        assertTrue(viewModel.state.value.busy)

        val state = awaitExport(viewModel) { !it.busy && it.notice != null }
        assertNull(state.error)
        assertTrue(state.notice!!.contains("fin-export-2026-12-29.json"))
        assertEquals("2026-12-29T10:00:00Z", state.exportedAt)
        assertEquals(document, bytes.toString(Charsets.UTF_8))
    }

    @Test
    fun exportFailureUsesDescribeFailureAndDoesNotOpenTheStream() = runTest(dispatcher) {
        val viewModel = ServerExportViewModel(
            exportData = {
                throw ApiException(500, "internal_error", "boom", "req-9")
            },
        )
        var opened = false

        viewModel.exportTo {
            opened = true
            ByteArrayOutputStream()
        }

        val state = awaitExport(viewModel) { !it.busy && it.error != null }
        assertEquals("boom", state.error)
        assertNull(state.notice)
        assertFalse(opened)
    }

    @Test
    fun emptyExportIsRejectedBeforeWriting() = runTest(dispatcher) {
        val viewModel = ServerExportViewModel(exportData = { "   \n" })
        var opened = false

        viewModel.exportTo {
            opened = true
            ByteArrayOutputStream()
        }

        val state = awaitExport(viewModel) { !it.busy && it.error != null }
        assertEquals(ServerExportViewModel.EMPTY_EXPORT, state.error)
        assertFalse(opened)
    }

    // --- JWT ----------------------------------------------------------------

    @Test
    fun currentDeviceIdIsDecodedFromTheAccessTokenPayload() {
        val token = jwt(payload = """{"sub":"user-1","did":"device-123","exp":1900000000}""")
        assertEquals("device-123", currentDeviceIdFromAccessToken(token))
    }

    @Test
    fun malformedAccessTokensYieldNull() {
        assertNull(currentDeviceIdFromAccessToken(null))
        assertNull(currentDeviceIdFromAccessToken(""))
        assertNull(currentDeviceIdFromAccessToken("not-a-jwt"))
        assertNull(currentDeviceIdFromAccessToken("only.two"))
        assertNull(currentDeviceIdFromAccessToken("a.!!!.c"))
        assertNull(currentDeviceIdFromAccessToken(jwt(payload = """{"sub":"u"}""")))
        assertNull(currentDeviceIdFromAccessToken(jwt(payload = """{"did":123}""")))
        assertNull(currentDeviceIdFromAccessToken(jwt(payload = """{"did":"   "}""")))
        assertNull(currentDeviceIdFromAccessToken(jwt(payload = "not json")))
    }

    // --- devices ------------------------------------------------------------

    @Test
    fun loadPopulatesDevicesAndIdentifiesTheCurrentOne() = runTest(dispatcher) {
        val first = device("d1", "Pixel")
        val second = device("d2", "Laptop")
        var currentReads = 0
        val viewModel = DevicesViewModel(
            devices = { listOf(first, second) },
            revoke = { fail("revoke should not be called by load") },
            currentDeviceId = {
                currentReads += 1
                "d1"
            },
            onCurrentDeviceRevoked = {},
        )

        viewModel.load()
        assertTrue(viewModel.state.value.loading)
        val state = awaitDevices(viewModel) { !it.loading }
        assertEquals(listOf("d1", "d2"), state.devices.map { it.id })
        assertNull(state.error)
        assertTrue(viewModel.isCurrent(first))
        assertFalse(viewModel.isCurrent(second))
        assertTrue(currentReads >= 2)
    }

    @Test
    fun loadFailureSetsErrorWithoutCallingTheRevokedCallback() = runTest(dispatcher) {
        var revokedCallback = 0
        val viewModel = DevicesViewModel(
            devices = { throw ApiException.offline() },
            revoke = { fail("revoke should not be called by load") },
            currentDeviceId = { "d1" },
            onCurrentDeviceRevoked = { revokedCallback += 1 },
        )

        viewModel.load()

        val state = awaitDevices(viewModel) { !it.loading && it.error != null }
        assertEquals(ApiException.offline().message, state.error)
        assertTrue(state.devices.isEmpty())
        assertEquals(0, revokedCallback)
    }

    @Test
    fun revokingCurrentDeviceInvokesCallbackAndDoesNotRefetch() = runTest(dispatcher) {
        val current = device("d1", "Pixel")
        val other = device("d2", "Laptop")
        var revokedId: String? = null
        var loads = 0
        var currentRevoked = 0
        val viewModel = DevicesViewModel(
            devices = {
                loads += 1
                listOf(current, other)
            },
            revoke = { revokedId = it },
            currentDeviceId = { "d1" },
            onCurrentDeviceRevoked = { currentRevoked += 1 },
            now = { NOW },
        )
        viewModel.load()
        awaitDevices(viewModel) { !it.loading }

        viewModel.revokeDevice(current)

        val state = awaitDevices(viewModel) { it.busyId == null && it.notice != null }
        assertEquals("d1", revokedId)
        assertEquals(1, currentRevoked)
        assertEquals(1, loads)
        assertEquals("Device revoked", state.notice)
        assertNull(state.error)
        assertEquals(NOW, state.devices.first { it.id == "d1" }.revokedAt)
    }

    @Test
    fun revokingAnotherDeviceRefreshesTheListAndShowsNotice() = runTest(dispatcher) {
        val current = device("d1", "Pixel")
        val other = device("d2", "Laptop")
        var revokedId: String? = null
        var currentRevoked = 0
        var serverRevoked = false
        val viewModel = DevicesViewModel(
            devices = {
                if (serverRevoked) {
                    listOf(current, other.copy(revokedAt = NOW))
                } else {
                    listOf(current, other)
                }
            },
            revoke = {
                revokedId = it
                serverRevoked = true
            },
            currentDeviceId = { "d1" },
            onCurrentDeviceRevoked = { currentRevoked += 1 },
            now = { NOW },
        )
        viewModel.load()
        awaitDevices(viewModel) { !it.loading }

        viewModel.revokeDevice(other)

        val state = awaitDevices(viewModel) {
            it.busyId == null &&
                it.notice == "Device revoked" &&
                it.devices.first { row -> row.id == "d2" }.revokedAt == NOW
        }
        assertEquals("d2", revokedId)
        assertEquals(0, currentRevoked)
        assertNull(state.error)
        assertFalse(viewModel.isCurrent(state.devices.first { it.id == "d2" }))
        assertTrue(viewModel.isCurrent(state.devices.first { it.id == "d1" }))
    }

    @Test
    fun revokeFailureShowsErrorAndNeverClearsTheSession() = runTest(dispatcher) {
        val current = device("d1", "Pixel")
        var currentRevoked = 0
        val viewModel = DevicesViewModel(
            devices = { listOf(current) },
            revoke = {
                throw ApiException(403, "forbidden", "device revoke failed", "req-4")
            },
            currentDeviceId = { "d1" },
            onCurrentDeviceRevoked = { currentRevoked += 1 },
        )
        viewModel.load()
        awaitDevices(viewModel) { !it.loading }

        viewModel.revokeDevice(current)

        val state = awaitDevices(viewModel) { it.busyId == null && it.error != null }
        assertEquals("device revoke failed", state.error)
        assertNull(state.notice)
        assertEquals(0, currentRevoked)
        assertNull(state.devices.single().revokedAt)
    }

    @Test
    fun refreshFailureAfterRevokeKeepsOptimisticRevokedRow() = runTest(dispatcher) {
        val current = device("d1", "Pixel")
        val other = device("d2", "Laptop")
        var loads = 0
        var currentRevoked = 0
        val viewModel = DevicesViewModel(
            devices = {
                loads += 1
                if (loads == 1) listOf(current, other) else throw ApiException.offline()
            },
            revoke = {},
            currentDeviceId = { "d1" },
            onCurrentDeviceRevoked = { currentRevoked += 1 },
            now = { NOW },
        )
        viewModel.load()
        awaitDevices(viewModel) { !it.loading }

        viewModel.revokeDevice(other)

        val state = awaitDevices(viewModel) {
            it.busyId == null && it.notice == "Device revoked"
        }
        assertEquals(2, loads)
        assertEquals(0, currentRevoked)
        assertNull(state.error)
        assertEquals(NOW, state.devices.first { it.id == "d2" }.revokedAt)
    }

    // --- helpers ------------------------------------------------------------

    private suspend fun TestScope.awaitExport(
        viewModel: ServerExportViewModel,
        predicate: (ServerExportUiState) -> Boolean,
    ): ServerExportUiState {
        val deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline) {
            advanceUntilIdle()
            val current = viewModel.state.value
            if (predicate(current)) return current
            Thread.sleep(10)
        }
        fail("Timed out waiting for ServerExportUiState; last value: ${viewModel.state.value}")
        error("unreachable")
    }

    private fun TestScope.awaitDevices(
        viewModel: DevicesViewModel,
        predicate: (DevicesUiState) -> Boolean,
    ): DevicesUiState {
        val deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline) {
            advanceUntilIdle()
            val current = viewModel.state.value
            if (predicate(current)) return current
            Thread.sleep(10)
        }
        fail("Timed out waiting for DevicesUiState; last value: ${viewModel.state.value}")
        error("unreachable")
    }

    private fun device(id: String, name: String, revokedAt: String? = null) = DeviceDto(
        id = id,
        name = name,
        platform = "android",
        createdAt = "2026-12-01T10:00:00Z",
        lastSeenAt = "2026-12-29T09:00:00Z",
        revokedAt = revokedAt,
    )

    private fun jwt(
        header: String = """{"alg":"HS256","typ":"JWT"}""",
        payload: String,
        signature: String = "signature",
    ): String {
        val encoder = Base64.getUrlEncoder().withoutPadding()
        return listOf(header, payload, signature).joinToString(".") {
            encoder.encodeToString(it.toByteArray(Charsets.UTF_8))
        }
    }

    private companion object {
        const val NOW = "2026-12-29T10:00:00Z"
    }
}
