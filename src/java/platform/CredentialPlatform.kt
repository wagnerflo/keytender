package de.wagnerflo.keytender.platform

import de.wagnerflo.keytender.data.KeyStorage
import de.wagnerflo.keytender.data.PolicyEntry
import java.security.PrivateKey
import java.security.PublicKey
import java.security.cert.X509Certificate

/**
 * Everything the app does with the credential management role, KeyChain
 * and DevicePolicyManager. The core only knows this interface; tests
 * use a fake.
 *
 * All functions are safe to call from any thread. Failures are thrown
 * as [PlatformException]. Requesting the role needs an Activity and
 * lives in [roleRequestIntent].
 */
interface CredentialPlatform {
    // --- Role and policy ---------------------------------------------

    suspend fun isManagementApp(): Boolean

    /**
     * The policy Android holds, without anchors; null without the role
     * or if it cannot be read completely.
     */
    suspend fun activePolicy(): List<PolicyEntry>?

    /**
     * All aliases in the policy Android holds, anchors included; null
     * without the role.
     */
    suspend fun policyAliases(): Set<String>?

    /**
     * Android removes all keys this app installed. False if we did not
     * hold the role.
     */
    suspend fun giveUpRole(): Boolean

    // --- Keys -------------------------------------------------------
    // All of these need the alias to be in the active policy, else
    // AliasNotInPolicy.

    suspend fun hasKey(alias: String): Boolean

    /**
     * EC P-384, non-exportable, in the TEE, with the digests NONE,
     * SHA-256, SHA-384 and SHA-512. The result says where the key
     * actually is.
     *
     * @throws PlatformException.AliasInUse if the alias already has a
     *   key.
     */
    suspend fun generateKey(alias: String): GeneratedKey

    /** @throws PlatformException.KeyMissing */
    suspend fun setCertificate(
        alias: String,
        chain: List<X509Certificate>,
    )

    /** Null if the alias has no key or no certificate yet. */
    suspend fun certificateChain(alias: String): List<X509Certificate>?

    /**
     * @throws PlatformException.KeyMissing if there is no key or this
     *   app has no access to it.
     */
    suspend fun privateKey(alias: String): PrivateKey

    /** Where the key lives. @throws PlatformException.KeyMissing */
    suspend fun keyStorage(alias: String): KeyStorage

    /** No error if there is no key. */
    suspend fun removeKey(alias: String)
}

data class GeneratedKey(
    val publicKey: PublicKey,
    val storage: KeyStorage,
)

sealed class PlatformException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    /** The role is not held (any more). Request it again. */
    class RoleMissing(cause: Throwable? = null) : PlatformException(
        "KeyTender is not the credential management app", cause)

    /** The key is gone, e.g. after the role was lost. Enroll again. */
    class KeyMissing(val alias: String) :
        PlatformException("No key under '$alias'")

    class AliasInUse(val alias: String) :
        PlatformException("Alias '$alias' already has a key")

    /**
     * DevicePolicyManager only touches keys whose alias is in the
     * active policy (directly or through an anchor, see Policies).
     * Request the role again.
     */
    class AliasNotInPolicy(
        val alias: String,
        cause: Throwable? = null,
    ) : PlatformException("Alias '$alias' is not in the policy", cause)

    /** Anything else; may work on a later attempt. */
    class Failed(operation: String, cause: Throwable? = null) :
        PlatformException(
            "$operation failed" + cause?.let {
                ": ${it.javaClass.simpleName}: ${it.message}"
            }.orEmpty(),
            cause,
        )
}
