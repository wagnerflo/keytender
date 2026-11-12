package de.wagnerflo.keytender.notify

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import de.wagnerflo.keytender.work.Scheduler

/** The "Retry" action of a notification: renew now, in a worker. */
class RetryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION)
            return
        val alias =
            intent.getStringExtra(Notifier.EXTRA_ALIAS) ?: return
        Scheduler.renewNow(context, alias)
    }

    companion object {
        const val ACTION = "de.wagnerflo.keytender.RETRY"
    }
}
