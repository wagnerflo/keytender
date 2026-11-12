package de.wagnerflo.keytender.platform

import de.wagnerflo.keytender.data.KeyStorage
import de.wagnerflo.keytender.data.PolicyEntry
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec

/**
 * In-memory [CredentialPlatform] with software keys, behaving like
 * Android as seen on the device. Real keys, so CSR, TLS and token code
 * can be tested with it. Deliberately a bit stricter than Android where
 * that catches core bugs (marked).
 */
class FakeCredentialPlatform(
    val ownPackage: String = "de.wagnerflo.keytender",
) : CredentialPlatform {
    private class Entry(
        val pair: KeyPair,
        val storage: KeyStorage,
        var chain: List<X509Certificate>? = null,
    )

    private val keys = linkedMapOf<String, Entry>()
    private val unusable = mutableSetOf<String>()

    /** What Android holds, anchors included; null without the role. */
    private var sent: List<PolicyEntry>? = null

    /** Thrown (once) by the next call instead of doing anything. */
    var failNext: PlatformException? = null

    /**
     * Thrown (once) by the next call with that name, or, for a key like
     * "generateKey some-alias", by the next one for that alias.
     */
    val failNextCall = mutableMapOf<String, PlatformException>()

    /** Names of the calls made, in order. */
    val calls = mutableListOf<String>()

    // --- Test controls -----------------------------------------------

    /**
     * The user confirms the role dialog for what roleRequestIntent
     * would send for [entries] and [managedAliases]. Android cancels an
     * empty policy and deletes the keys of dropped aliases.
     * @return false if the dialog would have been cancelled.
     */
    fun confirmRole(
        entries: List<PolicyEntry>,
        managedAliases: Set<String> = emptySet(),
    ): Boolean {
        val policy =
            Policies.forRequest(entries, managedAliases, ownPackage)
        if (policy.isEmpty())
            return false
        deleteDropped(policy)
        sent = policy
        return true
    }

    /**
     * The user removes the role in the settings: Android deletes the
     * keys of all aliases in the policy.
     */
    fun revokeRole() {
        deleteDropped(emptyList())
        sent = null
    }

    /**
     * Android deletes the key of every alias the old policy named and
     * the new one does not, whoever installed it (AOSP
     * KeyChainService.removeOrphanedKeyPairs).
     */
    private fun deleteDropped(newPolicy: List<PolicyEntry>) {
        val old = sent.orEmpty().map { it.alias }.toSet()
        keys -= old - newPolicy.map { it.alias }.toSet()
    }

    /**
     * The user installs a .p12 under [alias]. Once the alias is in the
     * policy, hasKey reports the key and removeKey deletes it, but
     * there is no certificate chain for it (seen on the device).
     */
    fun installForeignKey(alias: String) {
        val pair = KeyPairGenerator.getInstance("EC")
            .apply { initialize(ECGenParameterSpec("secp384r1")) }
            .generateKeyPair()
        keys[alias] = Entry(pair, KeyStorage.TEE)
    }

    /**
     * The key store can no longer use the key under [alias]: it is
     * still there and privateKey returns it, but signing with it throws
     * an InvalidKeyException.
     */
    fun breakKey(alias: String) {
        unusable += alias
    }

    /**
     * An app asks KeyChain for a certificate (choosePrivateKeyAlias).
     * Returns the alias, or null if the policy has none for it. Throws
     * where the real KeyChain process crashes: the alias has no key.
     */
    fun appAsks(packageName: String, host: String, port: Int): String? {
        val alias = sent?.firstOrNull {
            it.packageName == packageName && it.host == host &&
                it.port == port
        }?.alias ?: return null
        check(alias in keys) {
            "KeyChain crash: alias '$alias' has no key"
        }
        return alias
    }

    fun publicKey(alias: String) = keys[alias]?.pair?.public

    // --- CredentialPlatform ------------------------------------------

    override suspend fun isManagementApp() =
        record("isManagementApp") { sent != null }

    override suspend fun activePolicy() =
        record("activePolicy") {
            sent?.let { Policies.fromMappings(mappings(it)) }
        }

    override suspend fun policyAliases() =
        record("policyAliases") {
            sent?.let { Policies.aliasesInMappings(mappings(it)) }
        }

    /**
     * As Android returns the policy: `Uri.Builder().authority()`
     * encodes the colon (seen on the device).
     */
    private fun mappings(policy: List<PolicyEntry>): PolicyMappings =
        policy.groupBy { it.packageName }.mapValues { (_, entries) ->
            entries.associate {
                "//${it.host}%3A${it.port}" to it.alias
            }
        }

    /**
     * Android's policy is replaced behind the core's back (no own
     * dialog could cause this).
     */
    fun replacePolicy(policy: List<PolicyEntry>) {
        sent = policy
    }

    override suspend fun giveUpRole() =
        record("giveUpRole") {
            val held = sent != null
            revokeRole()
            held
        }

    override suspend fun hasKey(alias: String) =
        record("hasKey", alias) { alias in keys }

    override suspend fun generateKey(alias: String): GeneratedKey =
        record("generateKey", alias) {
            if (alias in keys)
                throw PlatformException.AliasInUse(alias)
            val pair = KeyPairGenerator.getInstance("EC")
                .apply { initialize(ECGenParameterSpec("secp384r1")) }
                .generateKeyPair()
            keys[alias] = Entry(pair, KeyStorage.TEE)
            GeneratedKey(pair.public, KeyStorage.TEE)
        }

    override suspend fun setCertificate(
        alias: String,
        chain: List<X509Certificate>,
    ) {
        require(chain.isNotEmpty()) { "Empty certificate chain" }
        record("setCertificate", alias) {
            val entry = keyOrThrow(alias)
            // Stricter than Android, which does not seem to check this.
            val leafKey = chain.first().publicKey.encoded
            check(leafKey.contentEquals(entry.pair.public.encoded)) {
                "Certificate does not belong to the key under '$alias'"
            }
            entry.chain = chain
        }
    }

    override suspend fun certificateChain(alias: String) =
        record("certificateChain", alias) { keys[alias]?.chain }

    override suspend fun privateKey(alias: String): PrivateKey =
        record("privateKey", alias) {
            val key = keyOrThrow(alias).pair.private
            if (alias in unusable) UnusableKey else key
        }

    override suspend fun keyStorage(alias: String) =
        record("keyStorage", alias) { keyOrThrow(alias).storage }

    override suspend fun removeKey(alias: String) =
        record("removeKey", alias) {
            keys.remove(alias)
            Unit
        }

    /** No provider accepts it: an EC key without any material. */
    private object UnusableKey : PrivateKey {
        override fun getAlgorithm() = "EC"
        override fun getFormat(): String? = null
        override fun getEncoded(): ByteArray? = null
    }

    private fun keyOrThrow(alias: String): Entry =
        keys[alias] ?: throw PlatformException.KeyMissing(alias)

    /**
     * Calls about an [alias] need the role and the alias in the policy,
     * like DevicePolicyManager. (Stricter than Android for
     * KeyChain.getPrivateKey and getCertificateChain, where this was
     * not tested.)
     */
    private fun <T> record(
        name: String,
        alias: String? = null,
        block: () -> T,
    ): T {
        calls += name
        failNext?.let { failNext = null; throw it }
        failNextCall.remove(name)?.let { throw it }
        failNextCall.remove("$name $alias")?.let { throw it }
        if (alias != null) {
            val policy = sent ?: throw PlatformException.RoleMissing()
            if (policy.none { it.alias == alias })
                throw PlatformException.AliasNotInPolicy(alias)
        }
        return block()
    }
}
