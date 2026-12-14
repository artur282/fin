package com.artur282.fin.ui.settings

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.artur282.fin.data.auth.LocalProfile
import com.artur282.fin.data.db.FinDatabase
import com.artur282.fin.data.db.LocalStore
import com.artur282.fin.data.local.BackupCounts
import com.artur282.fin.data.local.LocalBackupRepository
import com.artur282.fin.data.local.LocalSeedRepository
import com.artur282.fin.data.local.summary
import com.artur282.fin.testing.FakeProfileStore
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** S1/S6: the Settings backup card optional passphrase and typed errors. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class BackupViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private lateinit var db: FinDatabase
    private lateinit var store: LocalStore
    private lateinit var viewModel: BackupViewModel
    private var ids = 0

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, FinDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        store = LocalStore(db)
        val profiles = FakeProfileStore(local = LocalProfile(DEVICE_PROFILE, "EUR"))
        viewModel = BackupViewModel(
            LocalBackupRepository(
                store = store,
                profiles = profiles,
                appVersion = "0.1.3",
                now = { Instant.parse("2026-12-14T10:00:00Z") },
                nowMillis = { 1_000L },
                newMutationId = { UUID(3, 1_000_000L + ids++).toString() },
            ),
        )
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    @Test
    fun exportWithAPassphraseEncryptsAndWrongPassphraseIsTyped() = runTest(dispatcher) {
        seed()
        val bytes = ByteArrayOutputStream()

        viewModel.export(passphrase = "secret") { bytes }

        val exported = awaitState { !it.busy && it.notice != null }
        val notice = exported.notice!!
        assertTrue(notice, notice.contains("encrypted"))
        assertTrue(notice, notice.contains("passphrase"))
        val document = bytes.toString(Charsets.UTF_8)
        val root = Json.parseToJsonElement(document).jsonObject
        assertEquals("2", root.getValue("schema_version").jsonPrimitive.content)
        assertFalse(document.contains("\"accounts\""))

        viewModel.inspect("wrong") { ByteArrayInputStream(document.toByteArray()) }
        val refused = awaitState { !it.busy && it.error != null }
        assertTrue(refused.error!!.contains("passphrase", ignoreCase = true))
        assertNull(refused.preview)

        viewModel.dismissMessages()
        viewModel.inspect("secret") { ByteArrayInputStream(document.toByteArray()) }
        val preview = awaitState { !it.busy && it.preview != null }.preview!!
        assertTrue(preview.encrypted)
        assertEquals(8, preview.counts.total)

        viewModel.restore()
        val restored = awaitState { !it.busy && it.notice != null && it.preview == null }
        assertTrue(restored.notice!!.contains("Ledger restored"))
    }

    @Test
    fun exportWithoutAPassphraseKeepsTheV1PlaintextWarningAndPreview() = runTest(dispatcher) {
        seed()
        val bytes = ByteArrayOutputStream()

        viewModel.export { bytes }

        val exported = awaitState { !it.busy && it.notice != null }
        assertEquals(
            "Backup written: ${BackupCounts(1, 7).summary()}. " +
                "The file is plaintext; keep it somewhere safe.",
            exported.notice,
        )
        val document = bytes.toString(Charsets.UTF_8)
        val root = Json.parseToJsonElement(document).jsonObject
        assertEquals("1", root.getValue("schema_version").jsonPrimitive.content)

        viewModel.dismissMessages()
        viewModel.inspect { ByteArrayInputStream(document.toByteArray()) }
        val preview = awaitState { !it.busy && it.preview != null }.preview!!
        assertFalse(preview.encrypted)
    }

    private suspend fun seed() {
        LocalSeedRepository(
            store,
            now = { "2026-01-01T00:00:00Z" },
            nowMillis = { 1_000L },
            newId = { UUID(1, 100L + ids++).toString() },
        ).seedIfEmpty("EUR")
    }

    private suspend fun TestScope.awaitState(
        predicate: (BackupUiState) -> Boolean,
    ): BackupUiState {
        val deadline = System.currentTimeMillis() + 30_000
        while (System.currentTimeMillis() < deadline) {
            advanceUntilIdle()
            val current = viewModel.state.value
            if (predicate(current)) return current
            Thread.sleep(10)
        }
        fail("Timed out waiting for BackupUiState; last value: ${viewModel.state.value}")
        error("unreachable")
    }

    private companion object {
        const val DEVICE_PROFILE = "0d0d0d0d-1111-4a4a-8a8a-0000000000d1"
    }
}
