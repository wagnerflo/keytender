package de.wagnerflo.keytender.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AliasesTest {
    private fun alias(cn: String, taken: Set<String> = emptySet()) =
        aliasFromCommonName(cn, taken)

    @Test
    fun `simple names get only the prefix`() {
        assertEquals("keytender-phone", alias("phone"))
        assertEquals("keytender-ha-client", alias("ha-client"))
    }

    @Test
    fun `other characters become dashes`() {
        assertEquals("keytender-flo-s-phone", alias("Flo's Phone"))
        assertEquals(
            "keytender-phone-home-arpa", alias("phone.home.arpa"))
        assertEquals("keytender-m-x", alias("Mäx"))
        assertEquals("keytender-a-b", alias("--a__b--"))
    }

    @Test
    fun `nothing usable falls back`() =
        assertEquals("keytender-cert", alias("äöü"))

    @Test
    fun `taken aliases get a number`() {
        val first = alias("phone")
        val second = alias("phone", setOf(first))
        assertEquals("keytender-phone-2", second)
        assertEquals(
            "keytender-phone-3", alias("phone", setOf(first, second)))
    }

    @Test
    fun `length is capped, also with a number`() {
        val long = alias("x".repeat(100))
        assertEquals(63, long.length)
        val numbered = alias("x".repeat(100), setOf(long))
        assertEquals(63, numbered.length)
        assertTrue(numbered.endsWith("-2"))
    }

    @Test
    fun `the user sees the alias without the prefix`() {
        assertEquals("phone", displayAlias(alias("phone")))
        assertEquals(
            "phone-2",
            displayAlias(alias("phone", setOf(alias("phone")))),
        )
    }

    @Test
    fun `derived aliases are valid`() {
        val names = listOf(
            "phone", "Flo's Phone", "äöü", "x".repeat(100), "a-", "-")
        for (cn in names) {
            val p = profile(alias = alias(cn))
            assertEquals(
                cn, emptyList<Problem>(), Validation.profile(p))
        }
    }
}
