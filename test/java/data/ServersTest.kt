package de.wagnerflo.keytender.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class ServersTest {
    private val t1 = Instant.parse("2026-11-01T10:00:00Z")
    private val t2 = Instant.parse("2026-11-02T10:00:00Z")
    private val ha = "io.homeassistant.companion.android"
    private val browser = "app.vanadium.browser"

    private fun server(
        host: String,
        apps: List<String>,
        used: Instant?,
    ) = KnownServer(host, 443, apps, used)

    @Test
    fun `record adds servers and their apps, not anchors`() {
        val anchor = entry(
            packageName = "de.wagnerflo.keytender",
            host = "ha-client.keytender.internal",
        )
        val entries =
            listOf(entry(), entry(packageName = browser), anchor)
        val servers = Servers.record(emptyList(), entries, t1)
        assertEquals(
            listOf(server("ha.example.org", listOf(ha, browser), t1)),
            servers,
        )
    }

    @Test
    fun `record keeps removed servers and puts the latest first`() {
        val oldEntry = entry(host = "old.example.org")
        val old = Servers.record(emptyList(), listOf(oldEntry), t1)
        val servers = Servers.record(old, listOf(entry()), t2)
        assertEquals(
            listOf("ha.example.org:443", "old.example.org:443"),
            servers.map { it.hostPort },
        )
    }

    @Test
    fun `record drops the least recently used beyond the limit`() {
        val many = (1..Servers.MAX).map {
            KnownServer("h$it.example.org", 443, lastUsed = t1)
        }
        val servers = Servers.record(many, listOf(entry()), t2)
        assertEquals(Servers.MAX, servers.size)
        assertEquals("ha.example.org:443", servers.first().hostPort)
    }

    @Test
    fun `known includes the policy's servers without touching the times`() {
        val config = Config(
            policy = listOf(
                entry(),
                entry(packageName = browser, host = "new.example.org"),
            ),
            servers = listOf(server("ha.example.org", listOf(ha), t1)),
        )
        assertEquals(
            listOf(
                server("ha.example.org", listOf(ha), t1),
                server("new.example.org", listOf(browser), null),
            ),
            Servers.known(config),
        )
    }

    @Test
    fun `suggest filters by the input and puts the app's servers first`() {
        val servers = listOf(
            KnownServer("ha.example.org", 443, listOf(ha), t1),
            KnownServer("wiki.example.org", 8443, listOf(browser), t2),
            KnownServer("other.net", 443, listOf(browser), t2),
        )
        fun suggest(app: String?, input: String) =
            Servers.suggest(servers, app, input).map { it.hostPort }
        assertEquals(
            listOf(
                "ha.example.org:443",
                "wiki.example.org:8443",
                "other.net:443",
            ),
            suggest(ha, ""),
        )
        assertEquals(
            listOf("wiki.example.org:8443", "ha.example.org:443"),
            suggest(browser, "EXAMPLE"),
        )
        assertEquals(
            listOf("wiki.example.org:8443"),
            suggest(null, ":84"),
        )
        // A complete match needs no suggestion.
        assertEquals(emptyList<String>(), suggest(ha, "other.net:443"))
    }

    @Test
    fun `unsaved servers count as the most recent`() {
        val servers = listOf(
            KnownServer("ha.example.org", 443, listOf(ha), t2),
            KnownServer("old.example.org", 443, listOf(ha), t1),
        )
        val unsaved = listOf(
            KnownServer("new.example.org", 443, listOf(browser)),
            KnownServer("ha.example.org", 443, listOf(browser)),
        )
        val merged = Servers.withUnsaved(servers, unsaved)
        assertEquals(
            listOf(
                "new.example.org:443",
                "ha.example.org:443",
                "old.example.org:443",
            ),
            Servers.suggest(merged, "org.example.other", "")
                .map { it.hostPort },
        )
        val haServer =
            merged.single { it.hostPort == "ha.example.org:443" }
        assertEquals(listOf(browser, ha), haServer.packageNames)
    }

    @Test
    fun `servers in the policy cannot be forgotten`() {
        val policy = listOf(entry())
        val used = KnownServer("ha.example.org", 443)
        val unused = KnownServer("old.example.org", 443)
        assertTrue(Servers.inPolicy(used, policy))
        assertFalse(Servers.inPolicy(unused, policy))
    }
}
