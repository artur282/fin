package com.artur282.fin.data.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The sync error survives a restart because it lives in sync_state, not the ViewModel. */
@RunWith(AndroidJUnit4::class)
class SyncErrorPersistenceTest {

    private lateinit var db: FinDatabase
    private lateinit var store: LocalStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, FinDatabase::class.java).build()
        store = LocalStore(db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun storesTheFailureAndClearsItOnTheNextSuccess() = runBlocking {
        store.setLastSyncError("No network")

        assertEquals("No network", store.observeSyncState().first()?.lastError)

        store.setLastSyncError(null)

        assertNull(store.observeSyncState().first()?.lastError)
    }
}
