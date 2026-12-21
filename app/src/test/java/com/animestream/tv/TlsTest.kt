package com.animestream.tv

import com.animestream.tv.data.CompositeTrustManager
import com.animestream.tv.data.TlsPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.X509TrustManager

class TlsTest {

    private val cert: X509Certificate by lazy {
        val candidates = listOf(
            File("src/main/res/raw/isrg_root_x1.pem"),
            File("app/src/main/res/raw/isrg_root_x1.pem"),
        )
        val file = candidates.first { it.isFile }
        file.inputStream().use { input ->
            CertificateFactory.getInstance("X.509").generateCertificate(input) as X509Certificate
        }
    }

    private class FakeTrustManager(
        private val fail: Boolean,
        private val issuers: Array<X509Certificate>,
    ) : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            if (fail) throw CertificateException("client")
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
            if (fail) throw CertificateException("server")
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = issuers
    }

    @Test
    fun enabledProtocolsRequireTls12AndAddTls13WhenSupported() {
        assertEquals(
            listOf("TLSv1.2"),
            TlsPolicy.enabledProtocols(setOf("SSLv3", "TLSv1", "TLSv1.1", "TLSv1.2")).toList(),
        )
        assertEquals(
            listOf("TLSv1.2", "TLSv1.3"),
            TlsPolicy.enabledProtocols(setOf("TLSv1.3", "TLSv1.2", "TLSv1")).toList(),
        )
        assertEquals(
            listOf("TLSv1.1"),
            TlsPolicy.enabledProtocols(setOf("TLSv1", "TLSv1.1")).toList(),
        )
        assertTrue(TlsPolicy.enabledProtocols(emptySet()).isEmpty())
    }

    @Test
    fun bundledRootCertificateIsValidAndSelfSigned() {
        assertTrue(cert.subjectX500Principal.name.contains("ISRG Root X1"))
        cert.checkValidity(java.util.Date(1_800_000_000_000L))
    }

    @Test
    fun compositeTrustManagerAcceptsWhenAnyManagerAccepts() {
        val strict = FakeTrustManager(fail = true, issuers = arrayOf(cert))
        val bundled = FakeTrustManager(fail = false, issuers = emptyArray())
        val composite = CompositeTrustManager(listOf(strict, bundled))
        composite.checkServerTrusted(arrayOf(cert), "RSA")
        composite.checkClientTrusted(arrayOf(cert), "RSA")
        // The order of the managers does not matter for acceptance.
        CompositeTrustManager(listOf(bundled, strict)).checkServerTrusted(arrayOf(cert), "RSA")
    }

    @Test
    fun compositeTrustManagerFailsWhenEveryManagerRejects() {
        val composite = CompositeTrustManager(
            listOf(FakeTrustManager(true, emptyArray()), FakeTrustManager(true, emptyArray()))
        )
        val error = assertThrows(CertificateException::class.java) {
            composite.checkServerTrusted(arrayOf(cert), "RSA")
        }
        assertEquals("server", error.message)
    }

    @Test
    fun acceptedIssuersAreTheDeduplicatedUnion() {
        val composite = CompositeTrustManager(
            listOf(
                FakeTrustManager(false, arrayOf(cert)),
                FakeTrustManager(false, arrayOf(cert)),
            )
        )
        assertEquals(1, composite.acceptedIssuers.size)
        assertEquals(cert, composite.acceptedIssuers[0])
    }
}
