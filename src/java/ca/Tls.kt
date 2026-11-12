package de.wagnerflo.keytender.ca

import android.annotation.SuppressLint
import java.net.Socket
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

object Tls {
    /** Trusts exactly one root, ignoring the system trust store. */
    fun pinnedTrustManager(root: X509Certificate): X509TrustManager {
        val store = KeyStore.getInstance(KeyStore.getDefaultType())
        store.load(null)
        store.setCertificateEntry("root", root)
        val factory = TrustManagerFactory
            .getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(store)
        return factory.trustManagers
            .filterIsInstance<X509TrustManager>()
            .single()
    }

    /**
     * A fresh SSLContext per call on purpose: no shared session cache,
     * so a renewal never resumes a session made with the previous
     * certificate.
     */
    fun socketFactory(
        trust: X509TrustManager,
        keys: KeyManager? = null,
    ): SSLSocketFactory =
        SSLContext.getInstance("TLS").apply {
            init(keys?.let { arrayOf(it) }, arrayOf(trust), null)
        }.socketFactory
}

/**
 * Accepts any server chain but records it. Only used to fetch
 * `/root/<sha256>` (public data, nothing secret is sent); the recorded
 * chain is verified against the fetched root right afterwards, like
 * `step ca bootstrap` does. Hence the suppressed lint checks.
 */
@SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
internal class RecordingTrustManager : X509TrustManager {
    var chain: Array<X509Certificate>? = null
        private set
    var authType: String? = null
        private set

    override fun checkServerTrusted(
        chain: Array<X509Certificate>,
        authType: String,
    ) {
        this.chain = chain
        this.authType = authType
    }

    override fun checkClientTrusted(
        chain: Array<X509Certificate>,
        authType: String,
    ): Unit = throw CertificateException("Not a server")

    override fun getAcceptedIssuers(): Array<X509Certificate> =
        emptyArray()
}

/** Presents one fixed alias/key/chain as TLS client certificate. */
class FixedKeyManager(
    private val alias: String,
    private val key: PrivateKey,
    private val chain: Array<X509Certificate>,
) : X509ExtendedKeyManager() {
    override fun chooseClientAlias(
        keyType: Array<out String>?,
        issuers: Array<out Principal>?,
        socket: Socket?,
    ) = alias

    override fun chooseEngineClientAlias(
        keyType: Array<out String>?,
        issuers: Array<out Principal>?,
        engine: SSLEngine?,
    ) = alias

    override fun getClientAliases(
        keyType: String?,
        issuers: Array<out Principal>?,
    ) = arrayOf(alias)

    override fun getCertificateChain(alias: String?) =
        if (alias == this.alias) chain else null

    override fun getPrivateKey(alias: String?) =
        if (alias == this.alias) key else null

    override fun getServerAliases(
        keyType: String?,
        issuers: Array<out Principal>?,
    ): Array<String>? = null

    override fun chooseServerAlias(
        keyType: String?,
        issuers: Array<out Principal>?,
        socket: Socket?,
    ): String? = null
}
