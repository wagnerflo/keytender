package de.wagnerflo.keytender.ui.profile

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.navigation.toRoute
import de.wagnerflo.keytender.KeyTenderApp
import de.wagnerflo.keytender.R
import de.wagnerflo.keytender.core.Outcome
import de.wagnerflo.keytender.core.Prepared
import de.wagnerflo.keytender.data.Assessment
import de.wagnerflo.keytender.data.CertStatus
import de.wagnerflo.keytender.data.PolicyEntry
import de.wagnerflo.keytender.data.Profile
import de.wagnerflo.keytender.data.Thresholds
import de.wagnerflo.keytender.pki.Fingerprint
import de.wagnerflo.keytender.ui.ProfileRoute
import de.wagnerflo.keytender.work.Scheduler
import de.wagnerflo.keytender.ui.common.Remaining
import de.wagnerflo.keytender.ui.common.RoleDialogState
import de.wagnerflo.keytender.ui.common.minuteTicker
import de.wagnerflo.keytender.ui.common.stateForUi
import de.wagnerflo.keytender.ui.common.text
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** What KeyChain holds beyond the stored status. */
data class CertificateInfo(val issuer: String, val fingerprint: String)

sealed interface ProfileState {
    data object Loading : ProfileState
    /** Deleted meanwhile, or a stale notification. */
    data object Gone : ProfileState
    data class Shown(
        val profile: Profile,
        val status: CertStatus,
        val assessment: Assessment,
        val remaining: Remaining?,
        val usedBy: List<PolicyEntry>,
        /** Deleting it gives up the role. */
        val isLastProfile: Boolean,
    ) : ProfileState
}

class ProfileViewModel(
    app: Application,
    savedState: SavedStateHandle,
) : AndroidViewModel(app) {
    private val keyTender = app as KeyTenderApp
    private val core = keyTender.core
    private val repository = keyTender.repository

    val alias: String = savedState.toRoute<ProfileRoute>().alias

    val state: StateFlow<ProfileState> =
        combine(
            repository.profiles,
            repository.status(alias),
            repository.policy,
            minuteTicker,
        ) { profiles, status, policy, now ->
            val profile = profiles.find { it.alias == alias }
                ?: return@combine ProfileState.Gone
            val s = status ?: CertStatus()
            val assessment = Thresholds.assess(profile, s, now)
            ProfileState.Shown(
                profile, s, assessment,
                Remaining.of(assessment.remaining, assessment.lifetime),
                policy.filter { it.alias == alias },
                profiles.size == 1,
            )
        }.stateForUi(viewModelScope, ProfileState.Loading)

    /**
     * Issuer and fingerprint from KeyChain; reloaded whenever the
     * serial changes.
     */
    var certificate by mutableStateOf<CertificateInfo?>(null)
        private set

    var busy by mutableStateOf(false)
        private set

    /** For the snackbar; the screen clears it once shown. */
    var message by mutableStateOf<String?>(null)

    /**
     * Problems of the last threshold edit, shown in the dialog; empty:
     * no dialog problems.
     */
    var thresholdProblems by mutableStateOf<List<String>>(emptyList())
        private set

    init {
        viewModelScope.launch {
            repository.status(alias)
                .map { it?.serial }
                .distinctUntilChanged()
                .collect {
                    val leaf = core.certificateChain(alias)?.first()
                    certificate = leaf?.let { cert ->
                        CertificateInfo(
                            cert.issuerX500Principal.name,
                            Fingerprint.sha256(cert),
                        )
                    }
                }
        }
    }

    fun renewNow() =
        act {
            message = report(core.renew(alias), R.string.renewed)
        }

    fun enrollAgain(token: String) =
        act {
            message = report(
                core.enroll(alias, token), R.string.enrolled)
        }

    val roleDialog = RoleDialogState()

    /** Set once the profile is deleted; the screen then leaves. */
    var deleted by mutableStateOf(false)
        private set

    /**
     * "Delete profile": the apps' entries go first, through the role
     * dialog.
     */
    fun delete() =
        act {
            when (val prepared = core.prepareDeleteProfile(alias)) {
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
                if (confirmed) R.string.delete_restarted
                else R.string.role_dialog_cancelled,
            )
            if (confirmed)
                Scheduler.checkNow(getApplication())
            return
        }
        act {
            when (val outcome = core.confirm(change)) {
                Outcome.Done -> deleted = true
                is Outcome.Failed ->
                    message = text(outcome.failure)
                is Outcome.Invalid ->
                    message =
                        outcome.problems.joinToString("\n") { text(it) }
            }
        }
    }

    /** True if saved; otherwise [thresholdProblems] says why. */
    suspend fun saveThresholds(
        renewBeforeDays: Int?,
        warnBeforeDays: Int?,
    ): Boolean {
        if (renewBeforeDays == null || warnBeforeDays == null) {
            thresholdProblems = listOf(text(R.string.whole_days))
            return false
        }
        thresholdProblems = core
            .updateThresholds(alias, renewBeforeDays, warnBeforeDays)
            .map { text(it) }
        if (thresholdProblems.isEmpty()) {
            message = text(R.string.saved)
            Scheduler.checkNow(getApplication())
        }
        return thresholdProblems.isEmpty()
    }

    fun clearThresholdProblems() {
        thresholdProblems = emptyList()
    }

    private fun report(outcome: Outcome, done: Int): String =
        when (outcome) {
            Outcome.Done -> text(done)
            is Outcome.Failed -> text(outcome.failure)
            is Outcome.Invalid ->
                outcome.problems.joinToString("\n") { text(it) }
        }

    /**
     * Runs [block], then a background check: it updates the
     * notifications and schedules the backoff retry, which the UI's own
     * calls do not.
     */
    private fun act(block: suspend () -> Unit) {
        if (busy)
            return
        busy = true
        viewModelScope.launch {
            try {
                block()
            } finally {
                busy = false
                Scheduler.checkNow(getApplication())
            }
        }
    }
}
