package de.wagnerflo.keytender.ca

import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import java.time.Duration
import java.time.Instant
import javax.net.ssl.SSLHandshakeException

class StepCaResponsesTest {
    private val ca = TestCa()
    private val keys = TestCa.ecKeyPair()
    private val chain = ca.issue(
        keys.public, "phone",
        Instant.parse("2026-11-01T00:00:00Z"), Duration.ofDays(30),
    )

    private inline fun <reified E : Throwable> assertThrows(
        block: () -> Unit,
    ): E {
        val expected = E::class.simpleName
        try {
            block()
        } catch (e: Throwable) {
            if (e is E)
                return e
            throw AssertionError("Expected $expected, got $e", e)
        }
        throw AssertionError("Expected $expected, nothing thrown")
    }

    @Test
    fun `chain from certChain`() {
        val body = buildJsonObject {
            put("crt", "ignored")
            put(
                "certChain",
                buildJsonArray {
                    add(ca.pem(chain[0]))
                    add(ca.pem(chain[1]))
                },
            )
        }.toString()
        assertEquals(chain, StepCaResponses.parseChain(body))
    }

    @Test
    fun `chain from crt and ca`() {
        val body = buildJsonObject {
            put("crt", ca.pem(chain[0]))
            put("ca", ca.pem(chain[1]))
        }.toString()
        assertEquals(chain, StepCaResponses.parseChain(body))
    }

    @Test
    fun `unusable answers are server errors`() {
        val bodies = listOf(
            "{}",
            "not json",
            """{"certChain": []}""",
            """{"crt": "garbage"}""",
        )
        for (body in bodies) {
            assertThrows<CaException.ServerError> {
                StepCaResponses.parseChain(body)
            }
        }
    }

    @Test
    fun root() {
        val body =
            buildJsonObject { put("ca", ca.pem(ca.root)) }.toString()
        assertEquals(ca.root, StepCaResponses.parseRoot(body))
        assertThrows<CaException.ServerError> {
            StepCaResponses.parseRoot("""{"ca": ""}""")
        }
    }

    @Test
    fun `certificate for another key is refused`() {
        StepCaResponses.requireKey(chain, keys.public.encoded)
        val other = TestCa.ecKeyPair().public.encoded
        assertThrows<CaException.ServerError> {
            StepCaResponses.requireKey(chain, other)
        }
    }

    @Test
    fun `sign request`() {
        assertEquals(
            """{"csr":"PEM","ott":"TOKEN"}""",
            StepCaResponses.signRequest("PEM", "TOKEN"),
        )
    }

    @Test
    fun `http errors`() {
        val reason = "The request lacked necessary authorization " +
            "to be completed."
        val e = StepCaResponses.errorFor(
            "POST", "/1.0/sign", 401,
            """{"status":401,"message":"$reason"}""",
            tokenRenewal = false,
        )
        assertTrue(e is CaException.Rejected)
        // Own text in the message; step-ca's only in serverMessage.
        assertEquals(
            "POST /1.0/sign: HTTP 401: the token is invalid, used or " +
                "expired, or the names do not match",
            e.message,
        )
        assertEquals(reason, e.serverMessage)
        assertFalse(reason in e.message.orEmpty())
        fun post(
            path: String,
            status: Int,
            body: String,
            token: Boolean,
        ) = StepCaResponses.errorFor("POST", path, status, body, token)
        assertTrue(
            post("/1.0/sign", 400, "", false) is CaException.Rejected)
        assertTrue(
            post("/1.0/renew", 401, "", true)
                is CaException.RenewalRefused,
        )
        assertTrue(
            post("/1.0/renew", 403, "", true)
                is CaException.RenewalRefused,
        )
        assertTrue(
            post("/1.0/renew", 401, "", false) is CaException.Rejected)
        assertTrue(
            post("/1.0/renew", 500, "<html>", true)
                is CaException.ServerError,
        )
    }

    @Test
    fun `network errors`() {
        val offline = listOf<IOException>(
            UnknownHostException("ca"),
            ConnectException("refused"),
            SocketTimeoutException(),
            SSLHandshakeException("reset"),
        )
        for (e in offline) {
            val classified = StepCaResponses.classify("GET", "/", e)
            assertTrue(
                e.toString(),
                classified is CaException.Unreachable,
            )
        }
        val untrusted = SSLHandshakeException("bad").apply {
            initCause(CertificateException("not pinned"))
        }
        assertTrue(
            StepCaResponses.classify("GET", "/", untrusted)
                is CaException.Untrusted,
        )
    }
}
