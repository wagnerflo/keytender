package de.wagnerflo.keytender.data

import androidx.datastore.core.DataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset

class KeyTenderRepositoryTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val now = Instant.parse("2026-11-13T10:00:00Z")

    private val repo by lazy {
        KeyTenderRepository(
            config = DataStoreFactory.create(
                serializer =
                    JsonSerializer(Config(), Config.serializer()),
                scope = scope,
                produceFile = { tmp.root.resolve("config.json") },
            ),
            state = DataStoreFactory.create(
                serializer = JsonSerializer(
                    RuntimeState(), RuntimeState.serializer()),
                scope = scope,
                produceFile = { tmp.root.resolve("state.json") },
            ),
            clock = Clock.fixed(now, ZoneOffset.UTC),
        )
    }

    @After
    fun tearDown() = scope.cancel()

    private suspend inline fun <reified E : Throwable> assertFails(
        crossinline block: suspend () -> Unit,
    ): E {
        try {
            block()
        } catch (e: Throwable) {
            if (e is E)
                return e
            throw e
        }
        fail("expected ${E::class.simpleName}")
        throw IllegalStateException()
    }

    @Test
    fun `worker runs are capped`() =
        runTest {
            repeat(KeyTenderRepository.MAX_WORKER_RUNS + 5) {
                repo.recordWorkerRun(if (it == 0) "now" else "periodic")
            }
            val runs = repo.currentState().workerRuns
            assertEquals(KeyTenderRepository.MAX_WORKER_RUNS, runs.size)
            // the oldest went first
            assertEquals(
                listOf("periodic"), runs.map { it.job }.distinct())
            assertEquals(now, runs.last().at)
        }

    @Test
    fun `starts empty`() =
        runTest {
            assertEquals(emptyList<Profile>(), repo.profiles.first())
            assertEquals(Settings(), repo.settings.first())
            assertEquals(emptyList<LogEvent>(), repo.log.first())
        }

    @Test
    fun `add, read and update a profile`() =
        runTest {
            repo.addProfile(profile())
            assertEquals(listOf(profile()), repo.profiles.first())

            repo.updateProfile("ha-client") {
                it.copy(publicKey = "MFkw", renewBeforeDays = 15)
            }
            val updated = repo.profile("ha-client").first()!!
            assertEquals("MFkw", updated.publicKey)
            assertEquals(15, updated.renewBeforeDays)
        }

    @Test
    fun `invalid or duplicate profiles are rejected and nothing is stored`() =
        runTest {
            assertFails<InvalidDataException> {
                repo.addProfile(profile(alias = ""))
            }
            assertEquals(emptyList<Profile>(), repo.profiles.first())

            repo.addProfile(profile())
            assertFails<IllegalArgumentException> {
                repo.addProfile(profile())
            }
            assertFails<IllegalArgumentException> {
                repo.updateProfile("ha-client") {
                    it.copy(alias = "other")
                }
            }
            assertFails<InvalidDataException> {
                repo.updateProfile("ha-client") {
                    it.copy(warnBeforeDays = 30)
                }
            }
            assertEquals(listOf(profile()), repo.profiles.first())
        }

    @Test
    fun `policy must refer to existing profiles`() =
        runTest {
            assertFails<InvalidDataException> {
                repo.setPolicy(listOf(entry()))
            }
            repo.addProfile(profile())
            repo.setPolicy(listOf(entry()))
            assertEquals(listOf(entry()), repo.policy.first())
        }

    @Test
    fun `confirmed servers stay suggested until forgotten`() =
        runTest {
            repo.addProfile(profile())
            repo.setPolicy(listOf(entry()))
            repo.setPolicy(emptyList())
            val apps = listOf(entry().packageName)
            assertEquals(
                listOf(KnownServer("ha.example.org", 443, apps, now)),
                repo.servers.first(),
            )

            repo.forgetServer("ha.example.org:443")
            assertEquals(emptyList<KnownServer>(), repo.servers.first())
        }

    @Test
    fun `profile used by the policy cannot be removed`() =
        runTest {
            repo.addProfile(profile())
            repo.setPolicy(listOf(entry()))
            repo.updateStatus("ha-client") { it.copy(serial = "1") }

            assertFails<IllegalArgumentException> {
                repo.removeProfile("ha-client")
            }

            repo.setPolicy(emptyList())
            repo.removeProfile("ha-client")
            assertEquals(emptyList<Profile>(), repo.profiles.first())
            assertNull(repo.status("ha-client").first())
        }

    @Test
    fun `status update and log event in one write`() =
        runTest {
            val renewed = LogEventType.RENEWED
            repo.updateStatus("ha-client", renewed, "serial 2") {
                it.copy(serial = "2", failedAttempts = 0)
            }
            assertEquals("2", repo.status("ha-client").first()?.serial)
            assertEquals(
                listOf(
                    LogEvent(now, renewed, "ha-client", "serial 2")),
                repo.log.first(),
            )
        }

    @Test
    fun `log is capped and keeps the newest events`() =
        runTest {
            val max = KeyTenderRepository.MAX_LOG_EVENTS
            repeat(max + 5) {
                repo.log(
                    LogEventType.CHECK_OK, "ha-client", "check $it")
            }
            val log = repo.log.first()
            assertEquals(max, log.size)
            assertEquals("check 5", log.first().detail)
            assertEquals("check ${max + 4}", log.last().detail)
        }

    @Test
    fun `long log details are shortened`() =
        runTest {
            repo.log(LogEventType.ERROR, detail = "x".repeat(1000))
            assertEquals(
                KeyTenderRepository.MAX_DETAIL_LENGTH,
                repo.log.first().single().detail.length,
            )
        }

    @Test
    fun `settings are validated`() =
        runTest {
            repo.updateSettings { it.copy(checkIntervalHours = 12) }
            assertEquals(12, repo.settings.first().checkIntervalHours)
            assertFails<InvalidDataException> {
                repo.updateSettings { it.copy(checkIntervalHours = 0) }
            }
            assertEquals(12, repo.settings.first().checkIntervalHours)
        }

    @Test
    fun `data is written to the file`() =
        runTest {
            repo.addProfile(profile())
            val file = tmp.root.resolve("config.json").readText()
            assertTrue(
                "profile missing in $file",
                "\"alias\":\"ha-client\"" in file,
            )
        }
}
