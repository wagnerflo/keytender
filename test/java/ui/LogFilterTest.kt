package de.wagnerflo.keytender.ui

import de.wagnerflo.keytender.data.LogEvent
import de.wagnerflo.keytender.data.LogEventType
import de.wagnerflo.keytender.ui.log.filterLog
import de.wagnerflo.keytender.ui.log.logText
import de.wagnerflo.keytender.ui.log.loggedAliases
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant

class LogFilterTest {
    private val t = Instant.parse("2026-11-20T12:00:00Z")
    private val events = listOf(
        LogEvent(t, LogEventType.ENROLLED, "phone", "serial 1"),
        LogEvent(t.plusSeconds(1), LogEventType.ROLE_LOST),
        LogEvent(
            t.plusSeconds(2), LogEventType.ERROR, "laptop", "away"),
        LogEvent(
            t.plusSeconds(3), LogEventType.ERROR, "phone", "refused"),
    )

    @Test
    fun `newest first, by profile and errors`() {
        assertEquals(events.reversed(), filterLog(events, null, false))
        fun filter(alias: String?, errorsOnly: Boolean) =
            filterLog(events, alias, errorsOnly)
        assertEquals(
            listOf(events[3], events[0]),
            filter("phone", false),
        )
        assertEquals(listOf(events[3], events[2]), filter(null, true))
        assertEquals(listOf(events[3]), filter("phone", true))
    }

    @Test
    fun `aliases for the chips`() {
        assertEquals(listOf("laptop", "phone"), loggedAliases(events))
    }

    @Test
    fun `shared text, one line per event`() {
        assertEquals(
            "T  ENROLLED  phone  serial 1\nT  ROLE_LOST",
            logText(events.take(2)) { "T" },
        )
    }
}
