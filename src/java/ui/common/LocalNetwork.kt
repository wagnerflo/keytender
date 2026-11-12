package de.wagnerflo.keytender.ui.common

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit

/**
 * Android 17 (target 37): apps need ACCESS_LOCAL_NETWORK (group "Nearby
 * devices") to reach hosts on the LAN, such as a step-ca at home. The
 * name is spelled out: it is a constant only from API 37 on.
 */
const val LOCAL_NETWORK_PERMISSION =
    "android.permission.ACCESS_LOCAL_NETWORK"

/** True below Android 17, where no permission is needed. */
fun hasLocalNetworkAccess(context: Context): Boolean =
    Build.VERSION.SDK_INT < 37 ||
        context.checkSelfPermission(LOCAL_NETWORK_PERMISSION) ==
        PackageManager.PERMISSION_GRANTED

/**
 * "Allow" for the local network: Android's permission dialog. Only if
 * KeyTender asked before and Android would no longer show the dialog
 * (denied for good, e.g. twice, or revoked in the settings and denied
 * again) does a tap open the app's settings instead; never right after
 * the user said no. [onResult] gets whether access is granted now.
 */
@Composable
fun rememberAllowLocalNetwork(onResult: (Boolean) -> Unit): () -> Unit {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()) { onResult(it) }
    return {
        val prefs =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // Android would no longer show its dialog.
        val deniedForGood = prefs.getBoolean(ASKED, false) &&
            activity?.shouldShowRequestPermissionRationale(
                LOCAL_NETWORK_PERMISSION) == false
        when {
            hasLocalNetworkAccess(context) -> onResult(true)
            deniedForGood -> {
                val appInfo = appInfoIntent(context.packageName)
                context.startActivity(appInfo)
            }
            else -> {
                prefs.edit { putBoolean(ASKED, true) }
                launcher.launch(LOCAL_NETWORK_PERMISSION)
            }
        }
    }
}

/**
 * Whether KeyTender asked before: without that, "no rationale" also
 * means "never asked".
 */
private const val PREFS = "permissions"
private const val ASKED = "localNetworkAsked"
