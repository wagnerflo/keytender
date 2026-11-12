package de.wagnerflo.keytender.data

import java.time.Duration
import java.time.Instant

/**
 * The status chip on the overview: Valid, Renewal due, Error, Expired.
 */
enum class CertHealth {
    NO_CERTIFICATE, VALID, RENEWAL_DUE, ERROR, EXPIRED,
}

data class Assessment(
    val health: CertHealth,
    /** The worker should try to renew now. */
    val renewalDue: Boolean,
    /** The warning threshold is reached: notify. */
    val warn: Boolean,
    /** Null without a certificate; zero once expired. */
    val remaining: Duration?,
    /** notBefore to notAfter, for the progress bar; null if unknown. */
    val lifetime: Duration?,
)

object Thresholds {
    /**
     * Evaluates a profile's certificate at [now].
     *
     * An expired certificate is still "renewal due": step-ca renews it
     * with a renew token if the provisioner allows renewal after
     * expiry. Whether it does is only known after asking; if it
     * refuses, the profile needs a new token ([CertStatus.needsToken])
     * and is no longer due. `warn` stays false: expiry has its own
     * notification.
     */
    fun assess(
        profile: Profile,
        status: CertStatus?,
        now: Instant,
    ): Assessment {
        val notAfter = status?.notAfter ?: return Assessment(
            CertHealth.NO_CERTIFICATE,
            renewalDue = false,
            warn = false,
            remaining = null,
            lifetime = null,
        )
        val lifetime =
            status.notBefore?.let { Duration.between(it, notAfter) }
        val remaining = Duration.between(now, notAfter)

        if (remaining <= Duration.ZERO) {
            return Assessment(
                CertHealth.EXPIRED,
                renewalDue = !status.needsToken,
                warn = false,
                remaining = Duration.ZERO,
                lifetime = lifetime,
            )
        }

        val renewalDue = remaining <= renewThreshold(profile, lifetime)
        val warn = remaining <= warnThreshold(profile, lifetime)
        val health = when {
            status.lastError != null -> CertHealth.ERROR
            renewalDue -> CertHealth.RENEWAL_DUE
            else -> CertHealth.VALID
        }
        return Assessment(health, renewalDue, warn, remaining, lifetime)
    }

    /**
     * The profile's "renew from" threshold, but at most two thirds of
     * the certificate's lifetime. The CA decides the lifetime: if it
     * issues shorter certificates than the threshold assumes, every
     * fresh certificate would be "due" at once and the worker would
     * renew on every check. With the example setup (30 days, renew
     * from 20) the cap does not apply.
     */
    fun renewThreshold(
        profile: Profile,
        lifetime: Duration?,
    ): Duration {
        val configured =
            Duration.ofDays(profile.renewBeforeDays.toLong())
        if (lifetime == null || lifetime <= Duration.ZERO)
            return configured
        return minOf(configured, lifetime * 2 / 3)
    }

    /**
     * The profile's "warn from" threshold, capped in the same
     * proportion as [renewThreshold], so the warning always comes after
     * renewal starts.
     */
    fun warnThreshold(
        profile: Profile,
        lifetime: Duration?,
    ): Duration =
        renewThreshold(profile, lifetime) *
            profile.warnBeforeDays.toLong() /
            profile.renewBeforeDays.toLong()
}
