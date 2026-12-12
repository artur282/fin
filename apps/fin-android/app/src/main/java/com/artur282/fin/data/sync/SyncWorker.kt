package com.artur282.fin.data.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.artur282.fin.FinApp

/**
 * Runs one sync. WorkManager supplies the network constraint at enqueue time;
 * a transient failure returns retry so the configured backoff applies, while a
 * non-retryable failure stops this run without touching local state.
 */
class SyncWorker @JvmOverloads constructor(
    context: Context,
    params: WorkerParameters,
    private val runner: SyncRunner? = null,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val container = (applicationContext as? FinApp)?.container
        val syncRunner = runner ?: container?.syncEngine ?: return Result.failure()
        val result = syncRunner.sync()
        // Persist the outcome next to the cursor so Settings can show the last
        // failure after a restart; a success clears it.
        container?.localStore?.setLastSyncError(
            when (result) {
                is SyncResult.Success -> null
                is SyncResult.Offline -> result.message
                is SyncResult.Failed -> result.message
            },
        )
        return when (result) {
            is SyncResult.Success -> Result.success()
            is SyncResult.Offline -> Result.retry()
            is SyncResult.Failed -> Result.failure()
        }
    }
}
