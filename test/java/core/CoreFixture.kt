package de.wagnerflo.keytender.core

import androidx.datastore.core.DataStoreFactory
import de.wagnerflo.keytender.ca.FakeCaBackend
import de.wagnerflo.keytender.data.Config
import de.wagnerflo.keytender.data.JsonSerializer
import de.wagnerflo.keytender.data.KeyTenderRepository
import de.wagnerflo.keytender.data.Profile
import de.wagnerflo.keytender.data.RuntimeState
import de.wagnerflo.keytender.platform.FakeCredentialPlatform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import java.io.File
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Base64

/** A clock the tests move forward. */
class TestClock(var instant: Instant) : Clock() {
    override fun instant(): Instant = instant
    override fun getZone(): ZoneId = ZoneOffset.UTC
    override fun withZone(zone: ZoneId?): Clock = this
    fun advance(d: Duration) { instant = instant.plus(d) }
}

/** Core with both fakes and a real repository in [dir]. */
class CoreFixture(dir: File) {
    val clock = TestClock(Instant.parse("2026-11-15T12:00:00Z"))
    val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    val platform = FakeCredentialPlatform()
    val ca = FakeCaBackend(clock)
    val repository = KeyTenderRepository(
        config = DataStoreFactory.create(
            serializer = JsonSerializer(Config(), Config.serializer()),
            scope = scope,
            produceFile = { dir.resolve("config.json") },
        ),
        state = DataStoreFactory.create(
            serializer = JsonSerializer(
                RuntimeState(), RuntimeState.serializer()),
            scope = scope,
            produceFile = { dir.resolve("state.json") },
        ),
        clock = clock,
    )

    /** The profiles the core requested a CA backend for, in order. */
    val backendsFor = mutableListOf<Profile>()
    val core = KeyTenderCore(
        repository, platform,
        { backendsFor += it; ca },
        clock,
    )

    /** The core after the app died: same files, same Android. */
    fun restartedCore() =
        KeyTenderCore(repository, platform, { ca }, clock)

    /**
     * A step-ca-like token (unsigned; the fake CA only checks it is
     * known and unused).
     */
    fun token(
        sub: String = "phone",
        validFor: Duration = Duration.ofMinutes(5),
    ): String {
        val enc = Base64.getUrlEncoder().withoutPadding()
        val exp = clock.instant().plus(validFor).epochSecond
        val payload = """{"sub":"$sub","sans":["$sub"],"exp":$exp}"""
        val header = """{"alg":"ES256"}"""
        val jwt = enc.encodeToString(header.toByteArray()) + "." +
            enc.encodeToString(payload.toByteArray()) + ".c2ln"
        return ca.issueToken(jwt)
    }

    /**
     * What the UI does: dialog confirmed (if [confirmed]), then
     * core.confirm.
     */
    suspend fun confirm(
        prepared: Prepared,
        confirmed: Boolean = true,
    ): Outcome? {
        val change = (prepared as? Prepared.Ready)?.change
            ?: throw AssertionError("Not ready: $prepared")
        if (!confirmed)
            return null
        val accepted =
            platform.confirmRole(change.entries, change.managedAliases)
        check(accepted) { "Android would cancel this policy" }
        return core.confirm(change)
    }

    fun close() = scope.cancel()
}
