package de.wagnerflo.keytender.ui.profile

import android.content.ClipData
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.wagnerflo.keytender.R
import de.wagnerflo.keytender.core.Failure
import de.wagnerflo.keytender.core.toFailure
import de.wagnerflo.keytender.data.Thresholds
import de.wagnerflo.keytender.data.displayAlias
import de.wagnerflo.keytender.platform.Policies
import de.wagnerflo.keytender.ui.AppNavigation
import de.wagnerflo.keytender.ui.KeyTenderScaffold
import de.wagnerflo.keytender.ui.Tab
import de.wagnerflo.keytender.ui.common.RoleDialogEffect
import de.wagnerflo.keytender.ui.common.StatusChip
import de.wagnerflo.keytender.ui.common.durationText
import de.wagnerflo.keytender.ui.common.failureText
import de.wagnerflo.keytender.ui.common.formatInstant
import de.wagnerflo.keytender.ui.common.hasLocalNetworkAccess
import de.wagnerflo.keytender.ui.common.installedApps
import de.wagnerflo.keytender.ui.common.pasteText
import de.wagnerflo.keytender.ui.common.rememberAllowLocalNetwork
import de.wagnerflo.keytender.ui.common.remainingText
import kotlinx.coroutines.launch
import java.time.Duration

@Composable
fun ProfileScreen(
    nav: AppNavigation,
    alias: String,
    vm: ProfileViewModel = viewModel(),
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var enrollOpen by rememberSaveable { mutableStateOf(false) }
    var thresholdsOpen by rememberSaveable { mutableStateOf(false) }
    var deleteOpen by rememberSaveable { mutableStateOf(false) }

    RoleDialogEffect(vm.roleDialog, vm::onRoleResult)
    LaunchedEffect(vm.deleted) {
        if (vm.deleted)
            nav.back()
    }

    LaunchedEffect(vm.message) {
        vm.message?.let {
            snackbar.showSnackbar(it)
            vm.message = null
        }
    }

    ProfileContent(
        nav = nav,
        alias = alias,
        state = state,
        certificate = vm.certificate,
        busy = vm.busy,
        snackbar = snackbar,
        onRenew = vm::renewNow,
        onEnroll = { enrollOpen = true },
        onEditThresholds = { thresholdsOpen = true },
        onDelete = { deleteOpen = true },
        onMessage = { vm.message = it },
    )

    val s = state as? ProfileState.Shown ?: return
    if (enrollOpen) {
        EnrollDialog(
            s.profile.commonName,
            onDismiss = { enrollOpen = false },
        ) { token ->
            enrollOpen = false
            vm.enrollAgain(token)
        }
    }
    if (thresholdsOpen)
        ThresholdsDialog(s, vm) { thresholdsOpen = false }
    if (deleteOpen) {
        DeleteDialog(
            s,
            onDismiss = { deleteOpen = false },
        ) {
            deleteOpen = false
            vm.delete()
        }
    }
}

/**
 * The profile detail without its ViewModel and dialogs. Screenshots
 * render it with fixed data.
 */
@Composable
internal fun ProfileContent(
    nav: AppNavigation,
    alias: String,
    state: ProfileState,
    certificate: CertificateInfo?,
    busy: Boolean,
    snackbar: SnackbarHostState,
    onRenew: () -> Unit,
    onEnroll: () -> Unit,
    onEditThresholds: () -> Unit,
    onDelete: () -> Unit,
    onMessage: (String) -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    KeyTenderScaffold(
        title = displayAlias(alias),
        nav = nav,
        onBack = nav::back,
        snackbar = snackbar,
        actions = {
            if (state is ProfileState.Shown) {
                IconButton(onClick = { menuOpen = true }) {
                    Icon(
                        painterResource(R.drawable.ic_more_vert),
                        stringResource(R.string.more),
                    )
                }
                DropdownMenu(
                    expanded = menuOpen,
                    onDismissRequest = { menuOpen = false },
                ) {
                    DropdownMenuItem(
                        text = {
                            val label = R.string.delete_profile
                            Text(stringResource(label))
                        },
                        enabled = !busy,
                        onClick = {
                            menuOpen = false
                            onDelete()
                        },
                    )
                }
            }
        },
    ) { padding ->
        val modifier = Modifier.fillMaxSize().padding(padding)
        when (state) {
            ProfileState.Loading -> Unit
            ProfileState.Gone -> Text(
                stringResource(R.string.profile_gone),
                modifier.padding(16.dp),
            )
            is ProfileState.Shown ->
                Details(
                    state, certificate, busy, nav, modifier,
                    onRenew = onRenew,
                    onEnroll = onEnroll,
                    onEditThresholds = onEditThresholds,
                    onMessage = onMessage,
                )
        }
    }
}

@Composable
private fun Details(
    s: ProfileState.Shown,
    certificate: CertificateInfo?,
    busy: Boolean,
    nav: AppNavigation,
    modifier: Modifier,
    onRenew: () -> Unit,
    onEnroll: () -> Unit,
    onEditThresholds: () -> Unit,
    onMessage: (String) -> Unit,
) {
    val status = s.status
    val profile = s.profile
    val never = stringResource(R.string.never)
    val type = MaterialTheme.typography
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Header
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    displayAlias(profile.alias),
                    style = type.headlineSmall,
                )
                Text(
                    "CN ${profile.commonName}",
                    style = type.bodyMedium,
                )
            }
            StatusChip(s.assessment.health, status.needsToken)
        }
        s.remaining?.let {
            LinearProgressIndicator(
                progress = { it.fraction },
                modifier = Modifier.fillMaxWidth(),
            )
            Text(remainingText(it), style = type.bodySmall)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = onRenew,
                enabled = !busy && status.serial != null,
            ) { Text(stringResource(R.string.renew_now)) }
            OutlinedButton(onClick = onEnroll, enabled = !busy) {
                Text(stringResource(R.string.enroll_again))
            }
        }

        // Certificate
        Section(stringResource(R.string.section_certificate))
        Field(
            stringResource(R.string.serial),
            status.serial ?: "–",
            monospace = true,
        )
        Field(
            stringResource(R.string.issuer),
            certificate?.issuer ?: "–",
        )
        Field(
            stringResource(R.string.valid_from),
            status.notBefore?.let(::formatInstant) ?: "–",
        )
        Field(
            stringResource(R.string.valid_until),
            status.notAfter?.let(::formatInstant) ?: "–",
        )
        certificate?.let { FingerprintField(it.fingerprint, onMessage) }
        Field(
            stringResource(R.string.key_storage),
            status.keyStorage?.name ?: "–",
        )
        Field(stringResource(R.string.ca), profile.caUrl)

        // Renewal
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.section_renewal),
                style = type.titleMedium,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onEditThresholds) {
                Text(stringResource(R.string.edit))
            }
        }
        HorizontalDivider()
        val lifetime = s.assessment.lifetime
        Field(
            stringResource(R.string.renew_from),
            thresholdText(
                profile.renewBeforeDays,
                Thresholds.renewThreshold(profile, lifetime),
            ),
        )
        Field(
            stringResource(R.string.warn_from),
            thresholdText(
                profile.warnBeforeDays,
                Thresholds.warnThreshold(profile, lifetime),
            ),
        )
        Field(
            stringResource(R.string.last_renewal),
            status.lastRenewal?.let(::formatInstant) ?: never,
        )
        Field(
            stringResource(R.string.last_check),
            status.lastCheck?.let(::formatInstant) ?: never,
        )
        if (status.failedAttempts > 0 && !status.needsToken) {
            val failed = pluralStringResource(
                R.plurals.failed_attempts,
                status.failedAttempts,
                status.failedAttempts,
            )
            val next = status.nextAttempt?.let(::formatInstant) ?: "–"
            Field(
                stringResource(R.string.next_retry),
                "$next ($failed)",
            )
        }
        status.lastError?.let {
            val text = LocalContext.current.failureText(it.toFailure())
            Field(
                stringResource(R.string.last_error),
                "${formatInstant(it.at)}\n$text",
                error = true,
            )
            if (it.kind == Failure.Kind.UNREACHABLE.name)
                LocalNetworkHint()
        }

        // Used by
        Section(stringResource(R.string.section_used_by))
        val apps = installedApps()
        if (s.usedBy.isEmpty()) {
            Text(
                stringResource(R.string.used_by_none),
                style = type.bodyMedium,
            )
        }
        s.usedBy.forEach {
            Field(apps.label(it.packageName), it.hostPort)
        }
        TextButton(onClick = { nav.openTab(Tab.ACCESS) }) {
            Text(stringResource(R.string.manage_access))
        }
    }
}

/** [effective] is less than [days] for a short-lived certificate. */
@Composable
private fun thresholdText(days: Int, effective: Duration): String =
    if (effective < Duration.ofDays(days.toLong())) {
        stringResource(
            R.string.threshold_shortened, durationText(effective))
    } else {
        pluralStringResource(R.plurals.days_before_expiry, days, days)
    }

/**
 * A likely reason for "unreachable": on Android 17 without the local
 * network permission, connections to the LAN time out. Shown only then.
 */
@Composable
private fun LocalNetworkHint() {
    val context = LocalContext.current
    // The permission can change in Android's settings; read it again on
    // resume.
    var resumes by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        resumes++
        onPauseOrDispose { }
    }
    val allowed = remember(resumes) { hasLocalNetworkAccess(context) }
    val allow = rememberAllowLocalNetwork { resumes++ }
    if (allowed)
        return
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.local_network_hint),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = allow) {
            Text(stringResource(R.string.allow))
        }
    }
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
private fun Field(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    monospace: Boolean = false,
    error: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    Column(modifier) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = colors.onSurfaceVariant,
        )
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            fontFamily = if (monospace) FontFamily.Monospace else null,
            color = if (error) colors.error else colors.onSurface,
        )
    }
}

/** Tap to copy. */
@Composable
private fun FingerprintField(
    fingerprint: String,
    onMessage: (String) -> Unit,
) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val copied = stringResource(R.string.fingerprint_copied)
    Field(
        stringResource(R.string.fingerprint),
        fingerprint.chunked(2).joinToString(":"),
        monospace = true,
        modifier = Modifier.clickable {
            scope.launch {
                val clip =
                    ClipData.newPlainText("fingerprint", fingerprint)
                clipboard.setClipEntry(ClipEntry(clip))
                onMessage(copied)
            }
        },
    )
}

@Composable
private fun EnrollDialog(
    commonName: String,
    onDismiss: () -> Unit,
    onEnroll: (String) -> Unit,
) {
    // Not saveable on purpose: the token should not end up in the saved
    // instance state.
    var token by remember { mutableStateOf("") }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.enroll_again)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val text = R.string.enroll_again_text
                Text(stringResource(text, commonName))
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it.trim() },
                    label = { Text(stringResource(R.string.token)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                TextButton(onClick = {
                    scope.launch {
                        clipboard.pasteText()?.let { token = it }
                    }
                }) { Text(stringResource(R.string.paste)) }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onEnroll(token) },
                enabled = token.isNotEmpty(),
            ) { Text(stringResource(R.string.enroll)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
private fun DeleteDialog(
    s: ProfileState.Shown,
    onDismiss: () -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val apps = installedApps()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            val name = displayAlias(s.profile.alias)
            Text(stringResource(R.string.delete_title, name))
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.delete_text))
                if (s.usedBy.isNotEmpty()) {
                    val text = R.string.delete_apps_lose_access
                    Text(stringResource(text))
                    s.usedBy.forEach {
                        val app = apps.label(it.packageName)
                        Text("• $app  ${it.hostPort}")
                    }
                }
                // The anchor keeps the alias in the policy, so the key
                // can still be removed (see Policies).
                val anchor = Policies
                    .anchor(s.profile.alias, context.packageName).host
                val note =
                    stringResource(R.string.delete_anchor_note, anchor)
                val stays = stringResource(R.string.delete_anchor_stays)
                Text(if (s.isLastProfile) note else "$note $stays")
                if (s.isLastProfile)
                    Text(stringResource(R.string.delete_last_profile))
            }
        },
        confirmButton = {
            TextButton(onClick = onDelete) {
                Text(
                    stringResource(R.string.delete),
                    color = MaterialTheme.colorScheme.error,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
private fun ThresholdsDialog(
    s: ProfileState.Shown,
    vm: ProfileViewModel,
    onClose: () -> Unit,
) {
    var renew by rememberSaveable {
        mutableStateOf(s.profile.renewBeforeDays.toString())
    }
    var warn by rememberSaveable {
        mutableStateOf(s.profile.warnBeforeDays.toString())
    }
    val scope = rememberCoroutineScope()
    val close = {
        vm.clearThresholdProblems()
        onClose()
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(stringResource(R.string.edit_thresholds)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                DaysField(stringResource(R.string.renew_from), renew) {
                    renew = it
                }
                DaysField(stringResource(R.string.warn_from), warn) {
                    warn = it
                }
                vm.thresholdProblems.forEach {
                    Text(
                        it,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                scope.launch {
                    val saved = vm.saveThresholds(
                        renew.toIntOrNull(), warn.toIntOrNull())
                    if (saved)
                        close()
                }
            }) { Text(stringResource(R.string.save)) }
        },
        dismissButton = {
            TextButton(onClick = close) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}

@Composable
private fun DaysField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { v ->
            onChange(v.filter(Char::isDigit).take(3))
        },
        label = { Text(label) },
        suffix = { Text(stringResource(R.string.days)) },
        singleLine = true,
        keyboardOptions =
            KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
    )
}
