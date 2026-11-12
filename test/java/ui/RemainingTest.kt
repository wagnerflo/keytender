package de.wagnerflo.keytender.ui

import de.wagnerflo.keytender.ui.common.Remaining
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Duration

class RemainingTest {
    @Test
    fun `unit follows the lifetime`() {
        assertEquals(
            Remaining(18, 30, Remaining.Unit.DAYS, 0.6f),
            Remaining.of(Duration.ofDays(18), Duration.ofDays(30)),
        )
        val hours =
            Remaining.of(Duration.ofMinutes(90), Duration.ofHours(2))!!
        assertEquals(Remaining.Unit.HOURS, hours.unit)
        assertEquals(1L to 2L, hours.left to hours.total)
        val minutes =
            Remaining.of(Duration.ofMinutes(3), Duration.ofMinutes(5))!!
        assertEquals(Remaining.Unit.MINUTES, minutes.unit)
        assertEquals(3L to 5L, minutes.left to minutes.total)
    }

    @Test
    fun `expired and unknown`() {
        val expired =
            Remaining.of(Duration.ofDays(-1), Duration.ofDays(30))!!
        assertEquals(0f, expired.fraction)
        assertEquals(0L, expired.left)
        assertNull(Remaining.of(null, Duration.ofDays(30)))
        assertNull(Remaining.of(Duration.ofDays(1), null))
    }
}
