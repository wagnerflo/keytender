package de.wagnerflo.keytender.ca

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger
import java.security.Signature
import java.time.Duration
import java.time.Instant
import java.util.Base64

class RenewTokenTest {
    private val ca = TestCa()
    private val keys = TestCa.ecKeyPair()
    private val now = Instant.parse("2026-11-15T12:00:00Z")
    private val chain = ca.issue(
        keys.public, "phone",
        now.minus(Duration.ofDays(31)), Duration.ofDays(30),
    )

    private fun part(token: String, i: Int): JsonObject {
        val bytes = Base64.getUrlDecoder().decode(token.split('.')[i])
        val json = Json.parseToJsonElement(bytes.decodeToString())
        return json as JsonObject
    }

    private fun token(url: String = "https://ca.home.arpa:9000") =
        createRenewToken(url, chain, keys.private, now)

    @Test
    fun `header carries the chain as standard base64 DER`() {
        val header = part(token(), 0)
        assertEquals("ES384", header["alg"]!!.jsonPrimitive.content)
        val x5c = header["x5cInsecure"]!!.jsonArray.map {
            Base64.getDecoder().decode(it.jsonPrimitive.content)
        }
        assertEquals(2, x5c.size)
        assertArrayEquals(chain[0].encoded, x5c[0])
        assertArrayEquals(chain[1].encoded, x5c[1])
    }

    @Test
    fun `claims as step-ca expects them`() {
        val token = createRenewToken(
            "https://ca.home.arpa:9000/", chain, keys.private, now,
            jti = "abc",
        )
        val claims = part(token, 1)
        fun text(name: String) = claims[name]!!.jsonPrimitive.content
        fun number(name: String) = claims[name]!!.jsonPrimitive.long
        assertEquals("step-ca-client/1.0", text("iss"))
        assertEquals("phone", text("sub"))
        assertEquals("https://ca.home.arpa:9000/renew", text("aud"))
        assertEquals(now.epochSecond, number("iat"))
        assertEquals(now.epochSecond, number("nbf"))
        assertEquals(now.epochSecond + 300, number("exp"))
        assertEquals("abc", text("jti"))
    }

    @Test
    fun `jti differs per token`() {
        val a = part(token("https://ca"), 1)["jti"]
        val b = part(token("https://ca"), 1)["jti"]
        assertTrue(a != b)
    }

    @Test
    fun `signature verifies with the leaf key`() {
        val (h, c, sig) = token().split('.')
        val raw = Base64.getUrlDecoder().decode(sig)
        assertEquals(96, raw.size)
        val ok = Signature.getInstance("SHA384withECDSA").run {
            initVerify(chain[0].publicKey)
            update("$h.$c".toByteArray())
            verify(EcdsaSignatures.joseToDer(raw))
        }
        assertTrue(ok)
    }

    @Test
    fun `audience drops path`() {
        val claims = part(token("https://ca.home.arpa/some/path"), 1)
        assertEquals(
            "https://ca.home.arpa/renew",
            claims["aud"]!!.jsonPrimitive.content,
        )
    }

    @Test
    fun `signature conversion keeps short and sign-padded values`() {
        // r with a leading 0x00 sign byte (33 bytes), s much shorter
        // than 32 bytes
        val r = BigInteger(1, ByteArray(32) { 0xff.toByte() })
        val s = BigInteger.valueOf(5)
        val der = org.bouncycastle.asn1.DERSequence(
            arrayOf(
                org.bouncycastle.asn1.ASN1Integer(r),
                org.bouncycastle.asn1.ASN1Integer(s),
            ),
        ).encoded
        val jose = EcdsaSignatures.derToJose(der, 32)
        assertEquals(64, jose.size)
        assertEquals(r, BigInteger(1, jose.copyOfRange(0, 32)))
        assertEquals(s, BigInteger(1, jose.copyOfRange(32, 64)))
        assertArrayEquals(der, EcdsaSignatures.joseToDer(jose))
    }
}
