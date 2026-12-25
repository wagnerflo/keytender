package de.wagnerflo.keytender.ui.settings

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.wagnerflo.keytender.KeyTenderApp
import de.wagnerflo.keytender.R
import de.wagnerflo.keytender.data.WorkerRun
import de.wagnerflo.keytender.ui.AppNavigation
import de.wagnerflo.keytender.ui.KeyTenderScaffold
import de.wagnerflo.keytender.ui.common.appInfoIntent
import de.wagnerflo.keytender.ui.common.durationText
import de.wagnerflo.keytender.ui.common.formatInstant
import de.wagnerflo.keytender.ui.common.hasLocalNetworkAccess
import de.wagnerflo.keytender.ui.common.rememberAllowLocalNetwork
import de.wagnerflo.keytender.ui.common.rememberAllowNotifications
import java.time.Instant

@Composable
fun SettingsScreen(
    nav: AppNavigation,
    vm: SettingsViewModel = viewModel(),
) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val runs by vm.runs.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val app = context.applicationContext as KeyTenderApp
    // What Android allows can change in its settings; read again on
    // every resume.
    var resumes by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        resumes++
        onPauseOrDispose { }
    }
    val androidAllowsNotifications =
        remember(resumes) { app.notifier.canPost() }
    val localNetwork =
        remember(resumes) { hasLocalNetworkAccess(context) }
    val allowLocalNetwork = rememberAllowLocalNetwork { resumes++ }
    val batteryExempt = remember(resumes) {
        context.getSystemService(PowerManager::class.java)
            .isIgnoringBatteryOptimizations(context.packageName)
    }
    // "Allow background usage" off (App battery usage: Restricted): no
    // background jobs at all.
    val backgroundRestricted = remember(resumes) {
        context.getSystemService(ActivityManager::class.java)
            .isBackgroundRestricted
    }
    val askAndroid = rememberAllowNotifications { resumes++ }
    var intervalOpen by rememberSaveable { mutableStateOf(false) }
    val type = MaterialTheme.typography
    val colors = MaterialTheme.colorScheme

    KeyTenderScaffold(
        title = stringResource(R.string.settings),
        nav = nav,
        onBack = nav::back,
    ) { padding ->
        val s = settings ?: return@KeyTenderScaffold
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Background check
            Section(stringResource(R.string.settings_check))
            Column(
                Modifier
                    .fillMaxWidth()
                    .clickable { intervalOpen = true },
            ) {
                Text(
                    stringResource(R.string.check_interval),
                    style = type.bodyLarge,
                )
                Text(
                    intervalText(s.checkIntervalHours),
                    style = type.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
            }

            // Local network
            // Only Android 17 asks for it.
            if (Build.VERSION.SDK_INT >= 37) {
                Section(stringResource(R.string.local_network))
                Text(
                    stringResource(
                        if (localNetwork) R.string.local_network_allowed
                        else R.string.local_network_denied,
                    ),
                    style = type.bodyLarge,
                    color =
                        if (localNetwork)
                            colors.onSurface
                        else
                            colors.error,
                )
                if (!localNetwork)
                    OutlinedButton(onClick = allowLocalNetwork) {
                        Text(stringResource(R.string.allow))
                    }
            }

            // Notifications
            Section(stringResource(R.string.settings_notifications))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        stringResource(R.string.notifications),
                        style = type.bodyLarge,
                    )
                    Text(
                        stringResource(R.string.notifications_text),
                        style = type.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
                Switch(checked = s.notifications, onCheckedChange = {
                    vm.setNotifications(it)
                    if (it && !androidAllowsNotifications)
                        askAndroid()
                })
            }
            if (s.notifications && !androidAllowsNotifications) {
                Text(
                    stringResource(R.string.notifications_blocked),
                    color = colors.error,
                    style = type.bodyMedium,
                )
                OutlinedButton(onClick = askAndroid) {
                    Text(stringResource(R.string.allow))
                }
            }

            // Battery
            Section(stringResource(R.string.settings_battery))
            when {
                backgroundRestricted -> Text(
                    stringResource(R.string.battery_restricted),
                    style = type.bodyLarge,
                    color = colors.error,
                )
                batteryExempt -> Text(
                    stringResource(R.string.battery_exempt),
                    style = type.bodyLarge,
                )
                else -> Text(
                    stringResource(R.string.battery_optimized),
                    style = type.bodyLarge,
                )
            }
            Text(
                stringResource(R.string.battery_text),
                style = type.bodyMedium,
                color = colors.onSurfaceVariant,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // The dialog only switches Optimized to Unrestricted;
                // "Restricted" is undone in App info.
                if (!batteryExempt && !backgroundRestricted)
                    OutlinedButton(
                        onClick = { requestBatteryExemption(context) },
                    ) { Text(stringResource(R.string.battery_allow)) }
                // Going back to "optimized" has no direct dialog; it is
                // in App info.
                TextButton(
                    onClick = {
                        context.startActivity(
                            appInfoIntent(context.packageName))
                    },
                ) {
                    Text(stringResource(R.string.app_info))
                }
            }

            // Background runs
            Section(stringResource(R.string.settings_runs))
            Runs(runs.orEmpty())

            val version = remember {
                context.packageManager
                    .getPackageInfo(context.packageName, 0)
                    .versionName ?: "?"
            }
            AboutSection(version)
        }

        if (intervalOpen) {
            IntervalDialog(
                s.checkIntervalHours,
                onDismiss = { intervalOpen = false },
            ) {
                intervalOpen = false
                vm.setInterval(it)
            }
        }
    }
}

private const val SOURCE_URL = "https://github.com/wagnerflo/keytender"

/**
 * Version, licenses and the source code. On its own so screenshots can
 * render it with a given [version].
 */
@Composable
internal fun AboutSection(version: String) {
    val context = LocalContext.current
    Section(stringResource(R.string.settings_about))
    Text(
        stringResource(R.string.about_version, version),
        style = MaterialTheme.typography.bodyLarge,
    )
    Text(
        stringResource(R.string.about_licenses),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    TextButton(onClick = {
        val view = Intent(Intent.ACTION_VIEW, SOURCE_URL.toUri())
        context.startActivity(view)
    }) {
        Text(stringResource(R.string.source_code))
    }
}

@Composable
private fun Runs(runs: List<WorkerRun>) {
    val type = MaterialTheme.typography
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val summary = summarizeRuns(runs, Instant.now())
    if (summary.count == 0) {
        Text(
            stringResource(R.string.runs_none),
            style = type.bodyMedium,
        )
        return
    }
    Text(
        pluralStringResource(
            R.plurals.runs_summary,
            summary.count,
            summary.count,
            formatInstant(summary.since!!),
        ),
        style = type.bodyMedium,
    )
    Text(
        stringResource(
            R.string.runs_longest_gap,
            durationText(summary.longestGap!!),
        ),
        style = type.bodyMedium,
    )
    runs.takeLast(5).asReversed().forEach {
        Text(
            "${formatInstant(it.at)}  ${it.job}",
            style = type.bodySmall,
            color = muted,
        )
    }
    Text(
        stringResource(R.string.runs_text),
        style = type.bodyMedium,
        color = muted,
    )
}

@Composable
private fun IntervalDialog(
    current: Int,
    onDismiss: () -> Unit,
    onChoose: (Int) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.check_interval)) },
        text = {
            Column {
                SettingsViewModel.INTERVALS.forEach { h ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { onChoose(h) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = h == current,
                            onClick = { onChoose(h) },
                        )
                        Text(intervalText(h))
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
private fun Section(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(top = 8.dp),
    )
    HorizontalDivider()
}

@Composable
private fun intervalText(hours: Int): String =
    pluralStringResource(R.plurals.every_hours, hours, hours)

/**
 * Android's dialog "Let app always run in background?" (needs
 * REQUEST_IGNORE_BATTERY_OPTIMIZATIONS in the manifest, granted at
 * install). Falls back to the list of all apps if a system has no such
 * dialog.
 *
 * The lint check is suppressed because KeyTender is not distributed via
 * Google Play, whose policy restricts this.
 */
@SuppressLint("BatteryLife")
private fun requestBatteryExemption(context: Context) {
    val direct = Intent(
        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
        Uri.fromParts("package", context.packageName, null),
    )
    try {
        context.startActivity(direct)
    } catch (e: ActivityNotFoundException) {
        val list =
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        context.startActivity(list)
    }
}
