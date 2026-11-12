package de.wagnerflo.keytender.data

import androidx.datastore.core.DataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.time.Clock

/**
 * The only access to stored data. Reads are Flows that emit the current
 * value and every change; writes are atomic per file.
 *
 * Two files: [config] changes when the user edits something, [state] is
 * written by enrollment, renewal and the worker.
 */
class KeyTenderRepository(
    private val config: DataStore<Config>,
    private val state: DataStore<RuntimeState>,
    private val clock: Clock,
) {
    // --- Reading -----------------------------------------------------

    val profiles: Flow<List<Profile>> =
        config.data.select { it.profiles }
    val policy: Flow<List<PolicyEntry>> =
        config.data.select { it.policy }
    val settings: Flow<Settings> = config.data.select { it.settings }

    /** Servers to suggest when adding an app (see Servers). */
    val servers: Flow<List<KnownServer>> =
        config.data.select { Servers.known(it) }

    fun profile(alias: String): Flow<Profile?> =
        profiles.select { list -> list.find { it.alias == alias } }

    val statuses: Flow<Map<String, CertStatus>> =
        state.data.select { it.statuses }

    fun status(alias: String): Flow<CertStatus?> =
        statuses.select { it[alias] }

    /** Oldest first. */
    val log: Flow<List<LogEvent>> = state.data.select { it.log }

    /** Oldest first. */
    val workerRuns: Flow<List<WorkerRun>> =
        state.data.select { it.workerRuns }

    // --- Profiles ----------------------------------------------------

    /**
     * Fails if the alias exists already or the profile is invalid.
     * Clears the draft in the same write.
     */
    suspend fun addProfile(profile: Profile) {
        Validation.requireValid(Validation.profile(profile))
        config.updateData { c ->
            require(c.profiles.none { it.alias == profile.alias }) {
                "A profile with alias '${profile.alias}' exists already"
            }
            c.copy(profiles = c.profiles + profile, draft = null)
        }
    }

    suspend fun setDraft(draft: Profile?, needsEntry: Boolean = false) {
        config.updateData {
            it.copy(draft = draft, draftNeedsEntry = needsEntry)
        }
    }

    /**
     * Changes a profile in place; the alias cannot change (it names the
     * key).
     */
    suspend fun updateProfile(
        alias: String,
        transform: (Profile) -> Profile,
    ) {
        config.updateData { c ->
            val index = c.profiles.indexOfFirst { it.alias == alias }
            require(index >= 0) { "No profile with alias '$alias'" }
            val updated = transform(c.profiles[index])
            require(updated.alias == alias) {
                "The alias of a profile cannot change"
            }
            Validation.requireValid(Validation.profile(updated))
            val profiles = c.profiles.toMutableList()
            profiles[index] = updated
            c.copy(profiles = profiles)
        }
    }

    /**
     * Removes a profile and its status; log events stay. Fails while
     * policy entries still name the alias: the policy must be changed
     * first, because an alias without a key in the active policy
     * crashes KeyChain.
     *
     * The status goes first: if the app dies between the two writes,
     * a profile without status is left, which the next check repairs
     * from KeyChain. A status without profile would never be cleaned
     * up and could keep the retry job running.
     */
    suspend fun removeProfile(alias: String) {
        requireNotInPolicy(currentConfig(), alias)
        state.updateData { s -> s.copy(statuses = s.statuses - alias) }
        config.updateData { c ->
            requireNotInPolicy(c, alias)
            val profiles = c.profiles.filterNot { it.alias == alias }
            c.copy(profiles = profiles)
        }
    }

    private fun requireNotInPolicy(c: Config, alias: String) {
        val users = c.policy.filter { it.alias == alias }
        require(users.isEmpty()) {
            val names = users.joinToString {
                "${it.packageName} ${it.hostPort}"
            }
            "Alias '$alias' is still used by the policy: $names"
        }
    }

    // --- Policy and settings -----------------------------------------

    /**
     * Call only after Android confirmed the policy (role dialog
     * returned OK). Its servers are recorded for suggestions.
     */
    suspend fun setPolicy(entries: List<PolicyEntry>) {
        config.updateData { c ->
            val aliases = c.profiles.mapTo(HashSet()) { it.alias }
            Validation.requireValid(Validation.policy(entries, aliases))
            val servers =
                Servers.record(c.servers, entries, clock.instant())
            c.copy(policy = entries, servers = servers)
        }
    }

    /**
     * Removes a server from the suggestions; one the policy uses stays
     * suggested.
     */
    suspend fun forgetServer(hostPort: String) {
        config.updateData { c ->
            val servers =
                c.servers.filterNot { it.hostPort == hostPort }
            c.copy(servers = servers)
        }
    }

    suspend fun updateSettings(transform: (Settings) -> Settings) {
        config.updateData { c ->
            val updated = transform(c.settings)
            Validation.requireValid(Validation.settings(updated))
            c.copy(settings = updated)
        }
    }

    // --- Status and log ----------------------------------------------

    /**
     * Changes the status of [alias] and, if [event] is given, appends a
     * log event in the same write, so status and log never disagree.
     */
    suspend fun updateStatus(
        alias: String,
        event: LogEventType? = null,
        detail: String = "",
        transform: (CertStatus) -> CertStatus,
    ) {
        state.updateData { s ->
            val updated = transform(s.statuses[alias] ?: CertStatus())
            val withStatus =
                s.copy(statuses = s.statuses + (alias to updated))
            if (event == null)
                withStatus
            else
                withStatus.appendLog(event, alias, detail)
        }
    }

    suspend fun recordWorkerRun(job: String) {
        state.updateData { s ->
            val run = WorkerRun(clock.instant(), job)
            val runs = (s.workerRuns + run).takeLast(MAX_WORKER_RUNS)
            s.copy(workerRuns = runs)
        }
    }

    suspend fun setNotified(notified: Map<String, NoticeKind>) {
        state.updateData { it.copy(notified = notified) }
    }

    suspend fun log(
        type: LogEventType,
        alias: String? = null,
        detail: String = "",
    ) {
        state.updateData { it.appendLog(type, alias, detail) }
    }

    /**
     * The current value, for code that needs one snapshot instead of a
     * stream.
     */
    suspend fun currentConfig(): Config = config.data.first()

    suspend fun currentState(): RuntimeState = state.data.first()

    private fun RuntimeState.appendLog(
        type: LogEventType,
        alias: String?,
        detail: String,
    ): RuntimeState {
        val short = detail.take(MAX_DETAIL_LENGTH)
        val event = LogEvent(clock.instant(), type, alias, short)
        return copy(log = (log + event).takeLast(MAX_LOG_EVENTS))
    }

    companion object {
        /** Every write rewrites the file, so the log stays small. */
        const val MAX_LOG_EVENTS = 500
        /**
         * Keeps long error texts (e.g. stack traces) out of the log.
         */
        const val MAX_DETAIL_LENGTH = 300
        /** About a week at the default interval, plus retries. */
        const val MAX_WORKER_RUNS = 100
    }
}

/** One part of a stored file, emitted only when it changes. */
private fun <T, R> Flow<T>.select(part: (T) -> R): Flow<R> =
    map { part(it) }.distinctUntilChanged()
