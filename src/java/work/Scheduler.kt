package de.wagnerflo.keytender.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.time.Duration
import java.time.Instant

/**
 * All WorkManager jobs; each runs [CheckWorker] (see design.md,
 * "Background work").
 *
 * - [PERIODIC]: every check interval, without constraints, so warnings
 *   come even offline (an unreachable CA only backs off).
 * - [RETRY]: once, at the earliest backoff retry, when connected.
 *   Without it the backoff (15 min, 30 min, …) would wait for the next
 *   periodic run.
 * - [NOW]: once, on app start.
 * - `renew-<alias>`: the notification's "Retry".
 */
object Scheduler {
    const val PERIODIC = "check"
    const val RETRY = "retry"
    const val NOW = "check-now"
    /**
     * Marks retry requests, so a running retry can schedule its
     * successor.
     */
    const val TAG_RETRY = "retry"
    /** The other jobs' tags, for Logcat. */
    const val TAG_PERIODIC = "periodic"
    const val TAG_NOW = "now"
    const val TAG_RENEW = "renew"
    val TAGS = setOf(TAG_PERIODIC, TAG_RETRY, TAG_NOW, TAG_RENEW)

    val UNIQUE_NAMES = listOf(PERIODIC, RETRY, NOW)

    /** UPDATE keeps the schedule if the interval did not change. */
    fun schedulePeriodic(context: Context, intervalHours: Int) {
        val interval = Duration.ofHours(intervalHours.toLong())
        val request = PeriodicWorkRequestBuilder<CheckWorker>(interval)
            .addTag(TAG_PERIODIC)
            .build()
        wm(context).enqueueUniquePeriodicWork(
            PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    fun checkNow(context: Context) {
        val request = OneTimeWorkRequestBuilder<CheckWorker>()
            .addTag(TAG_NOW)
            .build()
        wm(context)
            .enqueueUniqueWork(NOW, ExistingWorkPolicy.KEEP, request)
    }

    fun renewNow(context: Context, alias: String) {
        val request = OneTimeWorkRequestBuilder<CheckWorker>()
            .setInputData(workDataOf(CheckWorker.KEY_RENEW to alias))
            .addTag(TAG_RENEW)
            .build()
        wm(context).enqueueUniqueWork(
            "renew-$alias", ExistingWorkPolicy.KEEP, request)
    }

    /**
     * Schedules the next backoff retry, or cancels it if [delay] is
     * null. [fromRetry]: called by the retry job itself; REPLACE would
     * cancel it, so its successor is appended instead (nothing else is
     * pending then).
     */
    fun scheduleRetry(
        context: Context,
        delay: Duration?,
        fromRetry: Boolean,
    ) {
        val wm = wm(context)
        if (delay == null) {
            if (!fromRetry)
                wm.cancelUniqueWork(RETRY)
            return
        }
        val request = OneTimeWorkRequestBuilder<CheckWorker>()
            .setInitialDelay(delay)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build(),
            )
            .addTag(TAG_RETRY)
            .build()
        val policy =
            if (fromRetry) ExistingWorkPolicy.APPEND_OR_REPLACE
            else ExistingWorkPolicy.REPLACE
        wm.enqueueUniqueWork(RETRY, policy, request)
    }

    private fun wm(context: Context) = WorkManager.getInstance(context)
}

/**
 * Delay until [nextAttempt]; zero if it has passed, null if there is
 * none. Also used in tests.
 */
fun retryDelay(nextAttempt: Instant?, now: Instant): Duration? =
    nextAttempt?.let { maxOf(Duration.between(now, it), Duration.ZERO) }
