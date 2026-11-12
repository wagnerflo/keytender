package de.wagnerflo.keytender.ui.overview

import android.app.ActivityManager
import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.wagnerflo.keytender.KeyTenderApp
import de.wagnerflo.keytender.R
import de.wagnerflo.keytender.core.Outcome
import de.wagnerflo.keytender.core.Prepared
import de.wagnerflo.keytender.data.Assessment
import de.wagnerflo.keytender.data.CertStatus
import de.wagnerflo.keytender.data.Profile
import de.wagnerflo.keytender.data.Thresholds
import de.wagnerflo.keytender.ui.common.Remaining
import de.wagnerflo.keytender.ui.common.RoleDialogState
import de.wagnerflo.keytender.ui.common.hasLocalNetworkAccess
import de.wagnerflo.keytender.ui.common.minuteTicker
import de.wagnerflo.keytender.ui.common.stateForUi
import de.wagnerflo.keytender.ui.common.text
import de.wagnerflo.keytender.work.Scheduler
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.time.Instant

/** One card on the overview. */
data class ProfileCard(
    val alias: String,
    val commonName: String,
    val assessment: Assessment,
    val needsToken: Boolean,
    val remaining: Remaining?,
)

class OverviewViewModel(app: Application) : AndroidViewModel(app) {
    private val keyTender = app as KeyTenderApp
    private val core = keyTender.core
    private val repository = keyTender.repository

    /** Null until loaded. */
    val cards: StateFlow<List<ProfileCard>?> =
        combine(
            repository.profiles,
            repository.statuses,
            minuteTicker,
        ) {
            profiles, statuses, now ->
            profileCards(profiles, statuses, now)
        }.stateForUi(viewModelScope, null)

    /** Null until known. */
    var roleHeld by mutableStateOf<Boolean?>(null)
        private set

    var busy by mutableStateOf(false)
        private set

    /** For the snackbar; the screen clears it once shown. */
    var message by mutableStateOf<String?>(null)

    val roleDialog = RoleDialogState()

    /** Notifications are on in KeyTender, but Android blocks them. */
    var notificationsBlocked by mutableStateOf(false)
        private set

    /**
     * "Allow background usage" is off (App battery usage: Restricted):
     * the background jobs do not run.
     */
    var backgroundRestricted by mutableStateOf(false)
        private set

    /**
     * Android 17: no access to the local network, where the CA usually
     * is.
     */
    var localNetworkBlocked by mutableStateOf(false)
        private set

    /**
     * On every resume: role, notifications and background usage may
     * have been changed in Android's settings meanwhile.
     */
    fun refresh() {
        viewModelScope.launch {
            roleHeld = core.roleHeld()
            val settings = repository.currentConfig().settings
            notificationsBlocked =
                settings.notifications && !keyTender.notifier.canPost()
            backgroundRestricted = getApplication<Application>()
                .getSystemService(ActivityManager::class.java)
                .isBackgroundRestricted
            localNetworkBlocked =
                !hasLocalNetworkAccess(getApplication())
        }
    }

    /**
     * "Turn off" on the banner: the user wants no notifications; stop
     * asking.
     */
    fun turnOffNotifications() {
        viewModelScope.launch {
            repository.updateSettings { it.copy(notifications = false) }
            notificationsBlocked = false
        }
    }

    /**
     * Requests the role again with the stored policy, e.g. after it was
     * lost.
     */
    fun requestRole() =
        act {
            val policy = repository.currentConfig().policy
            when (val prepared = core.preparePolicy(policy)) {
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
                else R.string.role_dialog_cancelled,
            )
            if (confirmed)
                Scheduler.checkNow(getApplication())
            return
        }
        act {
            message = when (val outcome = core.confirm(change)) {
                Outcome.Done -> text(R.string.role_granted)
                is Outcome.Failed -> text(outcome.failure)
                is Outcome.Invalid ->
                    outcome.problems.joinToString("\n") { text(it) }
            }
            roleHeld = core.roleHeld()
            // Notifications (e.g. "role lost") and retries follow the
            // new state.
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

/**
 * Top level (not in the ViewModel) so unit tests need no Android
 * classes.
 */
fun profileCards(
    profiles: List<Profile>,
    statuses: Map<String, CertStatus>,
    now: Instant,
): List<ProfileCard> =
    profiles.map { p ->
        val status = statuses[p.alias]
        val assessment = Thresholds.assess(p, status, now)
        ProfileCard(
            alias = p.alias,
            commonName = p.commonName,
            assessment = assessment,
            needsToken = status?.needsToken == true,
            remaining =
                Remaining.of(assessment.remaining, assessment.lifetime),
        )
    }
