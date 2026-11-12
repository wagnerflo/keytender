@file:UseSerializers(InstantSerializer::class)

package de.wagnerflo.keytender.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import java.time.Instant

// Everything here is stored as JSON in DataStore. Rules for changes:
// - New fields need a default value, so files written by older versions
//   still load.
// - Do not rename fields or @SerialName values; that loses the stored
//   data.

// --- config.json: what the user set up -------------------------------

@Serializable
data class Config(
    val profiles: List<Profile> = emptyList(),
    /**
     * The policy Android confirmed last, as its entries (anchors
     * excluded); only changed after the role dialog returned OK.
     */
    val policy: List<PolicyEntry> = emptyList(),
    val settings: Settings = Settings(),
    /**
     * Servers used in confirmed policies, for suggestions when adding
     * an app; kept after the entries are removed. See Servers.
     */
    val servers: List<KnownServer> = emptyList(),
    /**
     * The new profile a role dialog was opened for, in case the app
     * dies before it can store it. Never the token. See
     * KeyTenderCore.takeOverDraft.
     */
    val draft: Profile? = null,
    /**
     * Android's policy named the draft's alias already before the
     * dialog (the anchor of a deleted profile), so only an app entry
     * for it shows that the user confirmed.
     */
    val draftNeedsEntry: Boolean = false,
)

@Serializable
data class Profile(
    /** KeyChain alias; also the profile's ID. */
    val alias: String,
    val commonName: String,
    val caUrl: String,
    /** SHA-256 of the root certificate, 64 lowercase hex characters. */
    val rootFingerprint: String,
    val backend: Backend = Backend.STEP_CA,
    val keyType: KeyType = KeyType.EC_P384,
    val renewBeforeDays: Int = 20,
    val warnBeforeDays: Int = 7,
    /**
     * Base64 of the DER-encoded public key (SubjectPublicKeyInfo).
     * Stored at key generation because KeyChain has no public key
     * until a certificate is set, and the CSR needs it.
     */
    val publicKey: String? = null,
)

@Serializable
enum class Backend {
    @SerialName("step-ca") STEP_CA,
}

@Serializable
enum class KeyType {
    @SerialName("ec-p384") EC_P384,
}

/**
 * Where a key lives, as reported by KeyInfo. KeyTender always generates
 * keys in the TEE; the others are only ever observed.
 */
@Serializable
enum class KeyStorage {
    @SerialName("tee") TEE,
    @SerialName("strongbox") STRONGBOX,
    /** Secure hardware, but KeyInfo does not say which kind. */
    @SerialName("secure-hardware") SECURE_HARDWARE,
    /** Emulator, devices without secure hardware. */
    @SerialName("software") SOFTWARE,
    /** KeyInfo says nothing about where the key is. */
    @SerialName("unknown") UNKNOWN,
}

/**
 * One app × host:port → alias mapping of the
 * AppUriAuthenticationPolicy.
 */
@Serializable
data class PolicyEntry(
    val packageName: String,
    /** Lowercase host name, no scheme. */
    val host: String,
    val port: Int,
    val alias: String,
) {
    val hostPort: String get() = "$host:$port"
}

/**
 * A host:port that was in a confirmed policy, and the apps it was used
 * with.
 */
@Serializable
data class KnownServer(
    val host: String,
    val port: Int,
    val packageNames: List<String> = emptyList(),
    val lastUsed: Instant? = null,
) {
    val hostPort: String get() = "$host:$port"
}

@Serializable
data class Settings(
    val checkIntervalHours: Int = 6,
    val notifications: Boolean = true,
)

// --- state.json: what the app observed and did -----------------------

@Serializable
data class RuntimeState(
    /** Keyed by alias. */
    val statuses: Map<String, CertStatus> = emptyMap(),
    /** Oldest first, capped at [KeyTenderRepository.MAX_LOG_EVENTS]. */
    val log: List<LogEvent> = emptyList(),
    /**
     * Per notification key (see Notices): the kind shown last. A
     * dismissed notification only returns when the kind gets worse.
     */
    val notified: Map<String, NoticeKind> = emptyMap(),
    /**
     * When the background jobs ran, oldest first, capped at
     * [KeyTenderRepository.MAX_WORKER_RUNS]. Not in the log (routine),
     * but shows whether Doze and standby buckets let the jobs run.
     */
    val workerRuns: List<WorkerRun> = emptyList(),
)

@Serializable
data class WorkerRun(
    val at: Instant,
    /** The job's tag: periodic, retry, now, renew. */
    val job: String,
)

/**
 * What a notification is about, from least to most severe (the order
 * matters).
 */
@Serializable
enum class NoticeKind {
    @SerialName("failing") FAILING,
    @SerialName("warning") WARNING,
    @SerialName("expired") EXPIRED,
    @SerialName("needs-token") NEEDS_TOKEN,
    @SerialName("role-lost") ROLE_LOST,
}

@Serializable
data class CertStatus(
    /** Serial number of the current certificate, lowercase hex. */
    val serial: String? = null,
    val notBefore: Instant? = null,
    val notAfter: Instant? = null,
    /** Where the key actually lives, as reported by KeyInfo. */
    val keyStorage: KeyStorage? = null,
    val lastRenewal: Instant? = null,
    val lastCheck: Instant? = null,
    val nextAttempt: Instant? = null,
    /**
     * Failed renewals since the last success; drives the retry
     * interval. Also reset when a check finds nothing to renew.
     */
    val failedAttempts: Int = 0,
    /**
     * Cleared by the next success, or by a check that finds a valid
     * certificate that is not due.
     */
    val lastError: ErrorInfo? = null,
    /**
     * Only a new token helps: the CA refused to renew the expired
     * certificate, the key was lost, or the app died before it got the
     * first certificate. The worker stops trying; "Renew now" still
     * tries. Cleared by the next success.
     */
    val needsToken: Boolean = false,
)

@Serializable
data class ErrorInfo(
    val at: Instant,
    val message: String,
    /**
     * Name of the core's Failure.Kind; null in files from before
     * step 7.
     */
    val kind: String? = null,
)

@Serializable
data class LogEvent(
    val at: Instant,
    val type: LogEventType,
    /**
     * Null for events that concern no single profile, e.g. the role.
     */
    val alias: String? = null,
    /** Short text. Never tokens, keys or certificate contents. */
    val detail: String = "",
) {
    val isError: Boolean get() = type == LogEventType.ERROR
}

@Serializable
enum class LogEventType {
    ENROLLED,
    RENEWED,
    CHECK_OK,
    ERROR,
    KEY_REMOVED,
    ROLE_GRANTED,
    ROLE_LOST,
    POLICY_CHANGED,
    PROFILE_DELETED,
    /**
     * KeyTender gave up the role itself, after the last profile was
     * deleted.
     */
    ROLE_GIVEN_UP,
}
