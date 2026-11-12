package de.wagnerflo.keytender.ca

import de.wagnerflo.keytender.pki.Pem
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.BasicConstraints
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.math.BigInteger
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PublicKey
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.time.Duration
import java.time.Instant
import java.util.Date
import java.util.concurrent.atomic.AtomicLong

/** A tiny CA issuing real certificates (root + leaf), for tests. */
class TestCa(name: String = "Test Root CA") {
    // Declared before root: properties are initialized in order.
    private val serials = AtomicLong(1000)
    val rootKeys: KeyPair = ecKeyPair()
    val root: X509Certificate = build(
        X500Name("CN=$name"), X500Name("CN=$name"), rootKeys.public,
        Instant.parse("2026-01-01T00:00:00Z"),
        Instant.parse("2036-01-01T00:00:00Z"),
        ca = true,
    )
    /** Leaf first, like step-ca's certChain. */
    fun issue(
        publicKey: PublicKey,
        cn: String,
        notBefore: Instant,
        lifetime: Duration,
    ): List<X509Certificate> {
        val issuer =
            X500Name.getInstance(root.subjectX500Principal.encoded)
        val leaf = build(
            X500Name("CN=$cn"), issuer, publicKey,
            notBefore, notBefore.plus(lifetime), ca = false,
        )
        return listOf(leaf, root)
    }

    fun pem(cert: X509Certificate): String =
        Pem.encode("CERTIFICATE", cert.encoded)

    private fun build(
        subject: X500Name,
        issuer: X500Name,
        key: PublicKey,
        from: Instant,
        to: Instant,
        ca: Boolean,
    ): X509Certificate {
        val serial = BigInteger.valueOf(serials.incrementAndGet())
        val signer = JcaContentSignerBuilder("SHA384withECDSA")
            .build(rootKeys.private)
        val holder = JcaX509v3CertificateBuilder(
            issuer, serial, Date.from(from), Date.from(to),
            subject, key,
        )
            .addExtension(
                Extension.basicConstraints, true, BasicConstraints(ca))
            .build(signer)
        return JcaX509CertificateConverter().getCertificate(holder)
    }

    companion object {
        fun ecKeyPair(): KeyPair =
            KeyPairGenerator.getInstance("EC")
                .apply { initialize(ECGenParameterSpec("secp384r1")) }
                .generateKeyPair()
    }
}
