package de.wagnerflo.keytender.ui.common

import android.content.Intent
import android.net.Uri
import android.provider.Settings

/** Android's App info page for [packageName]. */
fun appInfoIntent(packageName: String): Intent =
    Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", packageName, null),
    )
