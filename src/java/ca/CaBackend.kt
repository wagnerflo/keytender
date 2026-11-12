package de.wagnerflo.keytender.ca

import de.wagnerflo.keytender.data.Backend
import de.wagnerflo.keytender.data.Profile
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.time.Clock

/**
 * Everything CA-specific. The core only knows this interface; key,
 * KeyChain, policy, UI and scheduling do not depend on the CA. Tests
 * use a fake.
 *
 * All functions are safe to call from any thread and throw
 * [CaException]. Returned chains are leaf first, and the leaf is
 * checked to certify the expected public key.
 */
interface CaBackend {
    /** The CA's root, verified against the pinned fingerprint. */
    suspend fun fetchRoot(): X509Certificate

    /** First certificate for a key. [csr]: DER-encoded PKCS#10. */
    suspend fun enroll(
        csr: ByteArray,
        credential: Credential,
    ): List<X509Certificate>

    /**
     * New certificate for the same key. The backend picks the way:
     * step-ca renews a valid certificate over mTLS and an expired one
     * with a renew token (only if the provisioner allows renewal after
     * expiry).
     */
    suspend fun renew(identity: ClientIdentity): List<X509Certificate>
}

/**
 * The current key and certificate. [key] is a KeyChain handle: it
 * signs, but its material cannot be exported, so the backend never
 * holds key material.
 */
class ClientIdentity(
    val alias: String,
    val key: PrivateKey,
    val chain: List<X509Certificate>,
) {
    init {
        require(chain.isNotEmpty()) { "Empty certificate chain" }
    }

    val leaf: X509Certificate get() = chain.first()
}

/** What authorizes the first certificate. */
sealed interface Credential {
    /** step-ca one-time token. Never logged. */
    class Token(val jwt: String) : Credential {
        override fun toString() = "Token(…)"
    }
}

/**
 * [message] is KeyTender's own text and may be stored, logged and
 * shown in notifications. [serverMessage] is the CA's error text: not
 * under our control, so it is only shown once and never stored.
 */
sealed class CaException(
    message: String,
    cause: Throwable? = null,
    val serverMessage: String? = null,
) : Exception(message, cause) {
    /**
     * No connection, timeout, DNS: Try again later.
     */
    class Unreachable(message: String, cause: Throwable? = null) :
        CaException(message, cause)

    /**
     * Root fingerprint or the server's TLS chain does not match: a
     * configuration error.
     */
    class Untrusted(message: String, cause: Throwable? = null) :
        CaException(message, cause)

    /**
     * The CA refused the request (4xx), e.g. an invalid, used or
     * expired token.
     */
    class Rejected(
        val status: Int,
        message: String,
        serverMessage: String? = null,
    ) : CaException(message, serverMessage = serverMessage)

    /**
     * The CA does not renew this expired certificate: only a new token
     * helps.
     */
    class RenewalRefused(
        val status: Int,
        message: String,
        serverMessage: String? = null,
    ) : CaException(message, serverMessage = serverMessage)

    /**
     * 5xx, an unusable answer, or a certificate for the wrong key. Try
     * again later.
     */
    class ServerError(
        message: String,
        cause: Throwable? = null,
        serverMessage: String? = null,
    ) : CaException(message, cause, serverMessage)
}

fun caBackendFor(profile: Profile, clock: Clock): CaBackend =
    when (profile.backend) {
        Backend.STEP_CA ->
            StepCaBackend(profile.caUrl, profile.rootFingerprint, clock)
    }
