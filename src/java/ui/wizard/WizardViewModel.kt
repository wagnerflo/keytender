package de.wagnerflo.keytender.ui.wizard

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import de.wagnerflo.keytender.KeyTenderApp
import de.wagnerflo.keytender.R
import de.wagnerflo.keytender.core.AppTarget
import de.wagnerflo.keytender.core.Outcome
import de.wagnerflo.keytender.core.Prepared
import de.wagnerflo.keytender.core.RoleChange
import de.wagnerflo.keytender.core.RootCheck
import de.wagnerflo.keytender.data.aliasFromCommonName
import de.wagnerflo.keytender.pki.TokenClaims
import de.wagnerflo.keytender.ui.common.RoleDialogState
import de.wagnerflo.keytender.ui.common.text
import de.wagnerflo.keytender.work.Scheduler
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant

enum class WizardStep { CA, IDENTITY, ACCESS, ENROLLMENT, SUMMARY }

/**
 * After the role dialog was confirmed: the profile exists, enrolled or
 * not.
 */
data class Created(
    val alias: String,
    val error: String?,
    val packages: List<String>,
)

/**
 * The wizard's values live only here (see design.md, "Profile wizard"):
 * only a draft without the token is stored before the role dialog
 * returns OK, a cancelled dialog keeps them for another try, and
 * leaving the wizard discards them. The token is not put into saved
 * state.
 */
class WizardViewModel(app: Application) : AndroidViewModel(app) {
    private val keyTender = app as KeyTenderApp
    private val core = keyTender.core

    var step by mutableStateOf(WizardStep.CA)
        private set

    // Step 1: CA
    var caUrl by mutableStateOf("")
        private set
    var fingerprint by mutableStateOf("")
        private set
    /**
     * Subject of the root fetched with "Check"; null until checked
     * (again).
     */
    var rootSubject by mutableStateOf<String?>(null)
        private set
    var caProblems by mutableStateOf<List<String>>(emptyList())
        private set
    /**
     * The profile URL and fingerprint were taken from; null once they
     * are edited or cleared.
     */
    var prefilledFrom by mutableStateOf<String?>(null)
        private set

    // Step 2: Identity
    var commonName by mutableStateOf("")
    /** Aliases of the existing profiles; null until loaded. */
    private var taken by mutableStateOf<Set<String>?>(null)
    val alias: String? get() {
        val t = taken ?: return null
        val cn = commonName.trim()
        if (cn.isEmpty())
            return null
        return aliasFromCommonName(cn, t)
    }

    // Step 3: Access
    val targets = mutableStateListOf<AppTarget>()

    // Step 4: Enrollment
    var token by mutableStateOf("")
        private set
    /**
     * Bumped when the token expires: time passing alone does not
     * recompose.
     */
    private var expiredTick by mutableIntStateOf(0)
    private var expiryJob: Job? = null
    val tokenProblems: List<String> get() {
        // read, so the problems are computed again when the token
        // expires
        expiredTick
        return if (token.isBlank()) emptyList()
        else core.checkToken(token, commonName).map { text(it) }
    }
    val tokenExpiry: Instant? get() = runCatching {
        TokenClaims.parse(token).exp?.let(Instant::ofEpochSecond)
    }.getOrNull()

    // Step 5: Summary
    var busy by mutableStateOf(false)
        private set
    var problems by mutableStateOf<List<String>>(emptyList())
        private set
    var created by mutableStateOf<Created?>(null)
        private set
    /** For the snackbar; the screen clears it once shown. */
    var message by mutableStateOf<String?>(null)
    val roleDialog = RoleDialogState()

    init {
        viewModelScope.launch {
            // A check can add a profile meanwhile (the draft of an
            // earlier wizard). While this wizard creates one, that one
            // must not count.
            keyTender.repository.profiles.collect { profiles ->
                if (!busy)
                    taken = profiles.mapTo(HashSet()) { it.alias }
            }
        }
        viewModelScope.launch {
            val config = keyTender.repository.currentConfig()
            // A second profile usually comes from the same CA.
            config.profiles.lastOrNull()?.let {
                if (caUrl.isEmpty() && fingerprint.isEmpty()) {
                    caUrl = it.caUrl
                    fingerprint = it.rootFingerprint
                    prefilledFrom = it.alias
                }
            }
        }
    }

    fun updateCaUrl(value: String) {
        caUrl = value.trim()
        caChanged()
    }

    fun updateFingerprint(value: String) {
        fingerprint = value.trim()
        caChanged()
    }

    /** "Other CA": start from empty fields. */
    fun clearCa() {
        caUrl = ""
        fingerprint = ""
        caChanged()
    }

    private fun caChanged() {
        rootSubject = null
        caProblems = emptyList()
        prefilledFrom = null
    }

    fun checkCa() =
        act {
            caProblems = emptyList()
            when (val r = core.checkCa(caUrl, fingerprint)) {
                is RootCheck.Ok ->
                    rootSubject = r.root.subjectX500Principal.name
                is RootCheck.Invalid ->
                    caProblems = r.problems.map { text(it) }
                is RootCheck.Failed ->
                    caProblems = listOf(text(r.failure))
            }
        }

    fun updateToken(value: String) {
        token = value.trim()
        expiryJob?.cancel()
        val expiry = tokenExpiry ?: return
        expiryJob = viewModelScope.launch {
            val left = Duration.between(Instant.now(), expiry)
            delay(left.toMillis().coerceAtLeast(0) + 1_000)
            expiredTick++
        }
    }

    fun addTarget(target: AppTarget) {
        if (target !in targets)
            targets += target
    }

    fun removeTarget(target: AppTarget) {
        targets -= target
    }

    val canProceed: Boolean get() = !busy && when (step) {
        WizardStep.CA -> rootSubject != null
        WizardStep.IDENTITY -> alias != null
        WizardStep.ACCESS -> true
        WizardStep.ENROLLMENT ->
            token.isNotBlank() && tokenProblems.isEmpty()
        WizardStep.SUMMARY -> false
    }

    fun next() {
        if (canProceed)
            step = WizardStep.entries[step.ordinal + 1]
    }

    /** False on the first step: the screen then leaves the wizard. */
    fun back(): Boolean {
        if (step == WizardStep.CA)
            return false
        if (busy)
            return true
        problems = emptyList()
        step = WizardStep.entries[step.ordinal - 1]
        return true
    }

    /**
     * "Create": checks everything again, then opens the role dialog.
     */
    fun create() =
        act {
            problems = emptyList()
            val prepared = core.prepareNewProfile(
                caUrl, fingerprint, commonName, token, targets.toList())
            when (prepared) {
                is Prepared.Ready -> roleDialog.start(prepared.change)
                is Prepared.Invalid ->
                    problems = prepared.problems.map { text(it) }
                is Prepared.Failed ->
                    problems = listOf(text(prepared.failure))
            }
        }

    fun onRoleResult(confirmed: Boolean) {
        val change =
            roleDialog.finish(confirmed) as? RoleChange.NewProfile
        if (change == null) {
            // Confirmed, but no change: restarted during the dialog.
            // The check takes the draft over.
            message = text(
                if (confirmed) R.string.role_dialog_restarted
                else R.string.role_dialog_cancelled,
            )
            act {
                core.releaseDraft(confirmed)
                if (confirmed)
                    Scheduler.checkNow(getApplication())
            }
            return
        }
        act {
            val outcome = core.confirm(change)
            // The profile exists now; a failed enrollment continues
            // with "Enroll again".
            updateToken("")
            val failed = when (outcome) {
                Outcome.Done -> null
                is Outcome.Failed -> text(outcome.failure)
                is Outcome.Invalid ->
                    outcome.problems.joinToString("\n") { text(it) }
            }
            created = Created(
                change.profile.alias,
                failed,
                targets.map { it.packageName }.distinct(),
            )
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
