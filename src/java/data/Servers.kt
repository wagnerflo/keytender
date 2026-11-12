package de.wagnerflo.keytender.data

import de.wagnerflo.keytender.platform.Policies
import java.time.Instant

/**
 * The servers KeyTender suggests when an app is added. Recorded
 * whenever a policy is confirmed (or adopted from Android), so typos
 * from a cancelled dialog never show up. Anchors are not servers.
 */
object Servers {
    /** The least recently used go first beyond this. */
    const val MAX = 50

    /**
     * [servers] with every user entry of [entries] added, used [now].
     */
    fun record(
        servers: List<KnownServer>,
        entries: List<PolicyEntry>,
        now: Instant,
    ): List<KnownServer> =
        merge(servers, entries, now)
            .sortedByDescending { it.lastUsed ?: Instant.MIN }
            .take(MAX)

    /**
     * What can be suggested: the recorded servers plus those in the
     * current policy, which may predate recording.
     */
    fun known(config: Config): List<KnownServer> =
        merge(config.servers, config.policy, null)

    /**
     * Adds the entries' servers and apps; [now] null keeps the times.
     */
    private fun merge(
        servers: List<KnownServer>,
        entries: List<PolicyEntry>,
        now: Instant?,
    ): List<KnownServer> {
        val byHostPort = LinkedHashMap<String, KnownServer>()
        servers.forEach { byHostPort[it.hostPort] = it }
        val userEntries =
            entries.filterNot { Policies.isAnchorHost(it.host) }
        for (e in userEntries) {
            val old =
                byHostPort[e.hostPort] ?: KnownServer(e.host, e.port)
            byHostPort[e.hostPort] = old.copy(
                packageNames = (old.packageNames + e.packageName)
                    .distinct(),
                lastUsed = now ?: old.lastUsed,
            )
        }
        return byHostPort.values.toList()
    }

    /**
     * [servers] plus [unsaved] ones (entries of a draft not yet
     * confirmed by Android); these count as the most recent and are not
     * stored.
     */
    fun withUnsaved(
        servers: List<KnownServer>,
        unsaved: List<KnownServer>,
    ): List<KnownServer> {
        val byHostPort = LinkedHashMap<String, KnownServer>()
        val newest = unsaved.map { it.copy(lastUsed = Instant.MAX) }
        for (s in newest + servers) {
            val old = byHostPort[s.hostPort]
            byHostPort[s.hostPort] = old?.copy(
                packageNames = (old.packageNames + s.packageNames)
                    .distinct(),
            ) ?: s
        }
        return byHostPort.values.toList()
    }

    /**
     * True while the current policy uses it; such a server cannot be
     * forgotten.
     */
    fun inPolicy(
        server: KnownServer,
        policy: List<PolicyEntry>,
    ): Boolean =
        policy.any { it.hostPort == server.hostPort }

    /**
     * Suggestions for the server field: those whose host:port contains
     * [input] (ignoring case), without an exact match; servers used
     * with [packageName] first, then the most recently used.
     */
    fun suggest(
        servers: List<KnownServer>,
        packageName: String?,
        input: String,
        limit: Int = 4,
    ): List<KnownServer> {
        val q = input.trim().lowercase()
        val sameApp = compareByDescending<KnownServer> {
            packageName != null && packageName in it.packageNames
        }
        return servers
            .filter { q in it.hostPort && it.hostPort != q }
            .sortedWith(
                sameApp.thenByDescending { it.lastUsed ?: Instant.MIN })
            .take(limit)
    }
}
