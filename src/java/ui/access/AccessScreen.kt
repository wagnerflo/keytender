package de.wagnerflo.keytender.ui.access

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.wagnerflo.keytender.R
import de.wagnerflo.keytender.core.AppTarget
import de.wagnerflo.keytender.data.PolicyEntry
import de.wagnerflo.keytender.data.displayAlias
import de.wagnerflo.keytender.ui.AppNavigation
import de.wagnerflo.keytender.ui.KeyTenderScaffold
import de.wagnerflo.keytender.ui.Tab
import de.wagnerflo.keytender.ui.common.AppRow
import de.wagnerflo.keytender.ui.common.RoleDialogEffect
import de.wagnerflo.keytender.ui.common.TargetDialog
import de.wagnerflo.keytender.ui.common.installedApps

@Composable
fun AccessScreen(
    nav: AppNavigation,
    vm: AccessViewModel = viewModel(),
) {
    val stored by vm.stored.collectAsStateWithLifecycle()
    val aliases by vm.aliases.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var adding by rememberSaveable { mutableStateOf(false) }
    var confirmSave by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(vm.message) {
        vm.message?.let {
            snackbar.showSnackbar(it)
            vm.message = null
        }
    }
    RoleDialogEffect(vm.roleDialog, vm::onRoleResult)

    val s = stored
    AccessContent(
        nav = nav,
        entries = s?.let { vm.entries(it) },
        hasProfiles = aliases?.isNotEmpty(),
        dirty = s != null && vm.isDirty(s),
        busy = vm.busy,
        snackbar = snackbar,
        onAdd = { adding = true },
        onRemove = vm::remove,
        onDiscard = vm::discard,
        onSave = { confirmSave = true },
    )

    if (adding) {
        TargetDialog(
            aliases = aliases.orEmpty(),
            unsaved = vm.draft.orEmpty().map {
                AppTarget(it.packageName, it.host, it.port)
            },
            onDismiss = { adding = false },
        ) { target, alias ->
            adding = false
            if (alias != null)
                vm.add(target, alias)
        }
    }
    if (confirmSave) {
        AlertDialog(
            onDismissRequest = { confirmSave = false },
            title = {
                Text(stringResource(R.string.access_save_title))
            },
            text = { Text(stringResource(R.string.access_save_text)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmSave = false
                    vm.save()
                }) { Text(stringResource(R.string.continue_)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmSave = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

/**
 * The Access screen without its ViewModel and dialogs. [entries] is the
 * draft or the stored policy; null while loading, like [hasProfiles].
 * Screenshots render it with fixed data.
 */
@Composable
internal fun AccessContent(
    nav: AppNavigation,
    entries: List<PolicyEntry>?,
    hasProfiles: Boolean?,
    dirty: Boolean,
    busy: Boolean,
    snackbar: SnackbarHostState,
    onAdd: () -> Unit,
    onRemove: (PolicyEntry) -> Unit,
    onDiscard: () -> Unit,
    onSave: () -> Unit,
) {
    KeyTenderScaffold(
        title = stringResource(R.string.tab_access),
        nav = nav,
        tab = Tab.ACCESS,
        snackbar = snackbar,
        floatingActionButton = {
            if (hasProfiles == true && entries != null) {
                FloatingActionButton(onClick = onAdd) {
                    Icon(
                        painterResource(R.drawable.ic_add),
                        stringResource(R.string.add_app),
                    )
                }
            }
        },
    ) { padding ->
        val modifier = Modifier.fillMaxSize().padding(padding)
        when {
            entries == null || hasProfiles == null -> Unit
            !hasProfiles -> NoProfiles(modifier, nav)
            else ->
                Policy(
                    entries, dirty, busy, modifier,
                    onRemove = onRemove,
                    onDiscard = onDiscard,
                    onSave = onSave,
                )
        }
    }
}

@Composable
private fun NoProfiles(modifier: Modifier, nav: AppNavigation) {
    Column(
        modifier.padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            stringResource(R.string.access_no_profiles),
            style = MaterialTheme.typography.bodyMedium,
        )
        Button(onClick = nav::openWizard) {
            Text(stringResource(R.string.set_up_first))
        }
    }
}

@Composable
private fun Policy(
    entries: List<PolicyEntry>,
    dirty: Boolean,
    busy: Boolean,
    modifier: Modifier,
    onRemove: (PolicyEntry) -> Unit,
    onDiscard: () -> Unit,
    onSave: () -> Unit,
) {
    val apps = installedApps()
    // By app name, then host.
    val byHost = compareBy<PolicyEntry>({ it.host }, { it.port })
    val groups = entries.groupBy { it.packageName }
        .map { (pkg, list) ->
            Triple(pkg, apps.label(pkg), list.sortedWith(byHost))
        }
        .sortedBy { it.second.lowercase() }

    Column(modifier) {
        if (dirty)
            UnsavedBar(busy, onDiscard, onSave)
        LazyColumn(
            contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 88.dp)) {
            item {
                Text(
                    stringResource(R.string.access_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
            if (groups.isEmpty()) {
                item {
                    Text(
                        stringResource(R.string.access_empty),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
            groups.forEach { (pkg, label, list) ->
                item(key = pkg) {
                    HorizontalDivider()
                    AppRow(pkg, label, pkg, Modifier.fillMaxWidth())
                }
                items(
                    list,
                    key = { "${it.packageName} ${it.hostPort}" },
                ) { entry ->
                    EntryRow(entry, enabled = !busy) {
                        onRemove(entry)
                    }
                }
            }
        }
    }
}

@Composable
private fun UnsavedBar(
    busy: Boolean,
    onDiscard: () -> Unit,
    onSave: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.access_unsaved),
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onDiscard, enabled = !busy) {
                Text(stringResource(R.string.discard))
            }
            Button(onClick = onSave, enabled = !busy) {
                Text(stringResource(R.string.save))
            }
        }
    }
}

/** host:port and the certificate, indented under the app. */
@Composable
private fun EntryRow(
    entry: PolicyEntry,
    enabled: Boolean,
    onRemove: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(start = 52.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                entry.hostPort,
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                stringResource(
                    R.string.access_gets, displayAlias(entry.alias)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(onClick = onRemove, enabled = enabled) {
            Text(stringResource(R.string.remove))
        }
    }
}
