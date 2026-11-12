package de.wagnerflo.keytender.core

import de.wagnerflo.keytender.ca.CaException
import de.wagnerflo.keytender.data.Assessment
import de.wagnerflo.keytender.data.ErrorInfo
import de.wagnerflo.keytender.data.PolicyEntry
import de.wagnerflo.keytender.data.Problem
import de.wagnerflo.keytender.data.Profile
import de.wagnerflo.keytender.platform.PlatformException
import java.security.cert.X509Certificate
import java.time.Instant

/** An app and host:port that should get a profile's certificate. */
data class AppTarget(
    val packageName: String,
    val host: String,
    val port: Int,
)

/**
 * Why an operation failed, in a form UI and worker can act on.
 * [message] may be stored, logged and notified. [serverMessage] is the
 * CA's own error text (see CaException): only for showing once, so it
 * is never stored, logged or notified.
 */
data class Failure(
    val kind: Kind,
    val message: String,
    val serverMessage: String? = null,
) {
    enum class Kind {
        // From the CA (see CaException)
        UNREACHABLE, UNTRUSTED, REJECTED, RENEWAL_REFUSED, SERVER_ERROR,
        // From the platform (see PlatformException)
        ROLE_MISSING, KEY_MISSING, NOT_IN_POLICY, PLATFORM,
        /** There is a key but no certificate to renew: enroll first. */
        NO_CERTIFICATE,
        /**
         * KeyTender was interrupted before it got a certificate; the
         * token is lost.
         */
        INTERRUPTED,
    }

    companion object {
        fun of(e: Exception): Failure =
            Failure(
                when (e) {
                    is CaException.Unreachable -> Kind.UNREACHABLE
                    is CaException.Untrusted -> Kind.UNTRUSTED
                    is CaException.Rejected -> Kind.REJECTED
                    is CaException.RenewalRefused ->
                        Kind.RENEWAL_REFUSED
                    is CaException.ServerError -> Kind.SERVER_ERROR
                    is PlatformException.RoleMissing ->
                        Kind.ROLE_MISSING
                    is PlatformException.KeyMissing -> Kind.KEY_MISSING
                    is PlatformException.AliasNotInPolicy ->
                        Kind.NOT_IN_POLICY
                    else -> Kind.PLATFORM
                },
                e.message ?: e.javaClass.simpleName,
                (e as? CaException)?.serverMessage,
            )
    }
}

/**
 * A stored last error as [Failure]; an unknown kind (from another app
 * version) counts as a platform error.
 */
fun ErrorInfo.toFailure(): Failure {
    val known = Failure.Kind.entries.find { it.name == kind }
    return Failure(known ?: Failure.Kind.PLATFORM, message)
}

sealed interface Outcome {
    data object Done : Outcome
    data class Failed(val failure: Failure) : Outcome
    /** Unusable input or a profile gone meanwhile; nothing was sent. */
    data class Invalid(val problems: List<Problem>) : Outcome
}

/** Wizard step 1. */
sealed interface RootCheck {
    data class Ok(val root: X509Certificate) : RootCheck
    data class Invalid(val problems: List<Problem>) : RootCheck
    data class Failed(val failure: Failure) : RootCheck
}

/** Result of a `prepare…` call. */
sealed interface Prepared {
    data class Ready(val change: RoleChange) : Prepared
    /**
     * Input problems, shown next to the fields; nothing was sent
     * anywhere.
     */
    data class Invalid(val problems: List<Problem>) : Prepared
    data class Failed(val failure: Failure) : Prepared
}

/**
 * A change that needs the role dialog. The UI builds the intent with
 * `roleRequestIntent(context, entries, managedAliases)` and calls
 * `KeyTenderCore.confirm` only after RESULT_OK.
 */
sealed class RoleChange {
    /** The complete new app policy (without anchors). */
    abstract val entries: List<PolicyEntry>

    /**
     * All aliases that must stay in the policy; those without an app
     * entry get an anchor.
     */
    abstract val managedAliases: Set<String>

    /**
     * Whether the role was held when the change was prepared; for the
     * log.
     */
    internal abstract val roleWasHeld: Boolean

    class NewProfile internal constructor(
        val profile: Profile,
        val root: X509Certificate,
        override val entries: List<PolicyEntry>,
        override val managedAliases: Set<String>,
        override val roleWasHeld: Boolean,
        internal val token: String,
        internal val sans: List<String>,
    ) : RoleChange() {
        // never the token
        override fun toString() = "NewProfile(${profile.alias})"
    }

    class Policy internal constructor(
        override val entries: List<PolicyEntry>,
        override val managedAliases: Set<String>,
        override val roleWasHeld: Boolean,
    ) : RoleChange() {
        override fun toString() = "Policy(${entries.size} entries)"
    }

    class DeleteProfile internal constructor(
        val alias: String,
        override val entries: List<PolicyEntry>,
        override val managedAliases: Set<String>,
        override val roleWasHeld: Boolean,
    ) : RoleChange() {
        override fun toString() = "DeleteProfile($alias)"
    }
}

/**
 * What `KeyTenderCore.check` found; the worker turns this into
 * notifications.
 */
data class CheckResult(
    /** The role is not held although profiles exist. */
    val roleLost: Boolean,
    val profiles: List<ProfileCheck>,
    /**
     * The earliest automatic retry after a failed renewal; null if none
     * is pending.
     */
    val nextAttempt: Instant? = null,
)

data class ProfileCheck(
    val alias: String,
    /** After a renewal in this check, if any. */
    val assessment: Assessment,
    val renewed: Boolean,
    /** The renewal attempted in this check failed. */
    val failure: Failure?,
    /**
     * Only a new token helps (renewal refused, or the key was lost).
     */
    val needsToken: Boolean,
    /**
     * The profile's last error, also when this check made no attempt
     * (e.g. waiting for the backoff); null after a success.
     */
    val lastFailure: Failure? = failure,
)
