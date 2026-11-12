package de.wagnerflo.keytender.ui

import de.wagnerflo.keytender.data.CertHealth
import de.wagnerflo.keytender.data.CertStatus
import de.wagnerflo.keytender.data.profile
import de.wagnerflo.keytender.ui.common.Remaining
import de.wagnerflo.keytender.ui.overview.profileCards
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.Instant

class ProfileCardsTest {
    private val now = Instant.parse("2026-11-20T12:00:00Z")

    @Test
    fun `cards in profile order with status and remaining time`() {
        val issued = now.minus(Duration.ofDays(12))
        val statuses = mapOf(
            "ha-client" to CertStatus(
                serial = "1",
                notBefore = issued,
                notAfter = issued.plus(Duration.ofDays(30)),
            ),
            "laptop" to CertStatus(needsToken = true),
        )
        val profiles = listOf(
            profile("ha-client", renewBeforeDays = 15),
            profile("laptop"),
            profile("new"),
        )
        val cards = profileCards(profiles, statuses, now)

        assertEquals(
            listOf("ha-client", "laptop", "new"),
            cards.map { it.alias },
        )
        assertEquals(CertHealth.VALID, cards[0].assessment.health)
        assertEquals(Remaining.Unit.DAYS, cards[0].remaining!!.unit)
        assertEquals(18L, cards[0].remaining!!.left)
        assertTrue(cards[1].needsToken)
        assertEquals(
            CertHealth.NO_CERTIFICATE,
            cards[2].assessment.health,
        )
        assertNull(cards[2].remaining)
    }
}
