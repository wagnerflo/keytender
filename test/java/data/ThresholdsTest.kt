package de.wagnerflo.keytender.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant

class ThresholdsTest {
    private val issued = Instant.parse("2026-11-01T00:00:00Z")
    private val expires = issued.plus(Duration.ofDays(30))
    private val status =
        CertStatus(notBefore = issued, notAfter = expires)

    private fun daysBeforeExpiry(days: Long) =
        expires.minus(Duration.ofDays(days))

    private fun assess(s: CertStatus, at: Instant) =
        Thresholds.assess(profile(), s, at)

    @Test
    fun `no certificate`() {
        val a = Thresholds.assess(profile(), null, issued)
        assertEquals(CertHealth.NO_CERTIFICATE, a.health)
        assertFalse(a.renewalDue)
        assertNull(a.remaining)
    }

    @Test
    fun `fresh certificate is valid`() {
        val a = Thresholds.assess(profile(), status, issued)
        assertEquals(CertHealth.VALID, a.health)
        assertFalse(a.renewalDue)
        assertFalse(a.warn)
        assertEquals(Duration.ofDays(30), a.remaining)
        assertEquals(Duration.ofDays(30), a.lifetime)
    }

    @Test
    fun `renewal due exactly at the threshold, not before`() {
        val before = daysBeforeExpiry(20).minusSeconds(1)
        assertFalse(assess(status, before).renewalDue)
        val a = assess(status, daysBeforeExpiry(20))
        assertTrue(a.renewalDue)
        assertEquals(CertHealth.RENEWAL_DUE, a.health)
        assertFalse(a.warn)
    }

    @Test
    fun `warning at the warn threshold`() {
        val before = daysBeforeExpiry(7).minusSeconds(1)
        assertFalse(assess(status, before).warn)
        val a = assess(status, daysBeforeExpiry(7))
        assertTrue(a.warn)
        assertTrue(a.renewalDue)
    }

    @Test
    fun `error wins over renewal due`() {
        val error = ErrorInfo(issued, "CA not reachable")
        val failing = status.copy(lastError = error)
        assertEquals(
            CertHealth.ERROR,
            assess(failing, daysBeforeExpiry(10)).health,
        )
    }

    @Test
    fun `expired certificate is still renewal due`() {
        for (now in listOf(expires, expires.plusSeconds(3600))) {
            val a = Thresholds.assess(profile(), status, now)
            assertEquals(CertHealth.EXPIRED, a.health)
            assertTrue(a.renewalDue)
            assertFalse(a.warn)
            assertEquals(Duration.ZERO, a.remaining)
        }
    }

    @Test
    fun `expired and refused by the CA is no longer due`() {
        val refused = status.copy(needsToken = true)
        val a = assess(refused, expires.plusSeconds(1))
        assertEquals(CertHealth.EXPIRED, a.health)
        assertFalse(a.renewalDue)
    }

    @Test
    fun `expired wins over error`() {
        val error = ErrorInfo(expires, "renewal refused")
        val failing = status.copy(lastError = error)
        assertEquals(
            CertHealth.EXPIRED,
            assess(failing, expires.plusSeconds(1)).health,
        )
    }

    @Test
    fun `threshold is capped at two thirds of a short lifetime`() {
        // CA issues 24 h certificates, profile says renew from 20 days.
        val day = Duration.ofHours(24)
        val short =
            CertStatus(notBefore = issued, notAfter = issued.plus(day))
        assertEquals(
            Duration.ofHours(16),
            Thresholds.renewThreshold(profile(), day),
        )
        assertFalse(assess(short, issued).renewalDue)
        val later = issued.plus(Duration.ofHours(8))
        assertTrue(assess(short, later).renewalDue)
    }

    @Test
    fun `short lifetime warns after renewal starts, before expiry`() {
        // 9 days: longer than the 7 warning days, but renewal only
        // starts 6 days before expiry.
        for (hours in listOf(1L, 24L, 9 * 24L)) {
            val lifetime = Duration.ofHours(hours)
            val end = issued.plus(lifetime)
            val short = CertStatus(notBefore = issued, notAfter = end)
            val renew = Thresholds.renewThreshold(profile(), lifetime)

            assertFalse("$hours h, fresh", assess(short, issued).warn)
            val due = assess(short, end.minus(renew))
            assertTrue("$hours h, due", due.renewalDue)
            assertFalse("$hours h, due", due.warn)
            val last = assess(short, end.minusSeconds(60))
            assertTrue("$hours h, last minute", last.warn)
        }
    }

    @Test
    fun `threshold not capped for the example setup`() {
        val lifetime = Duration.ofDays(30)
        assertEquals(
            Duration.ofDays(20),
            Thresholds.renewThreshold(profile(), lifetime),
        )
        assertEquals(
            Duration.ofDays(7),
            Thresholds.warnThreshold(profile(), lifetime),
        )
    }

    @Test
    fun `warn threshold shrinks with the renew threshold`() =
        assertEquals(
            Duration.ofHours(5).plusMinutes(36),
            Thresholds.warnThreshold(profile(), Duration.ofHours(24)),
        )

    @Test
    fun `unknown notBefore uses the configured threshold`() {
        assertEquals(
            Duration.ofDays(20),
            Thresholds.renewThreshold(profile(), null),
        )
    }
}
