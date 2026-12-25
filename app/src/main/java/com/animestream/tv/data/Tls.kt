package com.animestream.tv.data

import android.content.Context
import android.os.Build
import android.util.Log
import com.animestream.tv.R
import org.conscrypt.Conscrypt
import java.io.ByteArrayInputStream
import java.net.InetAddress
import java.net.Socket
import java.security.KeyStore
import java.security.Security
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/** Pure TLS helpers, unit-testable on the JVM. */
object TlsPolicy {

    /** Modern CDNs require TLS 1.2 at least; TLS 1.3 is enabled when the device supports it. */
    fun enabledProtocols(supported: Collection<String>): Array<String> {
        val picked = ArrayList<String>(2)
        if ("TLSv1.2" in supported) picked.add("TLSv1.2")
        if ("TLSv1.3" in supported) picked.add("TLSv1.3")
        if (picked.isEmpty()) {
            picked.addAll(supported.filter { it.startsWith("TLS") }.sorted().takeLast(1))
        }
        return picked.toTypedArray()
    }
}

/**
 * Tries several trust managers in order. Used to combine the (frozen) system root store of
 * Android 5/6 with a bundled modern root such as ISRG Root X1, so old TV boxes can still
 * complete the handshake with Let's Encrypt certificates.
 */
class CompositeTrustManager(private val managers: List<X509TrustManager>) : X509TrustManager {

    init {
        require(managers.isNotEmpty()) { "Serve almeno un trust manager" }
    }

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        runFirstSuccess(chain, authType, client = true)
    }

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        runFirstSuccess(chain, authType, client = false)
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> =
        managers.flatMap { it.acceptedIssuers.asList() }.distinct().toTypedArray()

    private fun runFirstSuccess(chain: Array<out X509Certificate>?, authType: String?, client: Boolean) {
        var firstError: CertificateException? = null
        for (manager in managers) {
            try {
                if (client) manager.checkClientTrusted(chain, authType) else manager.checkServerTrusted(chain, authType)
                return
            } catch (e: CertificateException) {
                if (firstError == null) firstError = e
            }
        }
        throw firstError ?: CertificateException("Nessun trust manager ha accettato il certificato")
    }
}

/**
 * Shared legacy TLS setup for Android 5.0–6.0 (Fire OS 5 is API 22):
 *  - installs Conscrypt when available so the TLS stack understands modern protocols/ciphers;
 *  - trusts both the system roots and the bundled modern roots, because the trust store of
 *    Android 5.1 predates them: ISRG Root X1/X2 (Let's Encrypt, portal and images),
 *    Sectigo Public Server Authentication Root R46 (the vix-content.net video CDN) and
 *    GTS Root R4 (AniList trailers, cross-signed by GlobalSign today);
 *  - forces TLS 1.2+ on every socket, because the platform leaves it off by default for clients.
 *
 * The resulting [SSLSocketFactory] and [X509TrustManager] are used by the single OkHttp client
 * that feeds both the JSON API and ExoPlayer's data source.
 */
object LegacyTls {

    private const val TAG = "LegacyTls"

    /** Modern roots missing from the Android 5.1 store that the live chains rely on. */
    private val BUNDLED_ROOTS = intArrayOf(
        R.raw.isrg_root_x1,
        R.raw.isrg_root_x2,
        R.raw.sectigo_r46,
        R.raw.gts_root_r4,
    )

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var socketFactory: SSLSocketFactory? = null

    @Volatile
    private var trustManager: X509TrustManager? = null

    /**
     * Cheap, main-thread-safe registration of the application context. It does not parse
     * certificates or install Conscrypt: the actual TLS stack is built on an IO thread by
     * [warmUp] or lazily at the first network client use.
     */
    fun install(context: Context) {
        appContext = context.applicationContext
    }

    /** Builds the SSLContext/Conscrypt stack on the calling thread. Call from an IO thread. */
    fun warmUp() {
        ensureBuilt()
    }

    /** Eager variant kept for callers/tests that want the stack ready immediately. */
    fun init(context: Context) {
        install(context)
        ensureBuilt()
    }

    fun socketFactory(): SSLSocketFactory {
        ensureBuilt()
        return socketFactory!!
    }

    fun trustManager(): X509TrustManager {
        ensureBuilt()
        return trustManager!!
    }

    private fun ensureBuilt() {
        if (socketFactory == null || trustManager == null) {
            synchronized(this) {
                if (socketFactory == null || trustManager == null) {
                    val built = build(appContext)
                    socketFactory = built.first
                    trustManager = built.second
                }
            }
        }
    }

    private fun build(context: Context?): Pair<SSLSocketFactory, X509TrustManager> {
        val managers = ArrayList<X509TrustManager>(2)
        runCatching { systemTrustManager() }.getOrNull()?.let { managers.add(it) }
        if (context != null) runCatching { bundledRootTrustManager(context) }.getOrNull()?.let { managers.add(it) }
        val manager: X509TrustManager = when (managers.size) {
            0 -> defaultTrustManager()
            1 -> managers[0]
            else -> CompositeTrustManager(managers)
        }
        val providerName = if (Build.VERSION.SDK_INT in Build.VERSION_CODES.LOLLIPOP_MR1 until Build.VERSION_CODES.N) {
            installConscrypt()
        } else {
            null
        }
        val sslContext = try {
            val base = if (providerName != null) SSLContext.getInstance("TLS", providerName) else SSLContext.getInstance("TLS")
            base.apply { init(null, arrayOf<TrustManager>(manager), null) }
        } catch (t: Throwable) {
            Log.w(TAG, "SSLContext con provider personalizzato non disponibile, uso il default", t)
            SSLContext.getInstance("TLS").apply { init(null, arrayOf<TrustManager>(manager), null) }
        }
        return LegacySocketFactory(sslContext.socketFactory) to manager
    }

    /** Installs Conscrypt only on API 22–23; newer Android has a recent enough TLS stack. */
    private fun installConscrypt(): String? = try {
        val provider = Conscrypt.newProviderBuilder().provideTrustManager(false).build()
        if (Security.getProvider(provider.name) == null) Security.insertProviderAt(provider, 1)
        provider.name
    } catch (t: Throwable) {
        Log.w(TAG, "Conscrypt non disponibile, uso il provider TLS di sistema", t)
        null
    }

    private fun systemTrustManager(): X509TrustManager = defaultTrustManager()

    private fun defaultTrustManager(): X509TrustManager {
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(null as KeyStore?)
        return factory.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
            ?: throw CertificateException("Nessun X509TrustManager di sistema")
    }

    private fun bundledRootTrustManager(context: Context): X509TrustManager? {
        val parser = CertificateFactory.getInstance("X.509")
        val certs = ArrayList<X509Certificate>()
        for (resId in BUNDLED_ROOTS) {
            runCatching {
                context.resources.openRawResource(resId).use { input ->
                    certs.addAll(
                        parser.generateCertificates(ByteArrayInputStream(input.readBytes()))
                            .filterIsInstance<X509Certificate>()
                    )
                }
            }
        }
        if (certs.isEmpty()) return null
        val keyStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null)
            certs.forEachIndexed { index, cert -> setCertificateEntry("bundled_$index", cert) }
        }
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(keyStore)
        return factory.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
    }
}

/** Forces TLS 1.2+ on sockets created by the wrapped platform/Conscrypt factory. */
private class LegacySocketFactory(private val delegate: SSLSocketFactory) : SSLSocketFactory() {

    override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites

    override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

    override fun createSocket(): Socket = configure(delegate.createSocket())

    override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket =
        configure(delegate.createSocket(s, host, port, autoClose))

    override fun createSocket(host: String, port: Int): Socket = configure(delegate.createSocket(host, port))

    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
        configure(delegate.createSocket(host, port, localHost, localPort))

    override fun createSocket(host: InetAddress, port: Int): Socket = configure(delegate.createSocket(host, port))

    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
        configure(delegate.createSocket(address, port, localAddress, localPort))

    private fun configure(socket: Socket): Socket {
        if (socket is SSLSocket) {
            val enabled = TlsPolicy.enabledProtocols(socket.supportedProtocols.toSet())
            if (enabled.isNotEmpty()) {
                runCatching { socket.enabledProtocols = enabled }
            }
        }
        return socket
    }
}
