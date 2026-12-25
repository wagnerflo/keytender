package de.wagnerflo.keytender.ui.overview

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.wagnerflo.keytender.R
import de.wagnerflo.keytender.data.displayAlias
import de.wagnerflo.keytender.ui.AppNavigation
import de.wagnerflo.keytender.ui.KeyTenderScaffold
import de.wagnerflo.keytender.ui.Tab
import de.wagnerflo.keytender.ui.common.RoleDialogEffect
import de.wagnerflo.keytender.ui.common.StatusChip
import de.wagnerflo.keytender.ui.common.appInfoIntent
import de.wagnerflo.keytender.ui.common.rememberAllowLocalNetwork
import de.wagnerflo.keytender.ui.common.rememberAllowNotifications
import de.wagnerflo.keytender.ui.common.remainingText

@Composable
fun OverviewScreen(
    nav: AppNavigation,
    vm: OverviewViewModel = viewModel(),
) {
    val cards by vm.cards.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }

    LifecycleResumeEffect(Unit) {
        vm.refresh()
        onPauseOrDispose { }
    }
    val allowNotifications = rememberAllowNotifications(vm::refresh)
    val allowLocalNetwork = rememberAllowLocalNetwork { vm.refresh() }
    RoleDialogEffect(vm.roleDialog, vm::onRoleResult)
    LaunchedEffect(vm.message) {
        vm.message?.let {
            snackbar.showSnackbar(it)
            vm.message = null
        }
    }

    OverviewContent(
        nav = nav,
        cards = cards,
        roleHeld = vm.roleHeld,
        busy = vm.busy,
        notificationsBlocked = vm.notificationsBlocked,
        backgroundRestricted = vm.backgroundRestricted,
        localNetworkBlocked = vm.localNetworkBlocked,
        snackbar = snackbar,
        onRequestRole = vm::requestRole,
        onTurnOffNotifications = vm::turnOffNotifications,
        onAllowNotifications = allowNotifications,
        onAllowLocalNetwork = allowLocalNetwork,
    )
}

/**
 * The overview without its ViewModel: what it shows and what the
 * buttons do. Screenshots render it with fixed data.
 */
@Composable
internal fun OverviewContent(
    nav: AppNavigation,
    cards: List<ProfileCard>?,
    roleHeld: Boolean?,
    busy: Boolean,
    notificationsBlocked: Boolean,
    backgroundRestricted: Boolean,
    localNetworkBlocked: Boolean,
    snackbar: SnackbarHostState,
    onRequestRole: () -> Unit,
    onTurnOffNotifications: () -> Unit,
    onAllowNotifications: () -> Unit,
    onAllowLocalNetwork: () -> Unit,
) {
    KeyTenderScaffold(
        title = stringResource(R.string.app_name),
        nav = nav,
        tab = Tab.CERTIFICATES,
        snackbar = snackbar,
        floatingActionButton = {
            if (!cards.isNullOrEmpty()) {
                FloatingActionButton(onClick = nav::openWizard) {
                    Icon(
                        painterResource(R.drawable.ic_add),
                        stringResource(R.string.new_profile),
                    )
                }
            }
        },
    ) { padding ->
        val list = cards ?: return@KeyTenderScaffold
        if (list.isEmpty()) {
            EmptyState(nav, Modifier.padding(padding))
            return@KeyTenderScaffold
        }
        LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize().padding(padding),
        ) {
            // Without profiles the missing role is normal; with them it
            // is a problem.
            roleHeld?.let { held ->
                item { RoleBanner(held, busy, onRequestRole) }
            }
            // Without notifications an expiring certificate goes
            // unnoticed until something fails.
            if (notificationsBlocked) {
                item {
                    NotificationsBanner(
                        onTurnOff = onTurnOffNotifications,
                        onAllow = onAllowNotifications,
                    )
                }
            }
            // Then renewal silently stops; only opening the app checks.
            if (backgroundRestricted)
                item { BackgroundBanner() }
            if (localNetworkBlocked)
                item { LocalNetworkBanner(onAllowLocalNetwork) }
            items(list, key = { it.alias }) { card ->
                ProfileCardView(card) { nav.openProfile(card.alias) }
            }
        }
    }
}

@Composable
private fun RoleBanner(
    held: Boolean,
    busy: Boolean,
    onRequest: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val text =
        if (held) R.string.role_active else R.string.role_inactive
    Surface(
        color =
            if (held)
                colors.primaryContainer
            else
                colors.errorContainer,
        contentColor =
            if (held)
                colors.onPrimaryContainer
            else
                colors.onErrorContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier =
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text(
                stringResource(text),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            if (!held)
                TextButton(onClick = onRequest, enabled = !busy) {
                    Text(stringResource(R.string.request_role))
                }
        }
    }
}

/**
 * Something in Android's settings keeps KeyTender from doing its job.
 */
@Composable
private fun WarningBanner(
    text: String,
    actions: @Composable RowScope.() -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp)) {
            Text(text, style = MaterialTheme.typography.bodyMedium)
            Row(Modifier.align(Alignment.End), content = actions)
        }
    }
}

@Composable
private fun NotificationsBanner(
    onTurnOff: () -> Unit,
    onAllow: () -> Unit,
) {
    val text = R.string.notifications_blocked_banner
    WarningBanner(stringResource(text)) {
        TextButton(onClick = onTurnOff) {
            Text(stringResource(R.string.turn_off))
        }
        TextButton(onClick = onAllow) {
            Text(stringResource(R.string.allow))
        }
    }
}

@Composable
private fun BackgroundBanner() {
    val context = LocalContext.current
    val text = R.string.background_restricted_banner
    WarningBanner(stringResource(text)) {
        TextButton(onClick = {
            context.startActivity(appInfoIntent(context.packageName))
        }) { Text(stringResource(R.string.app_info)) }
    }
}

@Composable
private fun LocalNetworkBanner(onAllow: () -> Unit) {
    WarningBanner(stringResource(R.string.local_network_banner)) {
        TextButton(onClick = onAllow) {
            Text(stringResource(R.string.allow))
        }
    }
}

@Composable
private fun ProfileCardView(card: ProfileCard, onClick: () -> Unit) {
    val type = MaterialTheme.typography
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
    ) {
        Column(
            Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        displayAlias(card.alias),
                        style = type.titleMedium,
                    )
                    Text(
                        "CN ${card.commonName}",
                        style = type.bodySmall,
                    )
                }
                StatusChip(card.assessment.health, card.needsToken)
            }
            val remaining = card.remaining
            if (remaining != null) {
                LinearProgressIndicator(
                    progress = { remaining.fraction },
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(remainingText(remaining), style = type.bodySmall)
            } else {
                Text(
                    stringResource(R.string.no_certificate_yet),
                    style = type.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun EmptyState(nav: AppNavigation, modifier: Modifier) {
    Column(
        modifier = modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            stringResource(R.string.empty_title),
            style = MaterialTheme.typography.titleLarge,
        )
        Spacer(Modifier.padding(8.dp))
        Text(
            stringResource(R.string.empty_text),
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.padding(16.dp))
        Button(onClick = nav::openWizard) {
            Text(stringResource(R.string.set_up_first))
        }
    }
}
