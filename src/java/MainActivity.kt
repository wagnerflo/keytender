package de.wagnerflo.keytender

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import de.wagnerflo.keytender.notify.Notifier
import de.wagnerflo.keytender.ui.KeyTenderTheme
import de.wagnerflo.keytender.ui.KeyTenderUi
import de.wagnerflo.keytender.work.Scheduler

class MainActivity : ComponentActivity() {
    /** A profile to open, from a notification. */
    private var openAlias by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) {
            // App start: check once (not on rotation). Through
            // WorkManager, so it also notifies.
            Scheduler.checkNow(this)
            openAlias = intent.getStringExtra(Notifier.EXTRA_ALIAS)
        }
        setContent {
            KeyTenderTheme {
                KeyTenderUi(
                    openAlias,
                    onAliasOpened = { openAlias = null },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        openAlias = intent.getStringExtra(Notifier.EXTRA_ALIAS)
    }
}
