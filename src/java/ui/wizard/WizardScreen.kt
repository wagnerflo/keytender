package de.wagnerflo.keytender.ui.wizard

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import de.wagnerflo.keytender.R
import de.wagnerflo.keytender.data.displayAlias
import de.wagnerflo.keytender.ui.AppNavigation
import de.wagnerflo.keytender.ui.KeyTenderScaffold
import de.wagnerflo.keytender.ui.common.AppRow
import de.wagnerflo.keytender.ui.common.RoleDialogEffect
import de.wagnerflo.keytender.ui.common.TargetDialog
import de.wagnerflo.keytender.ui.common.appInfoIntent
import de.wagnerflo.keytender.ui.common.appLabel
import de.wagnerflo.keytender.ui.common.formatInstant
import de.wagnerflo.keytender.ui.common.pasteText
import de.wagnerflo.keytender.ui.common.rememberAllowLocalNetwork
import kotlinx.coroutines.launch
import java.time.Instant

private val STEP_TITLES = mapOf(
    WizardStep.CA to R.string.wizard_ca,
    WizardStep.IDENTITY to R.string.wizard_identity,
    WizardStep.ACCESS to R.string.wizard_access,
    WizardStep.ENROLLMENT to R.string.wizard_enrollment,
    WizardStep.SUMMARY to R.string.wizard_summary,
)

@Composable
fun WizardScreen(
    nav: AppNavigation,
    vm: WizardViewModel = viewModel(),
) {
    val snackbar = remember { SnackbarHostState() }
    val created = vm.created

    LaunchedEffect(vm.message) {
        vm.message?.let {
            snackbar.showSnackbar(it)
            vm.message = null
        }
    }
    RoleDialogEffect(vm.roleDialog, vm::onRoleResult)
    // System back goes one step back; on the first step (and when done)
    // it leaves.
    BackHandler(enabled = created == null && vm.step != WizardStep.CA) {
        vm.back()
    }

    KeyTenderScaffold(
        title = stringResource(R.string.new_profile),
        nav = nav,
        onBack = {
            if (created != null || !vm.back())
                nav.back()
        },
        snackbar = snackbar,
    ) { padding ->
        val modifier = Modifier.fillMaxSize().padding(padding)
        if (created != null) {
            Done(created, modifier) { nav.finishWizard(created.alias) }
        } else {
            Steps(vm, modifier)
        }
    }
}

@Composable
private fun Steps(vm: WizardViewModel, modifier: Modifier) {
    val step = vm.step
    val count = WizardStep.entries.size
    Column(
        modifier.padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        LinearProgressIndicator(
            progress = { (step.ordinal + 1f) / count },
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            stringResource(
                R.string.wizard_step,
                step.ordinal + 1,
                count,
                stringResource(STEP_TITLES.getValue(step)),
            ),
            style = MaterialTheme.typography.titleMedium,
        )
        Column(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            when (step) {
                WizardStep.CA -> CaStep(vm)
                WizardStep.IDENTITY -> IdentityStep(vm)
                WizardStep.ACCESS -> AccessStep(vm)
                WizardStep.ENROLLMENT -> EnrollmentStep(vm)
                WizardStep.SUMMARY -> SummaryStep(vm)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (step != WizardStep.CA) {
                OutlinedButton(
                    onClick = { vm.back() },
                    enabled = !vm.busy,
                ) { Text(stringResource(R.string.back)) }
            }
            Spacer(Modifier.weight(1f))
            if (step == WizardStep.SUMMARY) {
                Button(
                    onClick = vm::create,
                    enabled = !vm.busy && vm.tokenProblems.isEmpty(),
                ) { Text(stringResource(R.string.create)) }
            } else {
                Button(onClick = vm::next, enabled = vm.canProceed) {
                    Text(stringResource(R.string.next))
                }
            }
        }
    }
}

@Composable
private fun CaStep(vm: WizardViewModel) {
    // The first contact with the CA: ask for the local network here
    // (Android 17).
    val checkWithAccess = rememberAllowLocalNetwork { vm.checkCa() }
    Hint(stringResource(R.string.wizard_ca_hint))
    OutlinedTextField(
        value = vm.caUrl,
        onValueChange = vm::updateCaUrl,
        label = { Text(stringResource(R.string.ca_url)) },
        placeholder = { Text("https://ca.example.org:9000") },
        singleLine = true,
        keyboardOptions =
            KeyboardOptions(keyboardType = KeyboardType.Uri),
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = vm.fingerprint,
        onValueChange = vm::updateFingerprint,
        label = { Text(stringResource(R.string.root_fingerprint)) },
        supportingText = {
            Text(stringResource(R.string.root_fingerprint_hint))
        },
        textStyle = MaterialTheme.typography.bodyMedium
            .copy(fontFamily = FontFamily.Monospace),
        modifier = Modifier.fillMaxWidth(),
    )
    vm.prefilledFrom?.let { alias ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(
                    R.string.ca_prefilled, displayAlias(alias)),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = vm::clearCa) {
                Text(stringResource(R.string.other_ca))
            }
        }
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        OutlinedButton(
            onClick = checkWithAccess,
            enabled = !vm.busy &&
                vm.caUrl.isNotEmpty() && vm.fingerprint.isNotEmpty(),
        ) {
            Text(stringResource(R.string.check))
        }
        vm.rootSubject?.let {
            Text(
                stringResource(R.string.root_ok, it),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
    Problems(vm.caProblems)
}

@Composable
private fun IdentityStep(vm: WizardViewModel) {
    Hint(stringResource(R.string.wizard_identity_hint))
    OutlinedTextField(
        value = vm.commonName,
        onValueChange = { vm.commonName = it },
        label = { Text(stringResource(R.string.common_name)) },
        placeholder = { Text("device") },
        supportingText = {
            vm.alias?.let {
                val name = displayAlias(it)
                Text(stringResource(R.string.alias_derived, name))
            }
        },
        singleLine = true,
        modifier = Modifier.fillMaxWidth(),
    )
    Field(
        stringResource(R.string.key),
        stringResource(R.string.key_value),
    )
}

@Composable
private fun AccessStep(vm: WizardViewModel) {
    var adding by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    Hint(stringResource(R.string.wizard_access_hint))
    vm.targets.forEach { t ->
        AppRow(
            t.packageName,
            appLabel(context, t.packageName),
            "${t.host}:${t.port}",
            Modifier.fillMaxWidth(),
        ) {
            TextButton(onClick = { vm.removeTarget(t) }) {
                Text(stringResource(R.string.remove))
            }
        }
    }
    OutlinedButton(onClick = { adding = true }) {
        Text(stringResource(R.string.add_app))
    }
    if (adding) {
        TargetDialog(
            unsaved = vm.targets.toList(),
            onDismiss = { adding = false },
        ) { target, _ ->
            adding = false
            vm.addTarget(target)
        }
    }
}

@Composable
private fun EnrollmentStep(vm: WizardViewModel) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    Hint(
        stringResource(
            R.string.wizard_enrollment_hint,
            vm.commonName.trim(),
        ),
    )
    // In the ViewModel only, not in saved state.
    OutlinedTextField(
        value = vm.token,
        onValueChange = vm::updateToken,
        label = { Text(stringResource(R.string.token)) },
        singleLine = true,
        isError = vm.tokenProblems.isNotEmpty(),
        modifier = Modifier.fillMaxWidth(),
    )
    TextButton(onClick = {
        scope.launch { clipboard.pasteText()?.let(vm::updateToken) }
    }) { Text(stringResource(R.string.paste)) }
    Problems(vm.tokenProblems)
    if (vm.token.isNotBlank() && vm.tokenProblems.isEmpty()) {
        vm.tokenExpiry?.let {
            Text(
                validUntil(it),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun SummaryStep(vm: WizardViewModel) {
    val context = LocalContext.current
    Field(stringResource(R.string.ca_url), vm.caUrl)
    Field(
        stringResource(R.string.root_certificate),
        vm.rootSubject ?: "–",
    )
    Field(stringResource(R.string.common_name), vm.commonName.trim())
    Field(
        stringResource(R.string.alias),
        vm.alias?.let(::displayAlias) ?: "–",
    )
    Field(
        stringResource(R.string.key),
        stringResource(R.string.key_value),
    )
    Field(
        stringResource(R.string.wizard_access),
        if (vm.targets.isEmpty()) {
            stringResource(R.string.no_apps_yet)
        } else {
            vm.targets.joinToString("\n") {
                val app = appLabel(context, it.packageName)
                "$app  ${it.host}:${it.port}"
            }
        },
    )
    vm.tokenExpiry?.let {
        Field(stringResource(R.string.token), validUntil(it))
    }
    if (vm.tokenProblems.isNotEmpty()) {
        Problems(vm.tokenProblems)
        Hint(stringResource(R.string.token_go_back))
    }
    HorizontalDivider()
    Hint(stringResource(R.string.wizard_summary_hint))
    Problems(vm.problems)
}

@Composable
private fun validUntil(expiry: Instant): String =
    stringResource(R.string.token_valid_until, formatInstant(expiry))

@Composable
private fun Done(
    created: Created,
    modifier: Modifier,
    onOpen: () -> Unit,
) {
    val context = LocalContext.current
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (created.error == null) {
            Text(
                stringResource(
                    R.string.created_title,
                    displayAlias(created.alias),
                ),
                style = MaterialTheme.typography.headlineSmall,
            )
        } else {
            Text(
                stringResource(R.string.created_failed_title),
                style = MaterialTheme.typography.headlineSmall,
            )
            Text(created.error, color = MaterialTheme.colorScheme.error)
            Hint(stringResource(R.string.created_failed_hint))
        }
        if (created.packages.isNotEmpty()) {
            Hint(stringResource(R.string.restart_apps_hint))
            created.packages.forEach { pkg ->
                val appInfo = {
                    // Another app's App info, where it can be
                    // force-stopped.
                    context.startActivity(
                        appInfoIntent(pkg)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }
                AppRow(
                    pkg, appLabel(context, pkg), pkg,
                    Modifier.fillMaxWidth(),
                ) {
                    TextButton(onClick = appInfo) {
                        Text(stringResource(R.string.app_info))
                    }
                }
            }
        }
        Button(onClick = onOpen) {
            Text(stringResource(R.string.open_profile))
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun Problems(problems: List<String>) {
    problems.forEach {
        Text(
            it,
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun Field(label: String, value: String) {
    Column {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}
