package de.wagnerflo.keytender.work

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import de.wagnerflo.keytender.KeyTenderApp
import java.time.Instant

/**
 * Every scheduled job: optionally "Renew now" for one profile, then the
 * core's check, the next backoff retry and the notifications. Always
 * succeeds: retries are the core's backoff, not WorkManager's.
 */
class CheckWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as KeyTenderApp
        // Routine checks stay out of the app's log; Logcat shows that
        // the jobs run.
        val job = tags.firstOrNull { it in Scheduler.TAGS } ?: "unknown"
        Log.i(TAG, "Running $job (attempt $runAttemptCount)")
        app.repository.recordWorkerRun(job)
        inputData.getString(KEY_RENEW)?.let { alias ->
            // The profile may have been deleted since the notification
            // was shown.
            val profiles = app.repository.currentConfig().profiles
            if (profiles.any { it.alias == alias })
                app.core.renew(alias)
        }
        val result = app.core.check()
        Scheduler.scheduleRetry(
            applicationContext,
            retryDelay(result.nextAttempt, Instant.now()),
            fromRetry = Scheduler.TAG_RETRY in tags,
        )
        app.notifier.update(result, app.repository)
        val renewed = result.profiles.count { it.renewed }
        Log.i(
            TAG,
            "Done: role lost ${result.roleLost}, renewed $renewed, " +
                "next retry ${result.nextAttempt}",
        )
        return Result.success()
    }

    companion object {
        /** Input: alias to renew before the check. */
        const val KEY_RENEW = "renew"
        private const val TAG = "KeyTenderWorker"
    }
}
