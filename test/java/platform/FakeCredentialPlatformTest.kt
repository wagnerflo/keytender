package de.wagnerflo.keytender.platform

import de.wagnerflo.keytender.data.PolicyEntry
import de.wagnerflo.keytender.data.entry
import de.wagnerflo.keytender.pki.buildCsr
import kotlinx.coroutines.test.runTest
import org.bouncycastle.operator.jcajce.JcaContentVerifierProviderBuilder
import org.bouncycastle.pkcs.PKCS10CertificationRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The fake must follow the rules found on the device, or core tests
 * prove nothing.
 */
class FakeCredentialPlatformTest {
    private val platform =
        FakeCredentialPlatform().apply { confirmRole(listOf(entry())) }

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

    private fun FakeCredentialPlatform.asks(e: PolicyEntry) =
        appAsks(e.packageName, e.host, e.port)

    @Test
    fun `empty policy is cancelled`() {
        val fresh = FakeCredentialPlatform()
        assertFalse(fresh.confirmRole(emptyList()))
        // anchor only
        assertTrue(fresh.confirmRole(emptyList(), setOf("ha-client")))
    }

    @Test
    fun `no certificate before setCertificate`() =
        runTest {
            platform.generateKey("ha-client")
            assertTrue(platform.hasKey("ha-client"))
            assertNull(platform.certificateChain("ha-client"))
            platform.privateKey("ha-client")
        }

    @Test
    fun `key operations need the alias in the policy`() =
        runTest {
            assertThrows<PlatformException.AliasNotInPolicy> {
                platform.hasKey("nas")
            }
            assertThrows<PlatformException.AliasNotInPolicy> {
                platform.generateKey("nas")
            }
            // nas through an anchor
            platform.confirmRole(
                listOf(entry()), setOf("ha-client", "nas"))
            platform.generateKey("nas")
            // anchor hidden
            assertEquals(listOf(entry()), platform.activePolicy())
        }

    @Test
    fun `app asking for an alias without key crashes KeyChain`() =
        runTest {
            assertThrows<IllegalStateException> {
                platform.asks(entry())
            }
            platform.generateKey("ha-client")
            assertEquals("ha-client", platform.asks(entry()))
            assertNull(platform.asks(entry(host = "other.example.org")))
        }

    @Test
    fun `alias in use`() =
        runTest {
            platform.generateKey("ha-client")
            assertThrows<PlatformException.AliasInUse> {
                platform.generateKey("ha-client")
            }
        }

    @Test
    fun `missing keys`() =
        runTest {
            assertThrows<PlatformException.KeyMissing> {
                platform.privateKey("ha-client")
            }
            assertThrows<PlatformException.KeyMissing> {
                platform.keyStorage("ha-client")
            }
            platform.removeKey("ha-client")  // no error
        }

    @Test
    fun `losing the role removes the keys`() =
        runTest {
            platform.generateKey("ha-client")
            platform.revokeRole()
            assertFalse(platform.isManagementApp())
            assertNull(platform.activePolicy())
            assertThrows<PlatformException.RoleMissing> {
                platform.hasKey("ha-client")
            }
            platform.confirmRole(listOf(entry()))
            assertFalse(platform.hasKey("ha-client"))
        }

    @Test
    fun `new policy deletes the keys of dropped aliases`() =
        runTest {
            platform.generateKey("ha-client")
            platform.installForeignKey("nas")
            platform.installForeignKey("vpn")
            platform.confirmRole(
                listOf(entry()), setOf("ha-client", "nas"))
            assertNotNull(platform.publicKey("nas"))

            platform.confirmRole(listOf(entry()))
            assertNotNull(platform.publicKey("ha-client"))
            assertNull(platform.publicKey("nas"))
            // Never in a policy: not touched, not even with the role.
            platform.revokeRole()
            assertNull(platform.publicKey("ha-client"))
            assertNotNull(platform.publicKey("vpn"))
        }

    @Test
    fun `fail next once`() =
        runTest {
            platform.failNext = PlatformException.Failed("test")
            assertThrows<PlatformException.Failed> {
                platform.hasKey("ha-client")
            }
            assertFalse(platform.hasKey("ha-client"))
        }

    @Test
    fun `key signs a real CSR`() =
        runTest {
            val key = platform.generateKey("ha-client")
            val der = buildCsr(
                "phone", listOf("phone"), key.publicKey,
                platform.privateKey("ha-client"),
            )
            val csr = PKCS10CertificationRequest(der)
            val verifier = JcaContentVerifierProviderBuilder()
                .build(csr.subjectPublicKeyInfo)
            assertTrue(csr.isSignatureValid(verifier))
        }
}
