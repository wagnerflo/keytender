package de.wagnerflo.keytender.notify

import de.wagnerflo.keytender.core.CheckResult
import de.wagnerflo.keytender.core.Failure
import de.wagnerflo.keytender.core.ProfileCheck
import de.wagnerflo.keytender.data.CertHealth
import de.wagnerflo.keytender.data.NoticeKind
import java.time.Duration

/**
 * One notification, as kind and values; [key] is its tag. [Notifier]
 * turns it into text from the string resources.
 */
data class Notice(
    val key: String,
    val kind: NoticeKind,
    /** The profile to open; null for the role notification. */
    val alias: String?,
    /** Remaining validity, for [NoticeKind.WARNING]. */
    val remaining: Duration? = null,
    /** The profile's last failure; its message is shown as detail. */
    val failure: Failure? = null,
    /** Offer a "Retry" action (renew now). */
    val retry: Boolean,
)

sealed interface NoticeAction {
    /**
     * Post or update; [alert] makes sound/vibration, otherwise the text
     * changes silently.
     */
    data class Show(val notice: Notice, val alert: Boolean) :
        NoticeAction
    data class Cancel(val key: String) : NoticeAction
}

/**
 * What to do with the notifications, and the state to store for next
 * time.
 */
data class NotificationPlan(
    val actions: List<NoticeAction>,
    val notified: Map<String, NoticeKind>,
)

/**
 * Turns a [CheckResult] into notifications (see design.md,
 * "Notifications"). Pure, so the rules can be unit-tested; [Notifier]
 * carries the plan out.
 *
 * - At most one notification per profile (the most severe problem),
 *   plus one for a lost role, which replaces the profile notifications.
 * - An unreachable CA alone does not notify: only once the warning
 *   threshold is reached (or the certificate expired). Lasting errors
 *   notify at once.
 * - A dismissed notification comes back only when its kind gets worse.
 * - A notification whose problem is gone is removed.
 */
object Notices {
    const val ROLE_KEY = "role"

    fun profileKey(alias: String) = "profile:$alias"

    /**
     * @param enabled notifications on in the settings and allowed by
     *   Android
     * @param previous the stored kinds from the last plan
     * @param active the keys currently shown (not dismissed)
     */
    fun plan(
        result: CheckResult,
        enabled: Boolean,
        previous: Map<String, NoticeKind>,
        active: Set<String>,
    ): NotificationPlan {
        val wanted =
            if (enabled)
                noticesFor(result).associateBy { it.key }
            else
                emptyMap()
        val actions = mutableListOf<NoticeAction>()
        val gone = (previous.keys + active) - wanted.keys
        gone.sorted().forEach { actions += NoticeAction.Cancel(it) }
        for ((key, notice) in wanted) {
            val before = previous[key]
            when {
                before == null || notice.kind > before ->
                    actions += NoticeAction.Show(notice, alert = true)
                key in active ->
                    actions += NoticeAction.Show(notice, alert = false)
                // dismissed; stays away until it gets worse
                else -> Unit
            }
        }
        return NotificationPlan(
            actions, wanted.mapValues { it.value.kind })
    }

    fun noticesFor(result: CheckResult): List<Notice> {
        if (result.roleLost) {
            val notice = Notice(
                ROLE_KEY, NoticeKind.ROLE_LOST, null, retry = false)
            return listOf(notice)
        }
        return result.profiles.mapNotNull(::noticeFor)
    }

    private fun noticeFor(p: ProfileCheck): Notice? {
        val a = p.assessment
        val failure = p.lastFailure
        val key = profileKey(p.alias)
        return when {
            p.needsToken
                -> Notice(
                    key, NoticeKind.NEEDS_TOKEN, p.alias,
                    failure = failure, retry = false,
                )
            a.health == CertHealth.EXPIRED
                -> Notice(
                       key, NoticeKind.EXPIRED, p.alias,
                       failure = failure, retry = true,
                   )
            // warn without a failure: due, but nothing has gone wrong.
            a.warn && failure != null
                -> Notice(
                       key, NoticeKind.WARNING, p.alias,
                       remaining = a.remaining,
                       failure = failure,
                       retry = true,
                   )
            failure != null &&
            failure.kind != Failure.Kind.UNREACHABLE &&
            a.health != CertHealth.NO_CERTIFICATE
                -> Notice(
                       key, NoticeKind.FAILING, p.alias,
                       failure = failure, retry = true,
                   )
            else
                -> null
        }
    }
}
