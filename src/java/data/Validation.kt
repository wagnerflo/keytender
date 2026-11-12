package de.wagnerflo.keytender.data

import de.wagnerflo.keytender.platform.Policies
import java.net.URI
import java.net.URISyntaxException

/**
 * One problem with what the user entered, as kind and values. The UI
 * turns it into text from the string resources; [toString] is enough
 * for exceptions.
 */
sealed interface Problem {
    // Profile
    data object AliasInvalid : Problem
    data object CommonNameEmpty : Problem
    data object FingerprintInvalid : Problem
    data object RenewOutOfRange : Problem
    data object WarnOutOfRange : Problem
    data object WarnNotBeforeRenew : Problem
    data object CaUrlInvalid : Problem
    data object CaUrlNotHttps : Problem
    data object CaUrlNoHost : Problem

    // Policy; [where] is "package host:port"
    data class PackageInvalid(val where: String) : Problem
    data class HostInvalid(val where: String) : Problem
    data class HostReserved(val where: String) : Problem
    data class PortInvalid(val where: String) : Problem
    data class NoSuchProfile(val where: String, val alias: String) :
        Problem
    data class ListedTwice(val where: String) : Problem

    // Settings
    data object IntervalOutOfRange : Problem

    // Token
    data object NotAToken : Problem
    data object TokenWithoutSubject : Problem
    data class TokenForOtherCn(
        val subject: String,
        val commonName: String,
    ) : Problem
    data object TokenExpired : Problem

    // Profiles
    /** Deleted while the operation waited for its turn. */
    data object ProfileGone : Problem
    data object ProfileExists : Problem
}

class InvalidDataException(val problems: List<Problem>) :
    IllegalArgumentException(problems.joinToString("; "))

/**
 * Checks before anything is stored. Each function returns the problems
 * found; empty means valid.
 */
object Validation {
    /** A host name label (see aliasFromCommonName). */
    private val ALIAS = Regex(
        "[a-z0-9]([a-z0-9-]{0,${MAX_ALIAS_LENGTH - 2}}[a-z0-9])?")
    private val FINGERPRINT = Regex("""[0-9a-f]{64}""")
    private const val IDENTIFIER = """[A-Za-z][A-Za-z0-9_]*"""
    private val PACKAGE = Regex("""$IDENTIFIER(\.$IDENTIFIER)+""")
    private const val LABEL = """[a-z0-9]([a-z0-9-]*[a-z0-9])?"""
    internal val HOST = Regex("""$LABEL(\.$LABEL)*""")

    const val MAX_THRESHOLD_DAYS = 365
    const val MAX_CHECK_INTERVAL_HOURS = 24 * 7

    fun profile(p: Profile): List<Problem> =
        buildList {
            if (!ALIAS.matches(p.alias))
                add(Problem.AliasInvalid)
            if (p.commonName.isBlank())
                add(Problem.CommonNameEmpty)
            if (!FINGERPRINT.matches(p.rootFingerprint))
                add(Problem.FingerprintInvalid)
            if (p.renewBeforeDays !in 1..MAX_THRESHOLD_DAYS)
                add(Problem.RenewOutOfRange)
            if (p.warnBeforeDays !in 0..MAX_THRESHOLD_DAYS)
                add(Problem.WarnOutOfRange)
            // The warning means "renewal keeps failing", so it must
            // come after renewal starts.
            if (p.warnBeforeDays >= p.renewBeforeDays)
                add(Problem.WarnNotBeforeRenew)
            val uri =
                try {
                    URI(p.caUrl)
                } catch (e: URISyntaxException) {
                    null
                }
            when {
                uri == null -> Problem.CaUrlInvalid
                uri.scheme != "https" -> Problem.CaUrlNotHttps
                uri.host.isNullOrEmpty() -> Problem.CaUrlNoHost
                else -> null
            }?.let(::add)
        }

    /** [aliases]: the aliases of all existing profiles. */
    fun policy(
        entries: List<PolicyEntry>,
        aliases: Set<String>,
    ): List<Problem> =
        buildList {
            for (e in entries) {
                val where = "${e.packageName} ${e.hostPort}"
                if (!PACKAGE.matches(e.packageName))
                    add(Problem.PackageInvalid(where))
                if (!HOST.matches(e.host))
                    add(Problem.HostInvalid(where))
                if (Policies.isAnchorHost(e.host))
                    add(Problem.HostReserved(where))
                if (e.port !in 1..65535)
                    add(Problem.PortInvalid(where))
                // An alias without a key in the policy crashes KeyChain
                // (see design.md).
                if (e.alias !in aliases)
                    add(Problem.NoSuchProfile(where, e.alias))
            }
            entries.groupBy { Triple(it.packageName, it.host, it.port) }
                .filterValues { it.size > 1 }
                .keys.forEach { (pkg, host, port) ->
                    add(Problem.ListedTwice("$pkg $host:$port"))
                }
        }

    fun settings(s: Settings): List<Problem> =
        buildList {
            if (s.checkIntervalHours !in 1..MAX_CHECK_INTERVAL_HOURS)
                add(Problem.IntervalOutOfRange)
        }

    fun requireValid(problems: List<Problem>) {
        if (problems.isNotEmpty())
            throw InvalidDataException(problems)
    }
}
