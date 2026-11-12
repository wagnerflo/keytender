package de.wagnerflo.keytender.pki

import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers
import org.bouncycastle.asn1.x500.X500NameBuilder
import org.bouncycastle.asn1.x500.style.BCStyle
import org.bouncycastle.asn1.x509.AlgorithmIdentifier
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.ExtensionsGenerator
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.operator.ContentSigner
import org.bouncycastle.operator.DefaultSignatureAlgorithmIdentifierFinder
import org.bouncycastle.pkcs.jcajce.JcaPKCS10CertificationRequestBuilder
import org.bouncycastle.util.IPAddress
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature

private const val SIG_ALG = "SHA384withECDSA"

/**
 * Builds a PKCS#10 request and returns it DER-encoded. BouncyCastle
 * only assembles the ASN.1 structure; the signature is made by the
 * platform (`java.security.Signature`), so the private key can be a
 * non-exportable Android key store / KeyChain key.
 */
fun buildCsr(
    cn: String,
    sans: List<String>,
    publicKey: PublicKey,
    privateKey: PrivateKey,
): ByteArray {
    val subject = X500NameBuilder(BCStyle.INSTANCE)
        .addRDN(BCStyle.CN, cn)
        .build()
    val builder =
        JcaPKCS10CertificationRequestBuilder(subject, publicKey)
    if (sans.isNotEmpty()) {
        // Each SAN classified the way step-ca does (SplitSANs): IP,
        // URI, email, otherwise DNS name. IP first: "fd00:" would
        // also be a URI scheme.
        val names = sans.map { san ->
            GeneralName(
                when {
                    IPAddress.isValid(san)
                        -> GeneralName.iPAddress
                    URI_SCHEME.matchesAt(san, 0)
                        -> GeneralName.uniformResourceIdentifier
                    '@' in san
                        -> GeneralName.rfc822Name
                    else
                        -> GeneralName.dNSName
                },
                san,
            )
        }
        val extensions = ExtensionsGenerator().apply {
            addExtension(
                Extension.subjectAlternativeName,
                false,
                GeneralNames(names.toTypedArray()),
            )
        }.generate()
        builder.addAttribute(
            PKCSObjectIdentifiers.pkcs_9_at_extensionRequest,
            extensions,
        )
    }
    return builder.build(PlatformSigner(privateKey)).encoded
}

private val URI_SCHEME = Regex("[A-Za-z][A-Za-z0-9+.-]*:")

private class PlatformSigner(
    private val key: PrivateKey,
) : ContentSigner {
    private val algorithm =
        DefaultSignatureAlgorithmIdentifierFinder().find(SIG_ALG)
    private val buffer = ByteArrayOutputStream()

    override fun getAlgorithmIdentifier(): AlgorithmIdentifier =
        algorithm
    override fun getOutputStream(): OutputStream = buffer
    override fun getSignature(): ByteArray =
        Signature.getInstance(SIG_ALG).run {
            initSign(key)
            update(buffer.toByteArray())
            sign()
        }
}
