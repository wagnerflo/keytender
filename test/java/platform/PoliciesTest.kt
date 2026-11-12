package de.wagnerflo.keytender.platform

import de.wagnerflo.keytender.data.PolicyEntry
import de.wagnerflo.keytender.data.entry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PoliciesTest {
    @Test
    fun `uri string is authority only`() {
        assertEquals(
            "//ha.example.org:443",
            Policies.uriString(entry()),
        )
    }

    @Test
    fun `uri string round trip`() {
        assertEquals(
            "ha.example.org" to 443,
            Policies.parseUriString("//ha.example.org:443"),
        )
    }

    @Test
    fun `uri string as Android returns it, colon encoded`() {
        assertEquals(
            "hass.wagner-flo.de" to 443,
            Policies.parseUriString("//hass.wagner-flo.de%3A443"),
        )
        assertEquals(
            "ha.example.org" to 8123,
            Policies.parseUriString("//ha.example.org%3a8123"),
        )
    }

    @Test
    fun `uri strings that KeyChain never matches are rejected`() {
        val bads = listOf(
            "https://ha.example.org:443",
            "ha.example.org:443",
            "//ha.example.org",
            "//:443",
            "//ha.example.org:0",
        )
        for (bad in bads) {
            assertNull(bad, Policies.parseUriString(bad))
        }
    }

    @Test
    fun `host port input`() {
        assertEquals(
            "ha.example.org" to 443,
            Policies.parseHostPort("ha.example.org:443"),
        )
        assertEquals(
            "ha.example.org" to 8123,
            Policies.parseHostPort(
                " https://HA.example.org:8123/lovelace "),
        )
        assertEquals(
            "192.168.1.10" to 443,
            Policies.parseHostPort("192.168.1.10:443"),
        )
        val bads = listOf(
            "ha.example.org",
            "ha.example.org:",
            "ha.example.org:https",
            ":443",
            "ha example.org:443",
            "ha.example.org:65536",
        )
        for (bad in bads) {
            assertNull(bad, Policies.parseHostPort(bad))
        }
    }

    @Test
    fun `mappings to entries, sorted`() {
        val uris = mapOf("//ha.example.org%3A443" to "ha-client")
        val mappings = mapOf(
            "io.homeassistant.companion.android" to uris,
            "app.vanadium.browser" to uris,
        )
        assertEquals(
            listOf(
                entry(packageName = "app.vanadium.browser"),
                entry(
                    packageName = "io.homeassistant.companion.android"),
            ),
            Policies.fromMappings(mappings),
        )
    }

    @Test
    fun `a policy with an unreadable uri is not read at all`() {
        val mappings = mapOf(
            "app.vanadium.browser" to mapOf(
                "//ha.example.org%3A443" to "ha-client",
                "https://broken:443" to "ha-client",
            ),
        )
        assertNull(Policies.fromMappings(mappings))
    }

    @Test
    fun `anchors for aliases without app entries`() {
        val own = "de.wagnerflo.keytender"
        assertEquals(
            PolicyEntry(own, "nas.keytender.internal", 443, "nas"),
            Policies.anchor("nas", own),
        )
        assertEquals(
            listOf(entry(), Policies.anchor("nas", own)),
            Policies.forRequest(
                listOf(entry()), setOf("ha-client", "nas"), own),
        )
        assertEquals(
            emptyList<PolicyEntry>(),
            Policies.forRequest(emptyList(), emptySet(), own),
        )
    }

    @Test
    fun `anchors are hidden when read back but count as aliases in the policy`() {
        val own = "de.wagnerflo.keytender"
        val mappings = mapOf(
            own to mapOf("//nas.keytender.internal:443" to "nas"),
            "io.homeassistant.companion.android" to
                mapOf("//ha.example.org:443" to "ha-client"),
        )
        assertEquals(listOf(entry()), Policies.fromMappings(mappings))
        assertEquals(
            setOf("nas", "ha-client"),
            Policies.aliasesInMappings(mappings),
        )
    }

    @Test
    fun `anchor hosts`() {
        assertTrue(Policies.isAnchorHost("nas.keytender.internal"))
        assertTrue(Policies.isAnchorHost("keytender.internal"))
        assertFalse(
            Policies.isAnchorHost("keytender.internal.example.org"))
        assertFalse(Policies.isAnchorHost("notkeytender.internal"))
    }
}
