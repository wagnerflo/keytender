package de.wagnerflo.keytender.ui.access

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.wagnerflo.keytender.KeyTenderApp
import de.wagnerflo.keytender.R
import de.wagnerflo.keytender.core.AppTarget
import de.wagnerflo.keytender.core.Outcome
import de.wagnerflo.keytender.core.Prepared
import de.wagnerflo.keytender.data.PolicyEntry
import de.wagnerflo.keytender.data.displayAlias
import de.wagnerflo.keytender.ui.common.RoleDialogState
import de.wagnerflo.keytender.ui.common.stateForUi
import de.wagnerflo.keytender.ui.common.text
import de.wagnerflo.keytender.work.Scheduler
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * The Access screen edits a draft of the app policy; only "Save" and
 * the role dialog make it real. A cancelled dialog keeps the draft, and
 * the old policy stays in force.
 */
class AccessViewModel(app: Application) : AndroidViewModel(app) {
    private val keyTender = app as KeyTenderApp
    private val core = keyTender.core
    private val repository = keyTender.repository

    /** The stored policy (what Android holds); null until loaded. */
    val stored: StateFlow<List<PolicyEntry>?> =
        repository.policy.stateForUi(viewModelScope, null)

    /** The profiles' aliases, to choose from; null until loaded. */
    val aliases: StateFlow<List<String>?> =
        repository.profiles
            .map { profiles -> profiles.map { it.alias } }
            .stateForUi(viewModelScope, null)

    /** Unsaved changes; null: none, the stored policy is shown. */
    var draft by mutableStateOf<List<PolicyEntry>?>(null)
        private set

    var busy by mutableStateOf(false)
        private set

    /** For the snackbar; the screen clears it once shown. */
    var message by mutableStateOf<String?>(null)

    val roleDialog = RoleDialogState()

    fun entries(stored: List<PolicyEntry>): List<PolicyEntry> =
        draft ?: stored

    fun isDirty(stored: List<PolicyEntry>): Boolean =
        draft.let { it != null && it.toSet() != stored.toSet() }

    fun add(target: AppTarget, alias: String) {
        val base = draft ?: stored.value ?: return
        val entry = PolicyEntry(
            target.packageName, target.host, target.port, alias)
        // One alias per app and host:port: KeyChain can hand out only
        // one.
        val same = base.filter {
            it.packageName == entry.packageName &&
                it.hostPort == entry.hostPort
        }
        draft = base - same.toSet() + entry
        if (same.any { it.alias != alias })
            message = text(
                R.string.access_replaced,
                displayAlias(same.first().alias), displayAlias(alias),
            )
    }

    fun remove(entry: PolicyEntry) {
        val base = draft ?: stored.value ?: return
        draft = base - entry
    }

    fun discard() {
        draft = null
    }

    /** Checks the draft, then opens the role dialog. */
    fun save() =
        act {
            val entries = draft ?: return@act
            when (val prepared = core.preparePolicy(entries)) {
                is Prepared.Ready -> roleDialog.start(prepared.change)
                is Prepared.Invalid ->
                    message = prepared.problems
                        .joinToString("\n") { text(it) }
                is Prepared.Failed ->
                    message = text(prepared.failure)
            }
        }

    fun onRoleResult(confirmed: Boolean) {
        val change = roleDialog.finish(confirmed)
        if (change == null) {
            message = text(
                if (confirmed) R.string.change_restarted
                else R.string.access_cancelled,
            )
            if (confirmed)
                Scheduler.checkNow(getApplication())
            return
        }
        act {
            when (val outcome = core.confirm(change)) {
                Outcome.Done -> {
                    draft = null
                    message = text(R.string.access_saved)
                }
                is Outcome.Failed ->
                    message = text(outcome.failure)
                is Outcome.Invalid ->
                    message =
                        outcome.problems.joinToString("\n") { text(it) }
            }
            Scheduler.checkNow(getApplication())
        }
    }

    private fun act(block: suspend () -> Unit) {
        if (busy)
            return
        busy = true
        viewModelScope.launch {
            try {
                block()
            } finally {
                busy = false
            }
        }
    }
}
