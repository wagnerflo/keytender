package de.wagnerflo.keytender.notify

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import de.wagnerflo.keytender.MainActivity
import de.wagnerflo.keytender.R
import de.wagnerflo.keytender.core.CheckResult
import de.wagnerflo.keytender.core.Failure
import de.wagnerflo.keytender.data.KeyTenderRepository
import de.wagnerflo.keytender.data.NoticeKind
import de.wagnerflo.keytender.data.displayAlias
import de.wagnerflo.keytender.ui.common.failureText

/**
 * Shows what [Notices] planned. One channel, one notification per key
 * (the tag).
 */
class Notifier(private val context: Context) {
    private val manager = NotificationManagerCompat.from(context)

    /**
     * Settings switch and Android's permission (POST_NOTIFICATIONS from
     * Android 13). MissingPermission is suppressed because canPost() is
     * checked per notification.
     */
    @SuppressLint("MissingPermission")
    suspend fun update(
        result: CheckResult,
        repository: KeyTenderRepository,
    ) {
        val settings = repository.currentConfig().settings
        val enabled = settings.notifications && canPost()
        val notified = repository.currentState().notified
        val plan = Notices.plan(result, enabled, notified, activeKeys())
        manager.createNotificationChannel(
            NotificationChannelCompat.Builder(
                CHANNEL,
                NotificationManagerCompat.IMPORTANCE_DEFAULT,
            )
                .setName(context.getString(R.string.channel_name))
                .setDescription(
                    context.getString(R.string.channel_description))
                .build(),
        )
        for (action in plan.actions) {
            when (action) {
                is NoticeAction.Cancel -> manager.cancel(action.key, ID)
                is NoticeAction.Show -> if (canPost()) {
                    val notice = action.notice
                    manager.notify(
                        notice.key, ID, build(notice, action.alert))
                }
            }
        }
        repository.setNotified(plan.notified)
    }

    /**
     * False without the permission, with the app's notifications off,
     * or with our channel turned off in Android's settings (the
     * app-level check alone still says yes then). A channel not created
     * yet counts as allowed.
     */
    fun canPost(): Boolean {
        val channel = manager.getNotificationChannelCompat(CHANNEL)
        val off = NotificationManagerCompat.IMPORTANCE_NONE
        return manager.areNotificationsEnabled() &&
            channel?.importance != off
    }

    /** Keys of our notifications still shown, i.e. not dismissed. */
    fun activeKeys(): Set<String> =
        context.getSystemService(NotificationManager::class.java)
            .activeNotifications
            .filter { it.id == ID }
            .mapNotNullTo(HashSet()) { it.tag }

    private fun build(notice: Notice, alert: Boolean): Notification {
        val res = context.resources
        val name = notice.alias?.let(::displayAlias).orEmpty()
        val error = notice.failure?.let { context.failureText(it) }
        val title = when (notice.kind) {
            NoticeKind.ROLE_LOST ->
                res.getString(R.string.notice_role_lost_title)
            NoticeKind.NEEDS_TOKEN ->
                res.getString(R.string.notice_needs_token_title, name)
            NoticeKind.EXPIRED ->
                res.getString(R.string.notice_expired_title, name)
            NoticeKind.WARNING -> {
                val remaining = notice.remaining
                val days = remaining?.toDays()?.toInt() ?: 0
                val hours = remaining?.toHours()?.toInt() ?: 0
                when {
                    remaining == null ->
                        res.getString(
                            R.string.notice_expires_soon, name)
                    days >= 1 ->
                        res.getQuantityString(
                            R.plurals.notice_expires_days,
                            days, name, days,
                        )
                    hours >= 1 ->
                        res.getQuantityString(
                            R.plurals.notice_expires_hours,
                            hours, name, hours,
                        )
                    else ->
                        res.getString(
                            R.string.notice_expires_within_hour, name)
                }
            }
            NoticeKind.FAILING ->
                res.getString(R.string.notice_failing_title, name)
        }
        val text = when (notice.kind) {
            NoticeKind.ROLE_LOST ->
                res.getString(R.string.notice_role_lost_text)
            NoticeKind.NEEDS_TOKEN -> when {
                notice.failure?.kind == Failure.Kind.RENEWAL_REFUSED ->
                    res.getString(R.string.notice_renewal_refused)
                error != null -> error
                else -> res.getString(R.string.notice_enroll_again)
            }
            NoticeKind.EXPIRED ->
                if (error == null)
                    res.getString(R.string.notice_expired_text)
                else
                    res.getString(
                        R.string.notice_expired_text_error, error)
            NoticeKind.WARNING ->
                res.getString(R.string.notice_keeps_failing, error)
            NoticeKind.FAILING -> error.orEmpty()
        }
        return NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setContentIntent(openApp(notice))
            .setOnlyAlertOnce(!alert)
            .apply {
                if (notice.retry && notice.alias != null) {
                    val intent =
                        Intent(context, RetryReceiver::class.java)
                            .setAction(RetryReceiver.ACTION)
                            .putExtra(EXTRA_ALIAS, notice.alias)
                    val retry = PendingIntent.getBroadcast(
                        context, notice.key.hashCode(), intent,
                        PENDING_FLAGS,
                    )
                    val label = context.getString(R.string.retry)
                    addAction(0, label, retry)
                }
            }
            .build()
    }

    private fun openApp(notice: Notice): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .putExtra(EXTRA_ALIAS, notice.alias)
            .addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP,
            )
        return PendingIntent.getActivity(
            context, notice.key.hashCode(), intent, PENDING_FLAGS)
    }

    companion object {
        const val CHANNEL = "problems"
        /** All our notifications share this ID and differ by tag. */
        const val ID = 1
        const val EXTRA_ALIAS = "de.wagnerflo.keytender.ALIAS"
        private const val PENDING_FLAGS =
            PendingIntent.FLAG_IMMUTABLE or
                PendingIntent.FLAG_UPDATE_CURRENT
    }
}
