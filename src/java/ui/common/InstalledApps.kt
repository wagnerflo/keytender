package de.wagnerflo.keytender.ui.common

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.drawable.toBitmap

data class InstalledApp(val packageName: String, val label: String)

/**
 * Names, icons and the launcher list of the installed apps. The app
 * reads them from the PackageManager. Rendering without a device has
 * none, so screenshots provide fixed ones through [LocalInstalledApps].
 */
interface InstalledApps {
    fun label(packageName: String): String

    fun icon(packageName: String): ImageBitmap?

    /** Apps with a launcher entry, by name; without KeyTender. */
    fun launcherApps(): List<InstalledApp>
}

/** Null: the PackageManager's. */
val LocalInstalledApps =
    staticCompositionLocalOf<InstalledApps?> { null }

/** From [LocalInstalledApps], otherwise the PackageManager's. */
@Composable
fun installedApps(): InstalledApps {
    val context = LocalContext.current
    return LocalInstalledApps.current
        ?: remember(context) { PackageManagerApps(context) }
}

private class PackageManagerApps(
    private val context: Context,
) : InstalledApps {
    override fun label(packageName: String) =
        appLabel(context, packageName)

    override fun icon(packageName: String) =
        runCatching {
            context.packageManager.getApplicationIcon(packageName)
                .toBitmap(96, 96)
                .asImageBitmap()
        }.getOrNull()

    // Visible through <queries> in the manifest. The ResolveInfoFlags
    // overload of queryIntentActivities needs API 33.
    @Suppress("DEPRECATION")
    override fun launcherApps(): List<InstalledApp> {
        val intent = Intent(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
        return context.packageManager.queryIntentActivities(intent, 0)
            .map { it.activityInfo.packageName }
            .distinct()
            .filter { it != context.packageName }
            .map { InstalledApp(it, appLabel(context, it)) }
            .sortedBy { it.label.lowercase() }
    }
}
