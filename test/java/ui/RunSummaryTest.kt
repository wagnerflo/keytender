package de.wagnerflo.keytender.ui

import de.wagnerflo.keytender.data.WorkerRun
import de.wagnerflo.keytender.ui.settings.RunSummary
import de.wagnerflo.keytender.ui.settings.summarizeRuns
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Duration
import java.time.Instant

class RunSummaryTest {
    private val t0 = Instant.parse("2026-11-20T00:00:00Z")
    private fun at(hours: Long) = t0.plus(Duration.ofHours(hours))
    private fun run(hours: Long) = WorkerRun(at(hours), "periodic")

    @Test
    fun `no runs`() {
        assertEquals(
            RunSummary(0, null, null, null),
            summarizeRuns(emptyList(), t0),
        )
    }

    @Test
    fun `longest gap between runs`() {
        val runs = listOf(run(0), run(6), run(28), run(34))
        val s = summarizeRuns(runs, at(35))
        assertEquals(4, s.count)
        assertEquals(t0, s.since)
        assertEquals(run(34).at, s.last)
        assertEquals(Duration.ofHours(22), s.longestGap)
    }

    @Test
    fun `time since the last run counts when it is longer`() {
        val s = summarizeRuns(listOf(run(0), run(6)), at(36))
        assertEquals(Duration.ofHours(30), s.longestGap)
    }
}
