package de.wagnerflo.keytender.ui.common

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.wagnerflo.keytender.KeyTenderApp
import de.wagnerflo.keytender.R
import de.wagnerflo.keytender.core.AppTarget
import de.wagnerflo.keytender.data.KnownServer
import de.wagnerflo.keytender.data.Servers
import de.wagnerflo.keytender.data.displayAlias
import de.wagnerflo.keytender.platform.Policies
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class InstalledApp(val packageName: String, val label: String)

/**
 * Apps with a launcher entry (visible through `<queries>` in the
 * manifest), by name; without KeyTender.
 */
@Suppress("DEPRECATION")   // the ResolveInfoFlags overload needs API 33
fun launcherApps(context: Context): List<InstalledApp> {
    val intent = Intent(Intent.ACTION_MAIN)
        .addCategory(Intent.CATEGORY_LAUNCHER)
    return context.packageManager.queryIntentActivities(intent, 0)
        .map { it.activityInfo.packageName }
        .distinct()
        .filter { it != context.packageName }
        .map { InstalledApp(it, appLabel(context, it)) }
        .sortedBy { it.label.lowercase() }
}

@Composable
fun AppIcon(packageName: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val bitmap = remember(packageName) {
        runCatching {
            context.packageManager.getApplicationIcon(packageName)
                .toBitmap(96, 96)
                .asImageBitmap()
        }.getOrNull()
    }
    if (bitmap != null) {
        Image(bitmap, null, modifier.size(40.dp))
    } else {
        Spacer(modifier.size(40.dp))
    }
}

/** Icon, name and a second line (package name or host:port). */
@Composable
fun AppRow(
    packageName: String,
    label: String,
    detail: String,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit = {},
) {
    Row(
        modifier.padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AppIcon(packageName)
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            Text(
                detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        trailing()
    }
}

/**
 * Choose an installed app (searchable), then the server it connects to
 * and, with [aliases], the certificate it gets (the wizard passes none:
 * its new profile). Servers from earlier policies and the [unsaved]
 * targets of the screen's draft are suggested under the server field.
 * Only the format is checked here; the core validates the policy.
 */
@Composable
fun TargetDialog(
    aliases: List<String>? = null,
    unsaved: List<AppTarget> = emptyList(),
    onDismiss: () -> Unit,
    onAdd: (AppTarget, String?) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var hostPort by rememberSaveable { mutableStateOf("") }
    var alias by rememberSaveable {
        mutableStateOf(aliases?.singleOrNull())
    }
    val parsed = Policies.parseHostPort(hostPort)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.add_app)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val pkg = selected
                if (pkg == null) {
                    AppPicker(
                        query,
                        onQuery = { query = it },
                        onSelect = { selected = it },
                    )
                } else {
                    SelectedApp(pkg, onChange = { selected = null })
                    ServerField(
                        hostPort,
                        valid = parsed != null,
                        packageName = pkg,
                        unsaved = unsaved,
                        onChange = { hostPort = it },
                    )
                    if (aliases != null)
                        AliasChoice(aliases, alias) { alias = it }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val (host, port) = parsed!!
                    onAdd(AppTarget(selected!!, host, port), alias)
                },
                enabled = selected != null && parsed != null &&
                    (aliases == null || alias != null),
            ) { Text(stringResource(R.string.add)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

/** The searchable list of installed apps. */
@Composable
private fun AppPicker(
    query: String,
    onQuery: (String) -> Unit,
    onSelect: (String) -> Unit,
) {
    val context = LocalContext.current
    val apps by produceState<List<InstalledApp>?>(null) {
        value = withContext(Dispatchers.IO) { launcherApps(context) }
    }
    OutlinedTextField(
        value = query,
        onValueChange = onQuery,
        label = { Text(stringResource(R.string.search_apps)) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    val list = apps
    if (list == null) {
        CircularProgressIndicator()
        return
    }
    val q = query.trim().lowercase()
    val shown = list.filter {
        q.isEmpty() ||
            q in it.label.lowercase() ||
            q in it.packageName.lowercase()
    }
    LazyColumn(Modifier.heightIn(max = 320.dp)) {
        items(shown, key = { it.packageName }) { app ->
            AppRow(
                app.packageName,
                app.label,
                app.packageName,
                Modifier
                    .fillMaxWidth()
                    .clickable { onSelect(app.packageName) },
            )
        }
    }
}

@Composable
private fun SelectedApp(packageName: String, onChange: () -> Unit) {
    val context = LocalContext.current
    AppRow(
        packageName,
        appLabel(context, packageName),
        stringResource(R.string.tap_to_change),
        Modifier.fillMaxWidth().clickable { onChange() },
    )
}

/** host:port, with the servers used before as suggestions. */
@Composable
private fun ServerField(
    hostPort: String,
    valid: Boolean,
    packageName: String,
    unsaved: List<AppTarget>,
    onChange: (String) -> Unit,
) {
    val context = LocalContext.current
    val app = context.applicationContext as KeyTenderApp
    val repository = app.repository
    val servers by repository.servers
        .collectAsStateWithLifecycle(emptyList())
    val policy by repository.policy
        .collectAsStateWithLifecycle(emptyList())
    val scope = rememberCoroutineScope()

    OutlinedTextField(
        value = hostPort,
        onValueChange = { onChange(it.trim()) },
        label = { Text(stringResource(R.string.server)) },
        placeholder = { Text("app.example.org:443") },
        isError = hostPort.isNotEmpty() && !valid,
        supportingText = { Text(stringResource(R.string.server_hint)) },
        singleLine = true,
        keyboardOptions =
            KeyboardOptions(keyboardType = KeyboardType.Uri),
        modifier = Modifier.fillMaxWidth(),
    )
    val drafts = unsaved.map {
        KnownServer(it.host, it.port, listOf(it.packageName))
    }
    val known = Servers.withUnsaved(servers, drafts)
    ServerSuggestions(
        suggestions = Servers.suggest(known, packageName, hostPort),
        canForget = { s ->
            !Servers.inPolicy(s, policy) &&
                drafts.none { it.hostPort == s.hostPort }
        },
        onChoose = { onChange(it.hostPort) },
        onForget = {
            scope.launch { repository.forgetServer(it.hostPort) }
        },
    )
}

/** Which profile's certificate the app gets. */
@Composable
private fun AliasChoice(
    aliases: List<String>,
    selected: String?,
    onSelect: (String) -> Unit,
) {
    Text(
        stringResource(R.string.certificate),
        style = MaterialTheme.typography.labelMedium,
    )
    aliases.forEach { a ->
        Row(
            Modifier.fillMaxWidth().clickable { onSelect(a) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(
                selected = selected == a,
                onClick = { onSelect(a) },
            )
            Text(displayAlias(a))
        }
    }
}

/**
 * Earlier servers matching the input; a tap fills the field, × forgets
 * one no entry uses.
 */
@Composable
private fun ServerSuggestions(
    suggestions: List<KnownServer>,
    canForget: (KnownServer) -> Boolean,
    onChoose: (KnownServer) -> Unit,
    onForget: (KnownServer) -> Unit,
) {
    if (suggestions.isEmpty())
        return
    Column {
        Text(
            stringResource(R.string.servers_used),
            style = MaterialTheme.typography.labelMedium,
        )
        suggestions.forEach { server ->
            Row(
                Modifier.fillMaxWidth().clickable { onChoose(server) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    server.hostPort,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier
                        .weight(1f)
                        .padding(vertical = 12.dp),
                )
                if (canForget(server)) {
                    IconButton(onClick = { onForget(server) }) {
                        Icon(
                            painterResource(R.drawable.ic_close),
                            stringResource(R.string.forget_server),
                        )
                    }
                }
            }
        }
    }
}
