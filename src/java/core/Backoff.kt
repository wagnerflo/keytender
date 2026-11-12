package de.wagnerflo.keytender.core

import de.wagnerflo.keytender.data.times
import java.time.Duration

/**
 * Retry delay after failed renewals: 15 min, doubling, at most [cap]
 * (the check interval). [failures]: failed attempts in a row, including
 * the one just made (≥ 1).
 */
fun backoffDelay(failures: Int, cap: Duration): Duration {
    require(failures >= 1) { "failures must be at least 1" }
    // 15 min · 2^20 is far beyond any cap; stop doubling there to
    // avoid overflow.
    val doubled =
        Duration.ofMinutes(15) * (1L shl minOf(failures - 1, 20))
    return minOf(doubled, cap)
}
