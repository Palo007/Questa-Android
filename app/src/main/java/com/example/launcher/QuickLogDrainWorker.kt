package com.example.launcher

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.QuestaApplication
import com.example.data.TapResult
import com.example.data.clock.StartupBarrier
import kotlinx.coroutines.delay

/**
 * A launcher tap made before the day has started is GATED: it says "logged", but it is only queued.
 * This worker keeps the process alive until the gate opens and applies it, so it counts for the day of
 * the tap, not only (unscored) when the app is opened days later. The queue scores each tap once.
 */
class QuickLogDrainWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? QuestaApplication ?: return Result.success()
        StartupBarrier.awaitOutcome()
        return when {
            drainUntilOpen({ QuickLogRuntime.drain(app) }) -> Result.success()
            runAttemptCount < MAX_RETRIES -> Result.retry()
            else -> Result.success() // The tap stays queued.
        }
    }

    internal companion object {
        private const val MAX_RETRIES = 3

        /** Drains until no tap is GATED any more; false when the gate stayed closed (longer than BootGate's own limit). */
        suspend fun drainUntilOpen(drain: suspend () -> List<TapResult>, tries: Int = 40, pauseMs: Long = 1_000L): Boolean {
            repeat(tries) {
                if (TapResult.GATED !in drain()) return true
                delay(pauseMs)
            }
            return false
        }
    }
}
