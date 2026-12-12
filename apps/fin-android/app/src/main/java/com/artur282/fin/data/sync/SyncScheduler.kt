package com.artur282.fin.data.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

/**
 * Enqueues the two sync schedules from S4:
 * - a unique periodic run every six hours, kept across app restarts;
 * - a unique one-time run on login and on app start.
 *
 * Both require a connected network and use exponential backoff. A manual sync
 * calls the engine directly so the screen can show the result immediately.
 */
class SyncScheduler(context: Context) {

    private val appContext = context.applicationContext

    fun onAppStart() {
        schedulePeriodic()
        enqueueOneTime()
    }

    fun onSignedIn() = onAppStart()

    fun syncNow() = enqueueOneTime()

    /** Called on sign-out: background sync must not run without a session. */
    fun cancelAll() {
        WorkManager.getInstance(appContext).cancelUniqueWork(ONE_TIME_WORK)
        WorkManager.getInstance(appContext).cancelUniqueWork(PERIODIC_WORK)
    }

    private fun schedulePeriodic() {
        val request = PeriodicWorkRequestBuilder<SyncWorker>(PERIOD_HOURS, TimeUnit.HOURS)
            .setConstraints(networkConstraints())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(appContext).enqueueUniquePeriodicWork(
            PERIODIC_WORK,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }

    private fun enqueueOneTime() {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(networkConstraints())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(appContext).enqueueUniqueWork(
            ONE_TIME_WORK,
            ExistingWorkPolicy.KEEP,
            request,
        )
    }

    private fun networkConstraints(): Constraints =
        Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    companion object {
        const val PERIODIC_WORK = "fin-sync-periodic"
        const val ONE_TIME_WORK = "fin-sync-now"
        const val PERIOD_HOURS = 6L
    }
}
