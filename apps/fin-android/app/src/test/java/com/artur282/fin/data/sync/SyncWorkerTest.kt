package com.artur282.fin.data.sync

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.TestListenableWorkerBuilder
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class SyncWorkerTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun successFinishesTheWork() = runTest {
        assertTrue(run(SyncResult.Success()) is ListenableWorker.Result.Success)
    }

    @Test
    fun offlineAsksForARetry() = runTest {
        assertTrue(run(SyncResult.Offline("no network")) is ListenableWorker.Result.Retry)
    }

    @Test
    fun failureStopsWithoutRetry() = runTest {
        assertTrue(run(SyncResult.Failed("boom")) is ListenableWorker.Result.Failure)
    }

    private suspend fun run(result: SyncResult): ListenableWorker.Result {
        val worker = TestListenableWorkerBuilder<SyncWorker>(context)
            .setWorkerFactory(FakeWorkerFactory(Runner(result)))
            .build()
        return worker.doWork()
    }

    private class Runner(private val result: SyncResult) : SyncRunner {
        override suspend fun sync(): SyncResult = result
    }

    private class FakeWorkerFactory(private val runner: SyncRunner) : WorkerFactory() {
        override fun createWorker(
            appContext: Context,
            workerClassName: String,
            workerParameters: WorkerParameters,
        ): ListenableWorker? =
            if (workerClassName == SyncWorker::class.java.name) {
                SyncWorker(appContext, workerParameters, runner)
            } else {
                null
            }
    }
}
