package de.wagnerflo.keytender.ui.log

import android.content.Intent
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import de.wagnerflo.keytender.R
import de.wagnerflo.keytender.data.LogEvent
import de.wagnerflo.keytender.data.LogEventType
import de.wagnerflo.keytender.data.displayAlias
import de.wagnerflo.keytender.ui.AppNavigation
import de.wagnerflo.keytender.ui.KeyTenderScaffold
import de.wagnerflo.keytender.ui.Tab
import de.wagnerflo.keytender.ui.common.formatInstant

private val EVENT_LABELS = mapOf(
    LogEventType.ENROLLED to R.string.event_enrolled,
    LogEventType.RENEWED to R.string.event_renewed,
    LogEventType.CHECK_OK to R.string.event_check_ok,
    LogEventType.ERROR to R.string.event_error,
    LogEventType.KEY_REMOVED to R.string.event_key_removed,
    LogEventType.ROLE_GRANTED to R.string.event_role_granted,
    LogEventType.ROLE_LOST to R.string.event_role_lost,
    LogEventType.POLICY_CHANGED to R.string.event_policy_changed,
    LogEventType.PROFILE_DELETED to R.string.event_profile_deleted,
    LogEventType.ROLE_GIVEN_UP to R.string.event_role_given_up,
)

@Composable
fun LogScreen(nav: AppNavigation, vm: LogViewModel = viewModel()) {
    val events by vm.events.collectAsStateWithLifecycle()
    LogContent(
        nav = nav,
        events = events,
        alias = vm.alias,
        errorsOnly = vm.errorsOnly,
        onAlias = { vm.alias = it },
        onErrorsOnly = { vm.errorsOnly = it },
    )
}

/**
 * The log without its ViewModel: all [events] (null while loading) and
 * the filter. Screenshots render it with fixed data.
 */
@Composable
internal fun LogContent(
    nav: AppNavigation,
    events: List<LogEvent>?,
    alias: String?,
    errorsOnly: Boolean,
    onAlias: (String?) -> Unit,
    onErrorsOnly: (Boolean) -> Unit,
) {
    val shown = events
        ?.let { filterLog(it, alias, errorsOnly) }
        .orEmpty()
    val context = LocalContext.current
    val title = stringResource(R.string.log_share_title)

    KeyTenderScaffold(
        title = stringResource(R.string.tab_log),
        nav = nav,
        tab = Tab.LOG,
        actions = {
            IconButton(
                enabled = shown.isNotEmpty(),
                onClick = {
                    val text = logText(shown) { formatInstant(it.at) }
                    val send = Intent(Intent.ACTION_SEND)
                        .setType("text/plain")
                        .putExtra(Intent.EXTRA_SUBJECT, title)
                        .putExtra(Intent.EXTRA_TEXT, text)
                    val chooser = Intent.createChooser(send, title)
                    context.startActivity(chooser)
                },
            ) {
                Icon(
                    painterResource(R.drawable.ic_share),
                    stringResource(R.string.share),
                )
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (events == null)
                return@Column
            Filters(
                loggedAliases(events), alias, errorsOnly,
                onAlias, onErrorsOnly,
            )
            if (shown.isEmpty()) {
                Text(
                    stringResource(
                        if (events.isEmpty()) R.string.log_empty
                        else R.string.log_none_matching,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(16.dp),
                )
            }
            LazyColumn(
                contentPadding =
                    PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            ) {
                items(shown) { event ->
                    Entry(event)
                    HorizontalDivider()
                }
            }
        }
    }
}

@Composable
private fun Filters(
    aliases: List<String>,
    selected: String?,
    errorsOnly: Boolean,
    onAlias: (String?) -> Unit,
    onErrorsOnly: (Boolean) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterChip(
            selected = errorsOnly,
            onClick = { onErrorsOnly(!errorsOnly) },
            label = { Text(stringResource(R.string.errors_only)) },
        )
        aliases.forEach { a ->
            FilterChip(
                selected = selected == a,
                onClick = { onAlias(if (selected == a) null else a) },
                label = { Text(displayAlias(a)) },
            )
        }
    }
}

@Composable
private fun Entry(event: LogEvent) {
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    val color = if (event.isError) colors.error else colors.onSurface
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(EVENT_LABELS.getValue(event.type)),
                style = type.titleSmall,
                color = color,
            )
            event.alias?.let {
                Text(
                    displayAlias(it),
                    style = type.titleSmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
        Text(
            formatInstant(event.at),
            style = type.bodySmall,
            color = colors.onSurfaceVariant,
        )
        if (event.detail.isNotEmpty())
            Text(event.detail, style = type.bodyMedium)
    }
}
