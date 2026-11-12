package de.wagnerflo.keytender.platform

import android.app.admin.DevicePolicyManager
import android.content.Context
import android.security.KeyChain
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import de.wagnerflo.keytender.data.KeyStorage
import de.wagnerflo.keytender.data.PolicyEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec

/**
 * The real [CredentialPlatform]. `admin` is always null: we act as
 * credential management app, not as device owner. Every call does
 * binder IPC or blocks, so each one runs on Dispatchers.IO.
 */
class AndroidCredentialPlatform(context: Context) : CredentialPlatform {
    private val context = context.applicationContext
    private val dpm =
        context.getSystemService(DevicePolicyManager::class.java)

    // --- Role and policy ---------------------------------------------

    override suspend fun isManagementApp(): Boolean =
        call("isCredentialManagementApp") {
            roleHeld()
        }

    override suspend fun activePolicy(): List<PolicyEntry>? =
        call("getCredentialManagementAppPolicy") {
            if (roleHeld())
                Policies.fromMappings(policyMappings())
            else
                null
        }

    override suspend fun policyAliases(): Set<String>? =
        call("getCredentialManagementAppPolicy") {
            if (roleHeld())
                Policies.aliasesInMappings(policyMappings())
            else
                null
        }

    override suspend fun giveUpRole(): Boolean =
        call("removeCredentialManagementApp") {
            KeyChain.removeCredentialManagementApp(context)
        }

    // --- Keys --------------------------------------------------------

    override suspend fun hasKey(alias: String): Boolean =
        call("hasKeyPair", alias) {
            dpm.hasKeyPair(alias)
        }

    override suspend fun generateKey(alias: String): GeneratedKey =
        call("generateKeyPair", alias) {
            if (dpm.hasKeyPair(alias))
                throw PlatformException.AliasInUse(alias)
            // NONE is used by the TLS stacks of consuming apps
            // (BoringSSL hashes itself), SHA-384 by our CSR and renew
            // token and by TLS 1.3 with a P-384 key. Other apps (the HA
            // app) ask the key store for SHA-384/512.
            val purposes = KeyProperties.PURPOSE_SIGN or
                KeyProperties.PURPOSE_VERIFY
            val spec = KeyGenParameterSpec.Builder(alias, purposes)
                .setAlgorithmParameterSpec(
                    ECGenParameterSpec("secp384r1"))
                .setDigests(
                    KeyProperties.DIGEST_NONE,
                    KeyProperties.DIGEST_SHA256,
                    KeyProperties.DIGEST_SHA384,
                    KeyProperties.DIGEST_SHA512,
                )
                .build()
            val attested = dpm.generateKeyPair(
                null, KeyProperties.KEY_ALGORITHM_EC, spec, 0,
            ) ?: throw PlatformException.Failed(
                "generateKeyPair (returned null)")
            val pair = attested.keyPair
                ?: throw PlatformException.Failed(
                    "generateKeyPair (no key pair)")
            GeneratedKey(pair.public, storageOf(pair.private))
        }

    override suspend fun setCertificate(
        alias: String,
        chain: List<X509Certificate>,
    ) {
        require(chain.isNotEmpty()) { "Empty certificate chain" }
        call("setKeyPairCertificate", alias) {
            val set =
                dpm.setKeyPairCertificate(null, alias, chain, false)
            if (!set) {
                if (!dpm.hasKeyPair(alias))
                    throw PlatformException.KeyMissing(alias)
                throw PlatformException.Failed(
                    "setKeyPairCertificate (returned false)")
            }
        }
    }

    override suspend fun certificateChain(
        alias: String,
    ): List<X509Certificate>? =
        call("getCertificateChain", alias) {
            KeyChain.getCertificateChain(context, alias)
                ?.toList()
                ?.takeIf { it.isNotEmpty() }
        }

    override suspend fun privateKey(alias: String): PrivateKey =
        call("getPrivateKey", alias) { privateKeyOrThrow(alias) }

    override suspend fun keyStorage(alias: String): KeyStorage =
        call("keyStorage", alias) {
            storageOf(privateKeyOrThrow(alias))
        }

    override suspend fun removeKey(alias: String) =
        call("removeKeyPair", alias) {
            val removed = dpm.removeKeyPair(null, alias)
            if (!removed && dpm.hasKeyPair(alias))
                throw PlatformException.Failed(
                    "removeKeyPair (returned false)")
        }

    // --- Plumbing ----------------------------------------------------

    private fun roleHeld(): Boolean =
        KeyChain.isCredentialManagementApp(context)

    private fun privateKeyOrThrow(alias: String): PrivateKey =
        KeyChain.getPrivateKey(context, alias)
            ?: throw PlatformException.KeyMissing(alias)

    /** package → URI string → alias, anchors included. */
    private fun policyMappings(): Map<String, Map<String, String>> =
        KeyChain.getCredentialManagementAppPolicy(context)
            .appAndUriMappings
            .mapValues { (_, uris) ->
                uris.entries.associate { (uri, alias) ->
                    uri.toString() to alias
                }
            }

    private fun storageOf(key: PrivateKey): KeyStorage {
        val info = KeyFactory
            .getInstance(key.algorithm, "AndroidKeyStore")
            .getKeySpec(key, KeyInfo::class.java)
        return when (info.securityLevel) {
            KeyProperties.SECURITY_LEVEL_STRONGBOX ->
                KeyStorage.STRONGBOX
            KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT ->
                KeyStorage.TEE
            KeyProperties.SECURITY_LEVEL_UNKNOWN_SECURE ->
                KeyStorage.SECURE_HARDWARE
            KeyProperties.SECURITY_LEVEL_SOFTWARE ->
                KeyStorage.SOFTWARE
            else -> KeyStorage.UNKNOWN
        }
    }

    /**
     * Runs [block] on Dispatchers.IO and maps Android's mix of
     * exceptions to [PlatformException]. A SecurityException means a
     * missing role if we do not hold it, or, for calls about an
     * [alias], that the alias is not in the policy; otherwise it is
     * reported as a plain failure.
     */
    private suspend fun <T> call(
        operation: String,
        alias: String? = null,
        block: () -> T,
    ): T =
        withContext(Dispatchers.IO) {
            try {
                block()
            } catch (e: PlatformException) {
                throw e
            } catch (e: SecurityException) {
                if (!runCatching { roleHeld() }.getOrDefault(false))
                    throw PlatformException.RoleMissing(e)
                if (alias != null) {
                    val aliases = runCatching {
                        Policies.aliasesInMappings(policyMappings())
                    }.getOrNull()
                    if (aliases != null && alias !in aliases)
                        throw PlatformException.AliasNotInPolicy(
                            alias, e)
                }
                throw PlatformException.Failed(operation, e)
            } catch (e: Exception) {
                throw PlatformException.Failed(operation, e)
            }
        }
}
