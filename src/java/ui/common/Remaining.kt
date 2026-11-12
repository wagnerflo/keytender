package de.wagnerflo.keytender.ui.common

import java.time.Duration

/**
 * "18 of 30 days left", in a unit that fits the certificate's lifetime:
 * days from two days on, then hours, then minutes (test certificates).
 */
data class Remaining(
    val left: Long,
    val total: Long,
    val unit: Unit,
    val fraction: Float,
) {
    enum class Unit { DAYS, HOURS, MINUTES }

    companion object {
        /** Null without both values. */
        fun of(remaining: Duration?, lifetime: Duration?): Remaining? {
            if (remaining == null || lifetime == null)
                return null
            if (lifetime <= Duration.ZERO)
                return null
            val left = maxOf(remaining, Duration.ZERO)
            val unit = when {
                lifetime >= Duration.ofDays(2) -> Unit.DAYS
                lifetime >= Duration.ofHours(2) -> Unit.HOURS
                else -> Unit.MINUTES
            }
            fun count(d: Duration) =
                when (unit) {
                    Unit.DAYS -> d.toDays()
                    Unit.HOURS -> d.toHours()
                    Unit.MINUTES -> d.toMinutes()
                }
            val ratio = left.toMillis().toDouble() / lifetime.toMillis()
            val fraction = ratio.coerceIn(0.0, 1.0).toFloat()
            return Remaining(
                count(left), count(lifetime), unit, fraction)
        }
    }
}
