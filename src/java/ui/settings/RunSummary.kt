package de.wagnerflo.keytender.ui.settings

import de.wagnerflo.keytender.data.WorkerRun
import java.time.Duration
import java.time.Instant

/**
 * The recorded background runs at a glance: do Doze and standby buckets
 * let them run?
 */
data class RunSummary(
    val count: Int,
    val since: Instant?,
    val last: Instant?,
    /**
     * Between two runs, or from the last run until now if that is
     * longer.
     */
    val longestGap: Duration?,
)

fun summarizeRuns(runs: List<WorkerRun>, now: Instant): RunSummary {
    if (runs.isEmpty())
        return RunSummary(0, null, null, null)
    val times = runs.map { it.at }.sorted()
    val gaps = times.zipWithNext { a, b -> Duration.between(a, b) } +
        Duration.between(times.last(), now)
    return RunSummary(
        runs.size, times.first(), times.last(), gaps.max())
}
