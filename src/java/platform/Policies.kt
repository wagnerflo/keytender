package de.wagnerflo.keytender.platform

import de.wagnerflo.keytender.data.PolicyEntry
import de.wagnerflo.keytender.data.Validation

/** A policy as Android returns it: package → URI string → alias. */
typealias PolicyMappings = Map<String, Map<String, String>>

/**
 * The string side of the AppUriAuthenticationPolicy, free of Android
 * classes so it can be unit tested. [roleRequestIntent] and
 * [AndroidCredentialPlatform] only wrap these strings in
 * `android.net.Uri`.
 */
object Policies {
    /**
     * The policy URI as KeyChain.choosePrivateKeyAlias builds it from
     * the host and port a requesting app passes in: authority only, no
     * scheme. The policy lookup compares URIs, so "https://host:443" or
     * "host:443" never match. This is the decoded form;
     * `Uri.Builder().authority()` encodes the colon, so Android returns
     * "//host%3A443" (KeyChain encodes the same way).
     */
    fun uriString(entry: PolicyEntry): String =
        "//${entry.host}:${entry.port}"

    /**
     * Reverse of [uriString], encoded or not; null for anything else
     * (e.g. set by another app version).
     */
    fun parseUriString(uri: String): Pair<String, Int>? =
        uri.takeIf { it.startsWith("//") }
            ?.removePrefix("//")
            ?.let(::percentDecode)
            ?.let(::parseAuthority)

    private fun percentDecode(s: String): String =
        Regex("%([0-9A-Fa-f]{2})").replace(s) {
            it.groupValues[1].toInt(16).toChar().toString()
        }

    /**
     * User input "host:port", optionally with a scheme and path, which
     * are dropped. The host is lowercased. Null if it is not usable.
     */
    fun parseHostPort(input: String): Pair<String, Int>? =
        parseAuthority(
            input.trim()
                .substringAfter("://")
                .substringBefore('/')
                .lowercase(),
        )

    // --- Anchors -----------------------------------------------------

    /**
     * DevicePolicyManager only touches keys whose alias is in the
     * active policy (generateKeyPair, hasKeyPair,
     * setKeyPairCertificate, removeKeyPair; seen on the device). A
     * profile whose alias no app uses, or a profile being removed,
     * keeps its alias in the policy through an anchor entry: our own
     * package, `<alias>.keytender.internal:443`. No app ever asks for
     * it, so it cannot trigger the KeyChain crash for an alias without
     * a key. The system dialog shows apps and URLs but not aliases, so
     * the alias goes into the host.
     */
    const val ANCHOR_DOMAIN = "keytender.internal"
    const val ANCHOR_PORT = 443

    fun anchor(alias: String, ownPackage: String) =
        PolicyEntry(
            ownPackage, "$alias.$ANCHOR_DOMAIN", ANCHOR_PORT, alias)

    fun isAnchor(entry: PolicyEntry) =
        entry.host == "${entry.alias}.$ANCHOR_DOMAIN" &&
            entry.port == ANCHOR_PORT

    /**
     * True for any host in the anchor domain; such hosts are not
     * allowed in user entries.
     */
    fun isAnchorHost(host: String) =
        host == ANCHOR_DOMAIN || host.endsWith(".$ANCHOR_DOMAIN")

    /**
     * What is sent to Android: [entries] plus an anchor for every alias
     * in [managedAliases] that no entry names. [managedAliases] are the
     * aliases of all profiles, including one that is being removed.
     */
    fun forRequest(
        entries: List<PolicyEntry>,
        managedAliases: Set<String>,
        ownPackage: String,
    ): List<PolicyEntry> {
        val named = entries.map { it.alias }.toSet()
        val anchors = (managedAliases - named).sorted()
            .map { anchor(it, ownPackage) }
        return entries + anchors
    }

    /**
     * Policy as Android returns it (package → URI string → alias) as
     * entries, without anchors. Null if any URI cannot be read: such a
     * policy is not KeyTender's to adopt (dropping the entry once
     * emptied the stored policy).
     */
    fun fromMappings(mappings: PolicyMappings): List<PolicyEntry>? {
        val all = mappings.flatMap { (pkg, uris) ->
            uris.mapNotNull { (uri, alias) ->
                parseUriString(uri)?.let {
                    (host, port) -> PolicyEntry(pkg, host, port, alias)
                }
            }
        }.sortedWith(
            compareBy({ it.packageName }, { it.host }, { it.port }))
        if (all.size != mappings.values.sumOf { it.size })
            return null
        return all.filterNot(::isAnchor)
    }

    /**
     * All aliases the policy names, anchors included: those
     * DevicePolicyManager lets us touch.
     */
    fun aliasesInMappings(mappings: PolicyMappings): Set<String> =
        mappings.values.flatMap { it.values }.toSet()

    private fun parseAuthority(authority: String): Pair<String, Int>? {
        val host = authority.substringBeforeLast(':', "")
        val port = authority.substringAfterLast(':', "").toIntOrNull()
            ?: return null
        if (!Validation.HOST.matches(host) || port !in 1..65535)
            return null
        return host to port
    }
}
