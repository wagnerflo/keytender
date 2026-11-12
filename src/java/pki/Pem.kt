package de.wagnerflo.keytender.pki

import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64

object Pem {
    fun encode(type: String, der: ByteArray): String {
        val body = Base64.getMimeEncoder(64, "\n".toByteArray())
            .encodeToString(der)
        return "-----BEGIN $type-----\n$body\n-----END $type-----\n"
    }

    /** Parses one or more concatenated PEM certificates. */
    fun parseCertificates(pem: String): List<X509Certificate> =
        CertificateFactory.getInstance("X.509")
            .generateCertificates(pem.byteInputStream())
            .map { it as X509Certificate }
}

object Fingerprint {
    fun sha256(der: ByteArray): String =
        MessageDigest.getInstance("SHA-256")
            .digest(der)
            .joinToString("") { "%02x".format(it) }

    fun sha256(cert: X509Certificate): String = sha256(cert.encoded)

    /**
     * Accepts upper/lower case and common separators (colons, spaces).
     */
    fun normalize(input: String): String =
        input.lowercase().filter { it in '0'..'9' || it in 'a'..'f' }
}
