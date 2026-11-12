package de.wagnerflo.keytender.ca

import de.wagnerflo.keytender.pki.buildCsr
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.cert.X509Certificate
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

/**
 * The fake must follow step-ca's rules, or core tests prove nothing.
 */
class FakeCaBackendTest {
    private val start = Instant.parse("2026-11-15T12:00:00Z")
    private val backend =
        FakeCaBackend(Clock.fixed(start, ZoneOffset.UTC))
    private val keys = TestCa.ecKeyPair()
    private val csr =
        buildCsr("phone", listOf("phone"), keys.public, keys.private)

    private suspend inline fun <reified E : Throwable> assertThrows(
        crossinline block: suspend () -> Unit,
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

    private fun at(instant: Instant) {
        backend.clock = Clock.fixed(instant, ZoneOffset.UTC)
    }

    private suspend fun enroll() =
        backend.enroll(csr, Credential.Token(backend.issueToken()))

    private fun identity(chain: List<X509Certificate>) =
        ClientIdentity("phone", keys.private, chain)

    @Test
    fun `token is single-use`() =
        runTest {
            val token = backend.issueToken()
            val chain = backend.enroll(csr, Credential.Token(token))
            assertArrayEquals(
                keys.public.encoded,
                chain.first().publicKey.encoded,
            )
            assertEquals(start, chain.first().notBefore.toInstant())
            assertThrows<CaException.Rejected> {
                backend.enroll(csr, Credential.Token(token))
            }
        }

    @Test
    fun `renewal keeps the key, mtls before expiry, token after`() =
        runTest {
            val first = enroll()
            at(start.plus(Duration.ofDays(20)))
            val second = backend.renew(identity(first))
            assertArrayEquals(
                keys.public.encoded,
                second.first().publicKey.encoded,
            )
            at(start.plus(Duration.ofDays(60)))
            backend.renew(identity(second))
            assertEquals(
                listOf("enroll", "renew-mtls", "renew-token"),
                backend.calls,
            )
        }

    @Test
    fun `renewal after expiry can be refused`() =
        runTest {
            val first = enroll()
            backend.allowRenewalAfterExpiry = false
            at(start.plus(Duration.ofDays(31)))
            assertThrows<CaException.RenewalRefused> {
                backend.renew(identity(first))
            }
        }

    @Test
    fun `renewal needs the matching key`() =
        runTest {
            val first = enroll()
            val otherKey = TestCa.ecKeyPair().private
            assertThrows<IllegalStateException> {
                backend.renew(ClientIdentity("phone", otherKey, first))
            }
        }

    @Test
    fun `fail next once`() =
        runTest {
            backend.failNext = CaException.Unreachable("away from home")
            assertThrows<CaException.Unreachable> {
                backend.fetchRoot()
            }
            assertTrue(backend.fetchRoot() == backend.ca.root)
        }
}
