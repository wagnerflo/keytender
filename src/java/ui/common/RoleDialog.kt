package de.wagnerflo.keytender.ui.common

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import de.wagnerflo.keytender.core.RoleChange
import de.wagnerflo.keytender.platform.roleRequestIntent

/**
 * The role dialog for a prepared [RoleChange]. Lives in a ViewModel, so
 * the pending change survives rotation; the screen shows the dialog
 * with [RoleDialogEffect] and the ViewModel applies the change in its
 * result handler via [finish].
 */
class RoleDialogState {
    /** Set by [start] until the screen has launched the dialog. */
    var toLaunch by mutableStateOf<RoleChange?>(null)
        private set

    private var pending: RoleChange? = null

    fun start(change: RoleChange) {
        pending = change
        toLaunch = change
    }

    internal fun launched() {
        toLaunch = null
    }

    /**
     * The change to confirm with the core, or null if the dialog was
     * cancelled. Null although it was [confirmed] means that the app
     * was restarted during the dialog: Android has the new policy, and
     * the next check adopts it.
     */
    fun finish(confirmed: Boolean): RoleChange? {
        val change = pending
        pending = null
        return change.takeIf { confirmed }
    }
}

/**
 * Launches the system dialog when [state] asks for it; [onResult] gets
 * whether the user confirmed.
 */
@Composable
fun RoleDialogEffect(
    state: RoleDialogState,
    onResult: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()) {
        onResult(it.resultCode == Activity.RESULT_OK)
    }
    val change = state.toLaunch
    LaunchedEffect(change) {
        if (change != null) {
            state.launched()
            launcher.launch(
                roleRequestIntent(
                    context, change.entries, change.managedAliases),
            )
        }
    }
}
