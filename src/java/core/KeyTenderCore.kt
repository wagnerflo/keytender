package de.wagnerflo.keytender.core

import de.wagnerflo.keytender.ca.CaBackend
import de.wagnerflo.keytender.ca.CaException
import de.wagnerflo.keytender.ca.ClientIdentity
import de.wagnerflo.keytender.ca.Credential
import de.wagnerflo.keytender.data.aliasFromCommonName
import de.wagnerflo.keytender.data.Assessment
import de.wagnerflo.keytender.data.CertHealth
import de.wagnerflo.keytender.data.CertStatus
import de.wagnerflo.keytender.data.Config
import de.wagnerflo.keytender.data.ErrorInfo
import de.wagnerflo.keytender.data.KeyStorage
import de.wagnerflo.keytender.data.KeyTenderRepository
import de.wagnerflo.keytender.data.LogEventType
import de.wagnerflo.keytender.data.PolicyEntry
import de.wagnerflo.keytender.data.Problem
import de.wagnerflo.keytender.data.Profile
import de.wagnerflo.keytender.data.Thresholds
import de.wagnerflo.keytender.data.Validation
import de.wagnerflo.keytender.pki.buildCsr
import de.wagnerflo.keytender.pki.Fingerprint
import de.wagnerflo.keytender.pki.TokenClaims
import de.wagnerflo.keytender.platform.CredentialPlatform
import de.wagnerflo.keytender.platform.PlatformException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.ProviderException
import java.security.PublicKey
import java.security.cert.X509Certificate
import java.security.spec.X509EncodedKeySpec
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Base64

/** The last error of a profile whose token got lost. */
private const val INTERRUPTED =
    "KeyTender was interrupted before it got a certificate; enroll " +
        "again with a new token"

/**
 * Everything the app does: enroll, renew, check, change the policy,
 * delete a profile. Combines the repository, the platform layer and the
 * CA backend and keeps the rules found in the spike (see design.md,
 * "Core" and "Spike results"). UI and worker only call this class;
 * there is one instance per process.
 *
 * Expected failures (CaException, PlatformException, and what signing
 * with a KeyChain key throws: GeneralSecurityException,
 * ProviderException) are recorded in status and log and returned as
 * [Outcome]/[CheckResult]; anything else is a bug and is thrown.
 */
class KeyTenderCore(
    private val repository: KeyTenderRepository,
    private val platform: CredentialPlatform,
    private val backends: (Profile) -> CaBackend,
    private val clock: Clock,
) {
    /** Worker and UI share the process; one operation at a time. */
    private val lock = Mutex()

    /**
     * The stored draft belongs to a dialog whose result is still
     * expected, so a check leaves it to [confirm]. False after a
     * restart.
     */
    private var draftOpen = false

    // --- Wizard helpers ----------------------------------------------

    /** The alias a new profile with this CN would get. */
    suspend fun aliasFor(commonName: String): String =
        aliasFromCommonName(
            commonName.trim(),
            currentAliases(repository.currentConfig()),
        )

    /**
     * Wizard step 1: is the CA reachable and does it have this root?
     */
    suspend fun checkCa(
        caUrl: String,
        rootFingerprint: String,
    ): RootCheck {
        val draft = draftProfile(
            "check", "check", caUrl, rootFingerprint)
        val problems = Validation.profile(draft)
        if (problems.isNotEmpty())
            return RootCheck.Invalid(problems)
        return try {
            RootCheck.Ok(backends(draft).fetchRoot())
        } catch (e: CaException) {
            RootCheck.Failed(Failure.of(e))
        }
    }

    /**
     * Wizard step 4: what is wrong with the token for this CN; empty if
     * it looks usable. Sends nothing.
     */
    fun checkToken(token: String, commonName: String): List<Problem> =
        tokenProblems(parseToken(token), commonName.trim())

    // --- Reading, for the UI -----------------------------------------

    /**
     * Whether KeyTender holds the role; false if Android cannot tell.
     */
    suspend fun roleHeld(): Boolean =
        try {
            platform.isManagementApp()
        } catch (e: PlatformException) {
            false
        }

    /**
     * The chain KeyChain holds for [alias]; null without certificate,
     * key or role.
     */
    suspend fun certificateChain(
        alias: String,
    ): List<X509Certificate>? =
        try {
            platform.certificateChain(alias)
        } catch (e: PlatformException) {
            null
        }

    // --- Changes without the role dialog -----------------------------

    /**
     * "Edit" in the profile: only the thresholds can change. Returns
     * the problems; empty means saved.
     */
    suspend fun updateThresholds(
        alias: String,
        renewBeforeDays: Int,
        warnBeforeDays: Int,
    ): List<Problem> =
        lock.withLock {
            val profile = profile(alias)
                ?: return@withLock listOf(Problem.ProfileGone)
            val updated = profile.copy(
                renewBeforeDays = renewBeforeDays,
                warnBeforeDays = warnBeforeDays,
            )
            val problems = Validation.profile(updated)
            if (problems.isEmpty())
                repository.updateProfile(alias) { updated }
            problems
        }

    // --- Changes with the role dialog: prepare -----------------------

    /**
     * Checks everything that can be checked before the dialog: the
     * input, the token (subject = CN, not expired) and the CA (root
     * fetched and verified). Stores only a draft of the profile, for
     * the case that the app dies during the dialog; end it with
     * [confirm] or [releaseDraft].
     */
    suspend fun prepareNewProfile(
        caUrl: String,
        rootFingerprint: String,
        commonName: String,
        token: String,
        targets: List<AppTarget>,
    ): Prepared {
        // Gets its alias below; the CA does not need it.
        val unnamed = draftProfile(
            "check", commonName, caUrl, rootFingerprint)
        val claims = parseToken(token)
        val problems = Validation.profile(unnamed) +
            tokenProblems(claims, unnamed.commonName)
        if (problems.isNotEmpty())
            return Prepared.Invalid(problems)

        val root = try {
            backends(unnamed).fetchRoot()
        } catch (e: CaException) {
            return Prepared.Failed(Failure.of(e))
        }
        // Only now, and at once: a check can add a profile while the CA
        // is asked.
        return lock.withLock {
            // The new draft would replace one that is confirmed.
            takeOverDraft()
            val config = repository.currentConfig()
            val taken = currentAliases(config)
            val alias = aliasFromCommonName(unnamed.commonName, taken)
            val entries = config.policy + targets.map {
                PolicyEntry(it.packageName, it.host, it.port, alias)
            }
            val conflicts = Validation.policy(entries, taken + alias)
            if (conflicts.isNotEmpty())
                return@withLock Prepared.Invalid(conflicts)
            val alreadyNamed =
                try {
                    alias in platform.policyAliases().orEmpty()
                } catch (e: PlatformException) {
                    true
                }
            val profile = unnamed.copy(alias = alias)
            draftOpen = true
            repository.setDraft(profile, needsEntry = alreadyNamed)
            Prepared.Ready(
                RoleChange.NewProfile(
                    profile, root, entries, taken + alias, roleHeld(),
                    token.trim(), claims!!.sans,
                ),
            )
        }
    }

    /**
     * The Access screen: [entries] is the complete new app policy.
     *
     * Waits for a profile that is still being deleted: once Android has
     * a policy naming it, apps get an alias without a key.
     */
    suspend fun preparePolicy(entries: List<PolicyEntry>): Prepared =
        lock.withLock {
            val aliases = currentAliases(repository.currentConfig())
            val problems = Validation.policy(entries, aliases)
            if (problems.isNotEmpty())
                return@withLock Prepared.Invalid(problems)
            Prepared.Ready(
                RoleChange.Policy(entries, aliases, roleHeld()))
        }

    /**
     * The profile's app entries go; its anchor keeps the alias in the
     * policy until the key is removed. Waits like [preparePolicy].
     */
    suspend fun prepareDeleteProfile(alias: String): Prepared =
        lock.withLock {
            val config = repository.currentConfig()
            if (config.profiles.none { it.alias == alias })
                return@withLock Prepared.Invalid(
                    listOf(Problem.ProfileGone))
            val entries = config.policy.filterNot { it.alias == alias }
            Prepared.Ready(
                RoleChange.DeleteProfile(
                    alias, entries, currentAliases(config), roleHeld()),
            )
        }

    // --- Changes with the role dialog: confirm -----------------------

    /** Only after the role dialog returned RESULT_OK. */
    suspend fun confirm(change: RoleChange): Outcome =
        lock.withLock {
            when (change) {
                is RoleChange.NewProfile -> confirmNewProfile(change)
                is RoleChange.Policy -> confirmPolicy(change)
                is RoleChange.DeleteProfile -> confirmDelete(change)
            }
        }

    /**
     * The role dialog for a new profile is over, but there is no change
     * to [confirm]: cancelled, or [confirmed] although the UI lost the
     * change in a restart. Then the next [check] takes the draft over.
     */
    suspend fun releaseDraft(confirmed: Boolean) =
        lock.withLock {
            draftOpen = false
            // Confirmed: no further proof needed.
            val draft = repository.currentConfig().draft
            repository.setDraft(draft.takeIf { confirmed })
        }

    private suspend fun confirmNewProfile(
        change: RoleChange.NewProfile,
    ): Outcome {
        val profile = change.profile
        val alias = profile.alias
        // Must not happen, as there is only one window, but storing it
        // would fail.
        if (alias in currentAliases(repository.currentConfig())) {
            return Outcome.Invalid(listOf(Problem.ProfileExists))
        }
        // Until enrolling succeeds or fails: if the app dies meanwhile,
        // the token is lost.
        repository.updateStatus(alias) { it.interrupted() }
        repository.addProfile(profile)
        repository.setPolicy(change.entries)
        logRoleConfirmed(change)
        val outcome = attempt({ recordError(alias, it) }) {
            // First thing after OK: apps may ask for the alias right
            // away, and an alias without a key crashes KeyChain.
            val publicKey = keyFor(profile)
            ensureKeys(except = alias)
            enrollWith(profile, change.token, change.sans, publicKey)
        }
        // The same token may still work.
        if (outcome is Outcome.Failed)
            repository.updateStatus(alias) {
                it.copy(needsToken = false)
            }
        return outcome
    }

    private suspend fun confirmPolicy(
        change: RoleChange.Policy,
    ): Outcome {
        repository.setPolicy(change.entries)
        logRoleConfirmed(change)
        return ensureKeys()?.let { Outcome.Failed(it) } ?: Outcome.Done
    }

    private suspend fun confirmDelete(
        change: RoleChange.DeleteProfile,
    ): Outcome {
        val alias = change.alias
        repository.setPolicy(change.entries)
        val othersLeft = repository.currentConfig().profiles
            .any { it.alias != alias }
        try {
            platform.removeKey(alias)
        } catch (e: PlatformException) {
            // Giving up the role below removes the key anyway;
            // otherwise keep the profile.
            if (othersLeft)
                return recordError(alias, Failure.of(e))
        }
        repository.removeProfile(alias)
        repository.log(
            LogEventType.PROFILE_DELETED, alias,
            "Key and certificate removed",
        )
        if (!othersLeft) {
            // No key left that could be lost; the settings stop listing
            // KeyTender.
            runCatching { platform.giveUpRole() }
            repository.log(
                LogEventType.ROLE_GIVEN_UP, null, "No profiles left")
        }
        return Outcome.Done
    }

    // --- Operations without dialog -----------------------------------

    /**
     * Enroll again with a new token, e.g. after needsToken or a lost
     * key. Keeps an existing key.
     */
    suspend fun enroll(
        alias: String,
        token: String,
    ): Outcome =
        lock.withLock {
            val profile = profile(alias)
                ?: return@withLock Outcome.Invalid(
                    listOf(Problem.ProfileGone))
            val claims = parseToken(token)
            val problems = tokenProblems(claims, profile.commonName)
            if (problems.isNotEmpty())
                return@withLock Outcome.Invalid(problems)
            attempt({ recordError(alias, it) }) {
                enrollWith(
                    profile, token.trim(), claims!!.sans,
                    keyFor(profile),
                )
            }
        }

    /**
     * "Renew now": always tries, regardless of thresholds, backoff and
     * needsToken.
     */
    suspend fun renew(alias: String): Outcome =
        lock.withLock {
            val profile = profile(alias)
                ?: return@withLock Outcome.Invalid(
                    listOf(Problem.ProfileGone))
            renewOnce(profile, checkInterval(), backends(profile))
        }

    /**
     * The worker's and app start's entry point: role, policy, keys,
     * then per profile status, assessment and renewal if due.
     */
    suspend fun check(): CheckResult =
        lock.withLock {
            takeOverDraft()
            val config = repository.currentConfig()
            if (config.profiles.isEmpty())
                return@withLock CheckResult(
                    roleLost = false, profiles = emptyList())
            val state = repository.currentState()
            // Each logged once when the role changes, not on every
            // check.
            val roleEvents = setOf(
                LogEventType.ROLE_LOST,
                LogEventType.ROLE_GRANTED,
                LogEventType.ROLE_GIVEN_UP,
            )
            val last =
                state.log.lastOrNull { it.type in roleEvents }?.type
            val wasLost = last == LogEventType.ROLE_LOST
            if (!roleHeld()) {
                val failure = Failure(
                    Failure.Kind.ROLE_MISSING,
                    "KeyTender is no longer the credential " +
                        "management app",
                )
                if (!wasLost)
                    repository.log(
                        LogEventType.ROLE_LOST, null, failure.message)
                return@withLock CheckResult(
                    roleLost = true,
                    profiles = config.profiles.map {
                        ProfileCheck(
                            it.alias,
                            assess(it, state.statuses[it.alias]),
                            renewed = false,
                            failure = failure,
                            needsToken = false,
                        )
                    },
                )
            }
            // Usually logged by confirm, but the app may have been
            // restarted during the dialog.
            if (wasLost)
                repository.log(
                    LogEventType.ROLE_GRANTED, null,
                    "KeyTender is the credential management app",
                )
            adoptActivePolicy(config)
            ensureKeys()
            val cap = checkInterval()
            // One backend per CA: it keeps the root, so a run fetches
            // it only once.
            val shared = HashMap<Any, CaBackend>()
            val profiles = config.profiles.map { p ->
                val ca = Triple(p.backend, p.caUrl, p.rootFingerprint)
                checkProfile(p, cap) {
                    shared.getOrPut(ca) { backends(p) }
                }
            }
            CheckResult(
                roleLost = false,
                profiles = profiles,
                // The earliest backoff retry; profiles that need a
                // token are not retried automatically.
                nextAttempt = repository.currentState().statuses.values
                    .filter { it.failedAttempts > 0 && !it.needsToken }
                    .mapNotNull { it.nextAttempt }
                    .minOrNull(),
            )
        }

    // --- Check parts -------------------------------------------------

    /**
     * The app died after the user confirmed a new profile at Android
     * but before it was stored. If Android's policy names the draft's
     * alias (see also [Config.draftNeedsEntry]), the dialog was
     * confirmed. Then store the profile and adopt the policy; the next
     * check or [confirm] generates the key. The token is lost, so the
     * profile needs a new one.
     */
    private suspend fun takeOverDraft() {
        if (draftOpen)
            return
        val config = repository.currentConfig()
        val draft = config.draft ?: return
        val alias = draft.alias
        // Must not happen, but storing it would fail on every check.
        if (config.profiles.any { it.alias == alias }) {
            repository.setDraft(null)
            return
        }
        val confirmed =
            try {
                if (config.draftNeedsEntry)
                    platform.activePolicy().orEmpty()
                        .any { it.alias == alias }
                else
                    alias in platform.policyAliases().orEmpty()
            } catch (e: PlatformException) {
                false
            }
        // Or not yet: the dialog may still be open.
        if (!confirmed)
            return
        repository.updateStatus(
            alias, LogEventType.ERROR, INTERRUPTED) {
            it.interrupted()
        }
        repository.addProfile(draft)
        // For further profiles the role was held before, or the check
        // logs that it is back.
        if (config.profiles.isEmpty())
            repository.log(
                LogEventType.ROLE_GRANTED, null,
                "KeyTender is the credential management app",
            )
        // The next dialog is based on the stored policy.
        adoptActivePolicy(repository.currentConfig())
    }

    private suspend fun checkProfile(
        profile: Profile,
        cap: Duration,
        backend: () -> CaBackend,
    ): ProfileCheck {
        val alias = profile.alias
        try {
            // Status from what KeyChain actually holds.
            val chain = platform.certificateChain(alias)
            val storage = chain?.let {
                runCatching { platform.keyStorage(alias) }.getOrNull()
            }
            repository.updateStatus(alias) {
                it.withCertificate(chain?.first(), storage)
                    .copy(lastCheck = now())
            }
        } catch (e: PlatformException) {
            val failure = Failure.of(e)
            // A retry that is due has failed too: move it on, or the
            // worker would run again at once.
            val retryDue = status(alias).nextAttempt
                ?.let { !now().isBefore(it) } ?: false
            if (retryDue)
                recordRenewalFailure(alias, failure, cap)
            else
                recordCheckError(alias, failure)
            return ProfileCheck(
                alias,
                assess(profile, status(alias)),
                renewed = false,
                failure = failure,
                needsToken = status(alias).needsToken,
            )
        }
        val read = status(alias)
        val found = assess(profile, read)
        // Nothing to renew: drop a planned retry, e.g. after a failed
        // "Renew now". With a valid certificate an old error no longer
        // matters either; without one it says why there is none.
        if (!found.renewalDue && !read.needsToken)
            repository.updateStatus(alias) {
                it.copy(
                    failedAttempts = 0,
                    nextAttempt = null,
                    lastError = it.lastError.takeIf {
                        found.health == CertHealth.NO_CERTIFICATE },
                )
            }
        val before = status(alias)
        val assessment = assess(profile, before)
        val attemptDue =
            before.nextAttempt?.let { !now().isBefore(it) } ?: true
        if (!assessment.renewalDue || before.needsToken || !attemptDue)
            return ProfileCheck(
                alias, assessment, renewed = false, failure = null,
                needsToken = before.needsToken,
                lastFailure = lastFailure(before),
            )
        val outcome = renewOnce(profile, cap, backend())
        val after = status(alias)
        return ProfileCheck(
            alias,
            assess(profile, after),
            renewed = outcome is Outcome.Done,
            failure = (outcome as? Outcome.Failed)?.failure,
            needsToken = after.needsToken,
            lastFailure = lastFailure(after),
        )
    }

    /**
     * Android is the truth: adopt its policy if it differs from the
     * stored one, e.g. because the app died between the dialog and
     * saving. But only a policy our own dialog could have produced,
     * which names every profile's alias (entry or anchor). Anything
     * else is not adopted: the stored policy is what "Request role
     * again" sends, so it must not be lost.
     */
    private suspend fun adoptActivePolicy(config: Config) {
        val active: List<PolicyEntry>
        val activeAliases: Set<String>
        try {
            active = platform.activePolicy() ?: return
            activeAliases = platform.policyAliases() ?: return
        } catch (e: PlatformException) {
            return
        }
        if (!activeAliases.containsAll(currentAliases(config)))
            return
        val aliases = currentAliases(config)
        val usable = active.filter {
            Validation.policy(listOf(it), aliases).isEmpty()
        }
        // Compared after filtering: an entry that is never adopted must
        // not count as a difference on every check.
        if (usable.toSet() == config.policy.toSet())
            return
        repository.setPolicy(usable)
        repository.log(
            LogEventType.POLICY_CHANGED, null,
            "Adopted the policy Android holds",
        )
    }

    /**
     * Every profile's alias is in the policy (app entry or anchor), so
     * every profile must have a key: an app asking for an alias without
     * one crashes KeyChain. A failure is recorded in its profile and
     * does not stop the others; returns the first one.
     */
    private suspend fun ensureKeys(except: String? = null): Failure? {
        var first: Failure? = null
        for (profile in repository.currentConfig().profiles) {
            if (profile.alias == except)
                continue
            try {
                ensureKey(profile)
            } catch (e: PlatformException) {
                val failure = Failure.of(e)
                recordCheckError(profile.alias, failure)
                first = first ?: failure
            }
        }
        return first
    }

    /**
     * A key that is missing although the profile had a certificate or a
     * public key was lost (role removed): only a new token helps.
     */
    private suspend fun ensureKey(profile: Profile) {
        val alias = profile.alias
        if (platform.hasKey(alias))
            return
        val wasLost =
            profile.publicKey != null || status(alias).serial != null
        generate(profile)
        if (wasLost) {
            val message =
                "The key was lost; enroll again with a new token"
            val error = ErrorInfo(
                now(), message, Failure.Kind.KEY_MISSING.name)
            repository.updateStatus(
                alias, LogEventType.ERROR, message) {
                it.withCertificate(null, it.keyStorage)
                    .copy(needsToken = true, lastError = error)
            }
        }
    }

    // --- Keys, enrollment, renewal -----------------------------------

    /**
     * The public key for a CSR. Reuses an existing key (apps may cache
     * it). Only a key with neither a certificate nor a stored public
     * key is replaced: there is no other way to get its public key, and
     * no app uses a key without a certificate.
     */
    private suspend fun keyFor(profile: Profile): PublicKey {
        val alias = profile.alias
        if (!platform.hasKey(alias))
            return generate(profile)
        platform.certificateChain(alias)?.let {
            return it.first().publicKey
        }
        profile.publicKey?.let {
            val der = Base64.getDecoder().decode(it)
            return KeyFactory.getInstance("EC")
                .generatePublic(X509EncodedKeySpec(der))
        }
        platform.removeKey(alias)
        return generate(profile)
    }

    private suspend fun generate(profile: Profile): PublicKey {
        val key = platform.generateKey(profile.alias)
        val encoded =
            Base64.getEncoder().encodeToString(key.publicKey.encoded)
        repository.updateProfile(profile.alias) {
            it.copy(publicKey = encoded)
        }
        repository.updateStatus(profile.alias) {
            it.copy(keyStorage = key.storage)
        }
        return key.publicKey
    }

    private suspend fun enrollWith(
        profile: Profile,
        token: String,
        sans: List<String>,
        publicKey: PublicKey,
    ) {
        val alias = profile.alias
        val csr = buildCsr(
            profile.commonName, sans, publicKey,
            platform.privateKey(alias),
        )
        val chain =
            backends(profile).enroll(csr, Credential.Token(token))
        platform.setCertificate(alias, chain)
        val storage =
            runCatching { platform.keyStorage(alias) }.getOrNull()
        repository.updateStatus(
            alias, LogEventType.ENROLLED, describe(chain.first())) {
            it.withCertificate(chain.first(), storage).succeeded()
        }
    }

    private suspend fun renewOnce(
        profile: Profile,
        cap: Duration,
        backend: CaBackend,
    ): Outcome {
        val alias = profile.alias
        return attempt({ recordRenewalFailure(alias, it, cap) }) {
            val current = platform.certificateChain(alias)
                ?: return recordRenewalFailure(
                    alias,
                    Failure(
                        Failure.Kind.NO_CERTIFICATE,
                        "No certificate to renew; enroll first",
                    ),
                    cap,
                )
            val identity = ClientIdentity(
                alias, platform.privateKey(alias), current)
            val renewed = backend.renew(identity)
            platform.setCertificate(alias, renewed)
            val storage =
                runCatching { platform.keyStorage(alias) }.getOrNull()
            repository.updateStatus(
                alias, LogEventType.RENEWED, describe(renewed.first()),
            ) {
                it.withCertificate(renewed.first(), storage).succeeded()
            }
        }
    }

    /**
     * Failed renewal: count it, schedule the next attempt, and log it –
     * an unreachable CA only on the first failure in a row, so the log
     * does not fill up while away from home.
     */
    private suspend fun recordRenewalFailure(
        alias: String,
        failure: Failure,
        cap: Duration,
    ): Outcome {
        val before = status(alias)
        val failures = before.failedAttempts + 1
        val logIt = failure.kind != Failure.Kind.UNREACHABLE ||
            before.failedAttempts == 0
        val refused = failure.kind == Failure.Kind.RENEWAL_REFUSED
        repository.updateStatus(
            alias, LogEventType.ERROR.takeIf { logIt }, failure.message,
        ) {
            it.copy(
                failedAttempts = failures,
                lastError = errorInfo(failure),
                nextAttempt = now().plus(backoffDelay(failures, cap)),
                needsToken = it.needsToken || refused,
            )
        }
        return Outcome.Failed(failure)
    }

    /**
     * Runs [block]; [record] gets an expected failure (see the class
     * comment), anything else is thrown.
     */
    private inline fun attempt(
        record: (Failure) -> Outcome,
        block: () -> Unit,
    ): Outcome =
        try {
            block()
            Outcome.Done
        } catch (e: Exception) {
            val expected = e is CaException ||
                e is PlatformException ||
                e is GeneralSecurityException ||
                e is ProviderException
            if (!expected)
                throw e
            record(Failure.of(e))
        }

    private suspend fun recordError(
        alias: String,
        failure: Failure,
    ): Outcome {
        repository.updateStatus(
            alias, LogEventType.ERROR, failure.message) {
            it.copy(lastError = errorInfo(failure))
        }
        return Outcome.Failed(failure)
    }

    /**
     * An error that has nothing to do with enrolling. Without a
     * certificate the last error says why there is none, so it stays,
     * and the new one only goes to the log.
     */
    private suspend fun recordCheckError(
        alias: String,
        failure: Failure,
    ) {
        repository.updateStatus(
            alias, LogEventType.ERROR, failure.message) {
            val keep = it.serial == null && it.lastError != null
            if (keep) it else it.copy(lastError = errorInfo(failure))
        }
    }

    private suspend fun logRoleConfirmed(change: RoleChange) {
        val detail = "${change.entries.size} app entries"
        val type =
            if (change.roleWasHeld) LogEventType.POLICY_CHANGED
            else LogEventType.ROLE_GRANTED
        repository.log(type, null, detail)
    }

    // --- Small helpers -----------------------------------------------

    private fun CertStatus.withCertificate(
        leaf: X509Certificate?,
        storage: KeyStorage?,
    ): CertStatus =
        copy(
            serial = leaf?.serialNumber?.toString(16),
            notBefore = leaf?.notBefore?.toInstant(),
            notAfter = leaf?.notAfter?.toInstant(),
            keyStorage = storage ?: keyStorage,
        )

    private fun errorInfo(failure: Failure) =
        ErrorInfo(now(), failure.message, failure.kind.name)

    private fun lastFailure(status: CertStatus): Failure? =
        status.lastError?.toFailure()

    private fun CertStatus.interrupted(): CertStatus =
        copy(
            needsToken = true,
            lastError = ErrorInfo(
                now(), INTERRUPTED, Failure.Kind.INTERRUPTED.name),
        )

    private fun CertStatus.succeeded(): CertStatus =
        copy(
            lastRenewal = now(),
            lastCheck = now(),
            nextAttempt = null,
            failedAttempts = 0,
            lastError = null,
            needsToken = false,
        )

    private suspend fun profile(alias: String): Profile? =
        repository.currentConfig().profiles.find { it.alias == alias }

    private suspend fun status(alias: String): CertStatus =
        repository.currentState().statuses[alias] ?: CertStatus()

    private fun assess(
        profile: Profile,
        status: CertStatus?,
    ): Assessment =
        Thresholds.assess(profile, status, now())

    private suspend fun checkInterval(): Duration {
        val hours =
            repository.currentConfig().settings.checkIntervalHours
        return Duration.ofHours(hours.toLong())
    }

    private fun now(): Instant = clock.instant()

    private fun currentAliases(config: Config): Set<String> =
        config.profiles.mapTo(HashSet()) { it.alias }

    private fun draftProfile(
        alias: String,
        commonName: String,
        caUrl: String,
        rootFingerprint: String,
    ) =
        Profile(
            alias = alias,
            commonName = commonName.trim(),
            caUrl = caUrl.trim().trimEnd('/'),
            rootFingerprint = Fingerprint.normalize(rootFingerprint),
        )

    private fun parseToken(token: String): TokenClaims? =
        runCatching { TokenClaims.parse(token) }.getOrNull()

    /**
     * Before anything is sent: the token is for this CN and still
     * valid. Its signature is step-ca's job.
     */
    private fun tokenProblems(
        claims: TokenClaims?,
        commonName: String,
    ): List<Problem> =
        buildList {
            if (claims == null) {
                add(Problem.NotAToken)
                return@buildList
            }
            val subject = claims.sub
            if (subject == null)
                add(Problem.TokenWithoutSubject)
            else if (subject != commonName)
                add(Problem.TokenForOtherCn(subject, commonName))
            claims.exp?.let {
                if (!Instant.ofEpochSecond(it).isAfter(now()))
                    add(Problem.TokenExpired)
            }
        }

    private fun describe(cert: X509Certificate) =
        "serial ${cert.serialNumber.toString(16)}, " +
            "valid until ${cert.notAfter.toInstant()}"
}
