package de.wagnerflo.keytender.core

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Duration

class BackoffTest {
    private val cap = Duration.ofHours(6)

    @Test
    fun `doubles from 15 minutes up to the cap`() {
        assertEquals(Duration.ofMinutes(15), backoffDelay(1, cap))
        assertEquals(Duration.ofMinutes(30), backoffDelay(2, cap))
        assertEquals(Duration.ofHours(1), backoffDelay(3, cap))
        assertEquals(Duration.ofHours(4), backoffDelay(5, cap))
        assertEquals(cap, backoffDelay(6, cap))
        assertEquals(cap, backoffDelay(1000, cap))
    }

    @Test
    fun `cap below the first delay wins`() =
        assertEquals(
            Duration.ofMinutes(5),
            backoffDelay(1, Duration.ofMinutes(5)),
        )
}
