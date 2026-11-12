package de.wagnerflo.keytender.pki

import de.wagnerflo.keytender.ca.TestCa
import org.bouncycastle.asn1.ASN1IA5String
import org.bouncycastle.asn1.ASN1OctetString
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.pkcs.PKCS10CertificationRequest
import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.InetAddress

/**
 * SANs must get the type step-ca gives them (smallstep/crypto,
 * SplitSANs): IP, URI with a scheme, email, otherwise DNS name.
 */
class CsrTest {
    private val keys = TestCa.ecKeyPair()

    /** Type and value of [san] as read back from a CSR. */
    private fun encoded(san: String): Pair<Int, String> {
        val csr = buildCsr(
            "phone", listOf(san), keys.public, keys.private)
        val name = GeneralNames.fromExtensions(
            PKCS10CertificationRequest(csr).requestedExtensions,
            Extension.subjectAlternativeName,
        ).names.single()
        val value =
            if (name.tagNo == GeneralName.iPAddress) {
                val ip = ASN1OctetString.getInstance(name.name).octets
                InetAddress.getByAddress(ip).hostAddress!!
            } else {
                ASN1IA5String.getInstance(name.name).string
            }
        return name.tagNo to value
    }

    private fun assertType(type: Int, vararg sans: String) {
        for (san in sans)
            assertEquals(type to san, encoded(san))
    }

    @Test
    fun `DNS names`() =
        assertType(GeneralName.dNSName, "phone", "phone.home.arpa")

    @Test
    fun `IP addresses`() =
        // fd00: alone would also be a valid URI scheme.
        assertType(
            GeneralName.iPAddress,
            "192.168.1.10", "fd00:0:0:0:0:0:0:1",
        )

    @Test
    fun `email addresses`() =
        assertType(GeneralName.rfc822Name, "phone@example.org")

    @Test
    fun `URIs with an authority`() =
        assertType(
            GeneralName.uniformResourceIdentifier,
            "https://example.org/phone",
            "https://phone@example.org/",
        )

    @Test
    fun `URIs without an authority`() =
        assertType(
            GeneralName.uniformResourceIdentifier,
            "urn:uuid:6ba7b810-9dad-11d1-80b4-00c04fd430c8",
            "mailto:phone@example.org",
        )

    @Test
    fun `an impossible IP address is a DNS name`() =
        assertType(GeneralName.dNSName, "999.1.1.1")
}
