package de.wagnerflo.keytender.work

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Duration
import java.time.Instant

class RetryDelayTest {
    private val now = Instant.parse("2026-11-15T12:00:00Z")

    @Test
    fun delays() {
        assertNull(retryDelay(null, now))
        val later = now.plus(Duration.ofMinutes(15))
        assertEquals(Duration.ofMinutes(15), retryDelay(later, now))
        assertEquals(
            Duration.ZERO,
            retryDelay(now.minusSeconds(5), now),
        )
    }
}
