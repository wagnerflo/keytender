package de.wagnerflo.keytender.ca

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.bouncycastle.asn1.ASN1Integer
import org.bouncycastle.asn1.ASN1Sequence
import org.bouncycastle.asn1.ASN1String
import org.bouncycastle.asn1.DERSequence
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x500.style.BCStyle
import java.math.BigInteger
import java.net.URI
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.X509Certificate
import java.time.Duration
import java.time.Instant
import java.util.Base64

private const val ISSUER = "step-ca-client/1.0"
private val VALIDITY: Duration = Duration.ofMinutes(5)

/**
 * The token step-ca accepts on `POST /1.0/renew` instead of mTLS, the
 * way `step ca renew` builds it for an expired certificate
 * (smallstep/cli RenewWithToken; checked by step-ca's
 * AuthorizeRenewToken):
 *
 * - header: `alg` ES384, `x5cInsecure` = the chain, standard Base64 of
 *   each DER
 * - claims: `iss` "step-ca-client/1.0", `sub` the leaf's CN, `aud`
 *   `<CA>/renew`, `iat`/`nbf` now, `exp` now + 5 min, random `jti`
 *   (step-ca rejects reuse)
 * - signed with the certificate's key
 *
 * step-ca verifies the chain against its root ignoring validity, the
 * signature with the leaf's key, the claims with one minute leeway, and
 * renews only if the provisioner has `allowRenewalAfterExpiry`.
 */
fun createRenewToken(
    caUrl: String,
    chain: List<X509Certificate>,
    key: PrivateKey,
    now: Instant,
    jti: String = randomJti(),
): String {
    require(chain.isNotEmpty()) { "Empty certificate chain" }
    require(key.algorithm == "EC") {
        "Only EC P-384 keys are supported, got ${key.algorithm}"
    }
    val base64 = Base64.getEncoder()
    val x5c = chain.map {
        JsonPrimitive(base64.encodeToString(it.encoded))
    }
    val header = buildJsonObject {
        put("alg", "ES384")
        put("typ", "JWT")
        put("x5cInsecure", JsonArray(x5c))
    }
    val claims = buildJsonObject {
        put("iss", ISSUER)
        put("sub", commonName(chain.first()))
        put("aud", audience(caUrl))
        put("iat", now.epochSecond)
        put("nbf", now.epochSecond)
        put("exp", now.plus(VALIDITY).epochSecond)
        put("jti", jti)
    }
    val signingInput = b64url(header.toString().toByteArray()) +
        "." + b64url(claims.toString().toByteArray())
    val der = Signature.getInstance("SHA384withECDSA").run {
        initSign(key)
        update(signingInput.toByteArray())
        sign()
    }
    val jose = EcdsaSignatures.derToJose(der, 48)
    return signingInput + "." + b64url(jose)
}

/**
 * `<scheme>://<host>[:port]/renew`, like the CLI; step-ca ignores
 * the port when comparing.
 */
private fun audience(caUrl: String): String {
    val uri = URI(caUrl.trim())
    return "${uri.scheme}://${uri.rawAuthority}/renew"
}

/** The first CN, like Go's `Subject.CommonName`. */
private fun commonName(cert: X509Certificate): String {
    val rdn = X500Name
        .getInstance(cert.subjectX500Principal.encoded)
        .getRDNs(BCStyle.CN)
        .firstOrNull()
        ?: throw IllegalArgumentException("Certificate has no CN")
    val value = rdn.first.value
    return (value as? ASN1String)?.string ?: value.toString()
}

private fun randomJti(): String =
    ByteArray(16)
        .also { SecureRandom().nextBytes(it) }
        .joinToString("") { "%02x".format(it) }

private fun b64url(bytes: ByteArray): String =
    Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

/**
 * ECDSA signature formats: Java's DER `SEQUENCE { r, s }` and JOSE's
 * fixed-size `r ‖ s`.
 */
internal object EcdsaSignatures {
    fun derToJose(der: ByteArray, size: Int): ByteArray {
        val seq = ASN1Sequence.getInstance(der)
        require(seq.size() == 2) { "Not an ECDSA signature" }
        val r =
            ASN1Integer.getInstance(seq.getObjectAt(0)).positiveValue
        val s =
            ASN1Integer.getInstance(seq.getObjectAt(1)).positiveValue
        return fixed(r, size) + fixed(s, size)
    }

    fun joseToDer(jose: ByteArray): ByteArray {
        require(jose.size % 2 == 0) { "Odd signature length" }
        val half = jose.size / 2
        val r = BigInteger(1, jose.copyOfRange(0, half))
        val s = BigInteger(1, jose.copyOfRange(half, jose.size))
        return DERSequence(arrayOf(ASN1Integer(r), ASN1Integer(s)))
            .encoded
    }

    /**
     * Big-endian, left-padded with zeros; BigInteger may add a sign
     * byte or be shorter.
     */
    private fun fixed(value: BigInteger, size: Int): ByteArray {
        // BigInteger adds a sign byte when the top bit is set.
        val bytes = value.toByteArray().let {
            if (it.size > size && it[0] == 0.toByte()) {
                it.copyOfRange(1, it.size)
            } else {
                it
            }
        }
        require(bytes.size <= size) {
            "Value does not fit into $size bytes"
        }
        return ByteArray(size - bytes.size) + bytes
    }
}
