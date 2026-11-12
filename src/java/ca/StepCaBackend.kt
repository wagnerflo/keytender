package de.wagnerflo.keytender.ca

import de.wagnerflo.keytender.pki.Fingerprint
import de.wagnerflo.keytender.pki.Pem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.bouncycastle.pkcs.PKCS10CertificationRequest
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URL
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.time.Clock
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLSocketFactory

/** Far more than any answer of step-ca needs. */
private const val MAX_ANSWER_BYTES = 1024 * 1024

/** For a whole request, however slowly the server answers. */
private const val REQUEST_TIMEOUT_SECONDS = 60L

/**
 * step-ca over HttpsURLConnection. Every request gets a fresh
 * SSLContext (see [Tls.socketFactory]) and trusts only the pinned root.
 *
 * The root is fetched on first use and kept in this object only: with
 * the fingerprint pinned in the profile there is nothing to gain from
 * storing it.
 */
class StepCaBackend(
    caUrl: String,
    rootFingerprint: String,
    private val clock: Clock,
) : CaBackend {
    private val base = caUrl.trim().trimEnd('/')
    private val fingerprint = Fingerprint.normalize(rootFingerprint)
    private val rootLock = Mutex()
    private var root: X509Certificate? = null

    init {
        require(base.startsWith("https://")) {
            "CA URL must start with https://"
        }
        require(fingerprint.length == 64) {
            "Fingerprint must be 64 hex characters, " +
                "got ${fingerprint.length}"
        }
    }

    /**
     * `GET /root/<sha256>` without checking the server (like `step ca
     * bootstrap`; nothing secret is sent), then: the root matches the
     * fingerprint, and the server's TLS chain leads to that root.
     */
    override suspend fun fetchRoot(): X509Certificate =
        rootLock.withLock {
            root?.let { return@withLock it }
            val fetched = withContext(Dispatchers.IO) {
                val recorder = RecordingTrustManager()
                val body = try {
                    val ssl = Tls.socketFactory(recorder)
                    request("GET", "/root/$fingerprint", ssl)
                } catch (e: CaException.Rejected) {
                    // step-ca answers 404 if it has no root with this
                    // fingerprint.
                    if (e.status == 404)
                        throw CaException.Untrusted(
                            "The CA has no root with fingerprint " +
                                fingerprint,
                        )
                    throw e
                }
                val received = StepCaResponses.parseRoot(body)

                val actual = Fingerprint.sha256(received)
                if (actual != fingerprint)
                    throw CaException.Untrusted(
                        "Root fingerprint mismatch: CA sent $actual")

                val chain = recorder.chain
                    ?: throw CaException.ServerError(
                        "No server certificate seen")
                val authType = recorder.authType ?: "GENERIC"
                try {
                    Tls.pinnedTrustManager(received)
                        .checkServerTrusted(chain, authType)
                } catch (e: CertificateException) {
                    throw CaException.Untrusted(
                        "CA server certificate does not chain to " +
                            "the pinned root",
                        e,
                    )
                }
                received
            }
            root = fetched
            fetched
    }

    /** `POST /1.0/sign` with `{csr, ott}`. */
    override suspend fun enroll(
        csr: ByteArray,
        credential: Credential,
    ): List<X509Certificate> {
        val token = when (credential) {
            is Credential.Token -> credential.jwt.trim()
        }
        val publicKey =
            PKCS10CertificationRequest(csr).subjectPublicKeyInfo.encoded
        val trust = Tls.pinnedTrustManager(fetchRoot())
        return withContext(Dispatchers.IO) {
            val pem = Pem.encode("CERTIFICATE REQUEST", csr)
            val body = StepCaResponses.signRequest(pem, token)
            val ssl = Tls.socketFactory(trust)
            val response = request("POST", "/1.0/sign", ssl, body)
            val chain = StepCaResponses.parseChain(response)
            StepCaResponses.requireKey(chain, publicKey)
        }
    }

    override suspend fun renew(
        identity: ClientIdentity,
    ): List<X509Certificate> {
        val expiry = identity.leaf.notAfter.toInstant()
        val valid = clock.instant().isBefore(expiry)
        val trust = Tls.pinnedTrustManager(fetchRoot())
        return withContext(Dispatchers.IO) {
            val keys: KeyManager?
            val bearer: String?
            if (valid) {
                // Authenticated by the current certificate.
                keys = FixedKeyManager(
                    identity.alias,
                    identity.key,
                    identity.chain.toTypedArray(),
                )
                bearer = null
            } else {
                // No client certificate, but a renew token signed by
                // the key. Works for expired certificates if the
                // provisioner allows it.
                keys = null
                bearer = createRenewToken(
                    base, identity.chain, identity.key,
                    clock.instant(),
                )
            }
            StepCaResponses.requireKey(
                StepCaResponses.parseChain(
                    request(
                        "POST", "/1.0/renew",
                        Tls.socketFactory(trust, keys),
                        "",
                        bearer = bearer,
                    ),
                ),
                identity.leaf.publicKey.encoded,
            )
        }
    }

    /**
     * Bounded in time, and the body in size: before the root is
     * verified, anybody on the network can answer. The platform reads
     * the headers itself, without a limit; only the timeout bounds
     * them. HttpsURLConnection blocks and ignores cancellation, so on
     * timeout or cancellation this returns at once and the connection
     * is closed in the background.
     */
    private suspend fun request(
        method: String,
        path: String,
        ssl: SSLSocketFactory,
        body: String? = null,
        bearer: String? = null,
    ): String {
        val conn = try {
            URL(base + path).openConnection() as HttpsURLConnection
        } catch (e: IOException) {
            throw StepCaResponses.classify(method, path, e)
        }
        val io = Dispatchers.IO.asExecutor()
        val answer = withTimeoutOrNull(REQUEST_TIMEOUT_SECONDS * 1000) {
            suspendCancellableCoroutine<String> { waiting ->
                waiting.invokeOnCancellation {
                    io.execute { conn.disconnect() }
                }
                io.execute {
                    waiting.resumeWith(
                        runCatching {
                            exchange(
                                conn, method, path, ssl, body, bearer)
                        },
                    )
                }
            }
        }
        return answer ?: throw CaException.Unreachable(
            "$method $path: no complete answer within " +
                "$REQUEST_TIMEOUT_SECONDS seconds",
        )
    }

    /** Blocking. */
    private fun exchange(
        conn: HttpsURLConnection,
        method: String,
        path: String,
        ssl: SSLSocketFactory,
        body: String?,
        bearer: String?,
    ): String {
        try {
            conn.sslSocketFactory = ssl
            conn.connectTimeout = 10_000
            conn.readTimeout = 20_000
            conn.useCaches = false
            conn.requestMethod = method
            conn.setRequestProperty("Accept", "application/json")
            bearer?.let {
                conn.setRequestProperty(
                    "Authorization", "Bearer $it")
            }
            if (body != null) {
                val bytes = body.toByteArray()
                conn.doOutput = true
                conn.setRequestProperty(
                    "Content-Type", "application/json")
                conn.setFixedLengthStreamingMode(bytes.size)
                conn.outputStream.use { it.write(bytes) }
            }
            val code = conn.responseCode
            val ok = code in 200..299
            val stream =
                if (ok) conn.inputStream else conn.errorStream
            // No stream: an error without a body.
            val text = if (stream == null) "" else stream.use {
                readLimited(it) ?: throw CaException.ServerError(
                    "$method $path: the answer is too large")
            }
            if (!ok) {
                throw StepCaResponses.errorFor(
                    method, path, code, text,
                    tokenRenewal = bearer != null,
                )
            }
            return text
        } catch (e: IOException) {
            throw StepCaResponses.classify(method, path, e)
        } finally {
            conn.disconnect()
        }
    }

    /** Null if there is more than [MAX_ANSWER_BYTES]. */
    private fun readLimited(stream: InputStream): String? {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val count = stream.read(buffer)
            if (count < 0)
                return bytes.toByteArray().decodeToString()
            bytes.write(buffer, 0, count)
            if (bytes.size() > MAX_ANSWER_BYTES)
                return null
        }
    }
}
