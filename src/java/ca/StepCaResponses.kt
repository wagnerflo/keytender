package de.wagnerflo.keytender.ca

import de.wagnerflo.keytender.pki.Pem
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import java.io.IOException
import java.security.cert.CertificateException
import java.security.cert.X509Certificate

/**
 * The step-ca protocol without the network, so it can be unit tested.
 */
internal object StepCaResponses {
    private val json = Json { ignoreUnknownKeys = true }

    fun signRequest(csrPem: String, ott: String): String =
        json.encodeToString(
            SignRequest.serializer(),
            SignRequest(csrPem, ott),
        )

    fun parseRoot(body: String): X509Certificate {
        val pem = decode(body, RootResponse.serializer()).ca
        return certificates(pem).singleOrNull()
            ?: throw CaException.ServerError(
                "Expected one root certificate")
    }

    /**
     * `/1.0/sign` and `/1.0/renew`: `certChain`, or older servers
     * `crt` + `ca`. Leaf first.
     */
    fun parseChain(body: String): List<X509Certificate> {
        val response = decode(body, SignResponse.serializer())
        val pems = response.certChain?.takeIf { it.isNotEmpty() }
            ?: listOfNotNull(response.crt, response.ca)
        val chain = pems.flatMap(::certificates)
        if (chain.isEmpty())
            throw CaException.ServerError(
                "CA response contains no certificate")
        return chain
    }

    /**
     * The CA must certify the key we asked for; anything else is a
     * broken answer.
     */
    fun requireKey(
        chain: List<X509Certificate>,
        publicKey: ByteArray,
    ): List<X509Certificate> {
        if (!chain.first().publicKey.encoded.contentEquals(publicKey))
            throw CaException.ServerError(
                "CA returned a certificate for a different key")
        return chain
    }

    /**
     * HTTP errors. With a renew token, 401/403 mean step-ca does not
     * renew this certificate (provisioner without
     * allowRenewalAfterExpiry, revoked); other 4xx are a rejected
     * request, everything else a server error.
     *
     * The message is KeyTender's own text for the case; step-ca's
     * error text only goes into [CaException.serverMessage].
     */
    fun errorFor(
        method: String,
        path: String,
        status: Int,
        body: String,
        tokenRenewal: Boolean,
    ): CaException {
        val detail = runCatching {
            json.decodeFromString(ErrorResponse.serializer(), body)
                .message
        }.getOrNull()
        val request = "$method $path: HTTP $status"
        val refused = status == 401 || status == 403
        return when {
            tokenRenewal && refused ->
                CaException.RenewalRefused(
                    status,
                    "$request: renewal after expiry is not allowed, " +
                        "or the certificate was revoked",
                    detail,
                )
            status in 400..499 && path == "/1.0/sign" ->
                CaException.Rejected(
                    status,
                    "$request: the token is invalid, used or " +
                        "expired, or the names do not match",
                    detail,
                )
            status in 400..499 ->
                CaException.Rejected(
                    status, "$request: the CA rejected the request",
                    detail,
                )
            else ->
                CaException.ServerError(
                    "$request: the CA reported an error",
                    serverMessage = detail,
                )
        }
    }

    /**
     * Network failures. Only a failed check of the server against the
     * pinned root counts as [CaException.Untrusted]; any other I/O or
     * TLS failure as unreachable, so a flaky network never looks like a
     * configuration error.
     */
    fun classify(
        method: String,
        path: String,
        e: IOException,
    ): CaException {
        val message =
            "$method $path: ${e.javaClass.simpleName}: ${e.message}"
        val causes = generateSequence<Throwable>(e) { it.cause }
        return if (causes.any { it is CertificateException }) {
            CaException.Untrusted(message, e)
        } else {
            CaException.Unreachable(message, e)
        }
    }

    private fun certificates(pem: String): List<X509Certificate> =
        try {
            Pem.parseCertificates(pem)
        } catch (e: Exception) {
            throw CaException.ServerError(
                "CA response contains an unreadable certificate", e)
        }

    private fun <T> decode(
        body: String,
        serializer: KSerializer<T>,
    ): T =
        try {
            json.decodeFromString(serializer, body)
        } catch (e: SerializationException) {
            throw CaException.ServerError("Unexpected CA response", e)
        } catch (e: IllegalArgumentException) {
            throw CaException.ServerError("Unexpected CA response", e)
        }

    @Serializable private data class RootResponse(
        val ca: String,
    )
    @Serializable private data class SignRequest(
        val csr: String,
        val ott: String,
    )
    @Serializable private data class SignResponse(
        val crt: String? = null,
        val ca: String? = null,
        val certChain: List<String>? = null,
    )
    @Serializable private data class ErrorResponse(
        val message: String? = null,
    )
}
