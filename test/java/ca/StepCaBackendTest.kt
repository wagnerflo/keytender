package de.wagnerflo.keytender.ca

import de.wagnerflo.keytender.pki.Fingerprint
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.OutputStream
import java.net.InetAddress
import java.security.KeyStore
import java.time.Clock
import java.time.Duration
import java.time.Instant
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import kotlin.concurrent.thread

/**
 * How the backend copes with a server that does not behave like a CA.
 * Real TLS on localhost and real time: that is where the limits apply.
 */
class StepCaBackendTest {
    private val ca = TestCa()
    private var server: SSLServerSocket? = null

    @After
    fun tearDown() {
        server?.close()
    }

    /** A backend whose CA answers every request with [respond]. */
    private fun backend(respond: (OutputStream) -> Unit): CaBackend {
        val keys = TestCa.ecKeyPair()
        val chain = ca.issue(
            keys.public, "localhost",
            Instant.parse("2026-01-01T00:00:00Z"),
            Duration.ofDays(3650),
        )
        val password = "test".toCharArray()
        val store = KeyStore.getInstance("PKCS12").apply {
            load(null)
            setKeyEntry(
                "server", keys.private, password, chain.toTypedArray())
        }
        val factory = KeyManagerFactory
            .getInstance(KeyManagerFactory.getDefaultAlgorithm())
        factory.init(store, password)
        val tls = SSLContext.getInstance("TLS")
        tls.init(factory.keyManagers, null, null)
        val socket = tls.serverSocketFactory.createServerSocket(
            0, 0, InetAddress.getLoopbackAddress()) as SSLServerSocket
        server = socket
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                // The client hanging up early is part of the tests.
                runCatching {
                    socket.accept().use {
                        val request = it.inputStream.bufferedReader()
                        while (!request.readLine().isNullOrEmpty()) {
                            // skip the headers; GET has no body
                        }
                        respond(it.outputStream)
                    }
                }
            }
        }
        return StepCaBackend(
            "https://localhost:${socket.localPort}",
            Fingerprint.sha256(ca.root), Clock.systemUTC(),
        )
    }

    /** No Content-Length: the body ends with the connection. */
    private fun OutputStream.startAnswer() {
        val head = "HTTP/1.1 200 OK\r\nConnection: close\r\n\r\n"
        write(head.toByteArray())
        flush()
    }

    private fun rootAnswer(padding: Int = 0): ByteArray =
        buildJsonObject {
            put("ca", ca.pem(ca.root))
            put("padding", "x".repeat(padding))
        }.toString().toByteArray()

    @Test
    fun `root is fetched and verified`() =
        runBlocking {
            val backend = backend {
                it.startAnswer()
                it.write(rootAnswer())
            }
            assertEquals(ca.root, backend.fetchRoot())
        }

    @Test
    fun `oversized answer is a server error`() =
        runBlocking {
            // Valid apart from its size, and finite: without a limit
            // this must fail the test, not exhaust the memory.
            val backend = backend {
                it.startAnswer()
                it.write(rootAnswer(padding = 4 * 1024 * 1024))
            }
            try {
                backend.fetchRoot()
                fail("The answer was accepted")
            } catch (e: CaException.ServerError) {
                // expected
            }
        }

    @Test
    fun `slow answer can be cancelled`() =
        runBlocking {
            // Never silent long enough for the read timeout.
            val backend = backend {
                it.startAnswer()
                repeat(50) { _ ->
                    it.write(' '.code)
                    it.flush()
                    Thread.sleep(100)
                }
            }
            val start = System.nanoTime()
            withTimeoutOrNull(500) { backend.fetchRoot() }
            val took = Duration.ofNanos(System.nanoTime() - start)
            assertTrue("Took $took", took < Duration.ofSeconds(3))
        }
}
