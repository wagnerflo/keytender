package de.wagnerflo.keytender.ca

import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x500.style.BCStyle
import org.bouncycastle.asn1.x500.style.IETFUtils
import org.bouncycastle.operator.jcajce.JcaContentVerifierProviderBuilder
import org.bouncycastle.pkcs.PKCS10CertificationRequest
import java.security.KeyFactory
import java.security.Signature
import java.security.cert.X509Certificate
import java.security.spec.X509EncodedKeySpec
import java.time.Clock
import java.time.Duration

/**
 * In-memory [CaBackend] with a real [TestCa], following step-ca's
 * rules: tokens are single-use, renewal keeps the key and needs proof
 * of possession, expired certificates are renewed only if
 * [allowRenewalAfterExpiry].
 */
class FakeCaBackend(
    var clock: Clock,
    val ca: TestCa = TestCa(),
    var lifetime: Duration = Duration.ofDays(30),
    var allowRenewalAfterExpiry: Boolean = true,
) : CaBackend {
    private val tokens = mutableSetOf<String>()

    /**
     * Thrown (once) by the next call instead of doing anything. Not
     * only a [CaException]: the real backend also signs with the key.
     */
    var failNext: Exception? = null

    /** What else happens (once) while fetchRoot waits for the CA. */
    var duringFetchRoot: (suspend () -> Unit)? = null

    /**
     * Names of the calls made, in order; renewals as "renew-mtls" or
     * "renew-token".
     */
    val calls = mutableListOf<String>()

    /** A token the next enroll accepts once. */
    fun issueToken(token: String = "token-${tokens.size + 1}"): String =
        token.also { tokens += it }

    override suspend fun fetchRoot(): X509Certificate {
        record("fetchRoot")
        duringFetchRoot?.let { duringFetchRoot = null; it() }
        return ca.root
    }

    override suspend fun enroll(
        csr: ByteArray,
        credential: Credential,
    ): List<X509Certificate> {
        record("enroll")
        val token = (credential as Credential.Token).jwt
        if (!tokens.remove(token))
            throw StepCaResponses.errorFor(
                "POST", "/1.0/sign", 401,
                """{"status":401,"message":"$USED_TOKEN"}""",
                tokenRenewal = false,
            )
        val request = PKCS10CertificationRequest(csr)
        val keyInfo = request.subjectPublicKeyInfo
        val verifier =
            JcaContentVerifierProviderBuilder().build(keyInfo)
        check(request.isSignatureValid(verifier)) {
            "Bad CSR signature"
        }
        val cn = commonName(request.subject)
        val publicKey = KeyFactory.getInstance("EC")
            .generatePublic(X509EncodedKeySpec(keyInfo.encoded))
        return ca.issue(publicKey, cn, clock.instant(), lifetime)
    }

    override suspend fun renew(
        identity: ClientIdentity,
    ): List<X509Certificate> {
        val leaf = identity.leaf
        val expired =
            !clock.instant().isBefore(leaf.notAfter.toInstant())
        record(if (expired) "renew-token" else "renew-mtls")
        leaf.verify(ca.root.publicKey)  // issued by this CA
        check(possesses(identity)) {
            "Key does not match the certificate"
        }
        if (expired && !allowRenewalAfterExpiry) {
            throw StepCaResponses.errorFor(
                "POST", "/1.0/renew", 401,
                """{"status":401,"message":"$NO_RENEWAL"}""",
                tokenRenewal = true,
            )
        }
        val subject =
            X500Name.getInstance(leaf.subjectX500Principal.encoded)
        val cn = commonName(subject)
        return ca.issue(leaf.publicKey, cn, clock.instant(), lifetime)
    }

    private fun commonName(name: X500Name): String =
        IETFUtils.valueToString(
            name.getRDNs(BCStyle.CN).single().first.value)

    private fun possesses(identity: ClientIdentity): Boolean {
        val data = "proof".toByteArray()
        val sig = Signature.getInstance("SHA384withECDSA").run {
            initSign(identity.key)
            update(data)
            sign()
        }
        return Signature.getInstance("SHA384withECDSA").run {
            initVerify(identity.leaf.publicKey)
            update(data)
            verify(sig)
        }
    }

    private fun record(name: String) {
        calls += name
        failNext?.let { failNext = null; throw it }
    }

    companion object {
        /**
         * Error texts as step-ca might send them. They end up only in
         * [CaException.serverMessage], like with the real backend.
         */
        const val USED_TOKEN = "token already used"
        const val NO_RENEWAL =
            "provisioner does not allow renewal after expiry"
    }
}
