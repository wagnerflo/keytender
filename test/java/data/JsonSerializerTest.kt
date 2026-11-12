package de.wagnerflo.keytender.data

import androidx.datastore.core.CorruptionException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.time.Instant

class JsonSerializerTest {
    private val configSerializer =
        JsonSerializer(Config(), Config.serializer())
    private val stateSerializer =
        JsonSerializer(RuntimeState(), RuntimeState.serializer())

    private suspend fun <T> JsonSerializer<T>.read(json: String): T =
        readFrom(json.byteInputStream())

    private suspend fun <T> JsonSerializer<T>.roundTrip(value: T): T {
        val out = ByteArrayOutputStream()
        writeTo(value, out)
        return readFrom(out.toByteArray().inputStream())
    }

    @Test
    fun `config round trip`() =
        runTest {
            val config = Config(
                profiles = listOf(
                    profile().copy(publicKey = "MFkw")),
                policy = listOf(entry()),
                settings = Settings(
                    checkIntervalHours = 12,
                    notifications = false,
                ),
            )
            assertEquals(config, configSerializer.roundTrip(config))
        }

    @Test
    fun `state round trip`() =
        runTest {
            val at = Instant.parse("2026-11-13T09:21:59Z")
            val state = RuntimeState(
                statuses = mapOf(
                    "ha-client" to CertStatus(
                        serial = "1a2b",
                        notBefore = at,
                        notAfter = at.plusSeconds(86_400),
                        keyStorage = KeyStorage.TEE,
                        failedAttempts = 2,
                        lastError = ErrorInfo(at, "CA not reachable"),
                    ),
                ),
                log = listOf(
                    LogEvent(
                        at, LogEventType.RENEWED,
                        "ha-client", "serial 1a2b",
                    ),
                ),
            )
            assertEquals(state, stateSerializer.roundTrip(state))
        }

    @Test
    fun `stable names in the file`() =
        runTest {
            val out = ByteArrayOutputStream()
            val config = Config(profiles = listOf(profile()))
            configSerializer.writeTo(config, out)
            val json = out.toString()
            val fragments = listOf(
                "\"backend\":\"step-ca\"",
                "\"keyType\":\"ec-p384\"",
            )
            for (fragment in fragments) {
                assertTrue(
                    "missing $fragment in $json", fragment in json)
            }
        }

    @Test
    fun `older file without new fields and with unknown fields still loads`() =
        runTest {
            val config = configSerializer.read(
                """{"profiles":[{"alias":"ha-client",""" +
                    """"commonName":"phone",""" +
                    """"caUrl":"https://ca.home.arpa:9000",""" +
                    """"rootFingerprint":"${"a".repeat(64)}",""" +
                    """"fieldFromTheFuture":1}],"somethingElse":true}"""
            )
            assertEquals(listOf(profile()), config.profiles)
            assertEquals(Settings(), config.settings)
        }

    @Test
    fun `empty object gives defaults`() =
        runTest {
            assertEquals(Config(), configSerializer.read("{}"))
            assertEquals(RuntimeState(), stateSerializer.read("{}"))
        }

    @Test
    fun `corrupt input raises CorruptionException`() =
        runTest {
            val bads = listOf(
                "",
                "not json",
                """{"profiles":"nope"}""",
                """{"log":[{"at":"yesterday","type":"ERROR"}]}""",
            )
            for (bad in bads) {
                try {
                    if ("log" in bad) stateSerializer.read(bad)
                    else configSerializer.read(bad)
                    fail("no exception for: $bad")
                } catch (e: CorruptionException) {
                    // expected
                }
            }
        }
}
