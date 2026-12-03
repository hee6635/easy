package io.github.hee6635.drawer.crema

import android.content.Context
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import okhttp3.TlsVersion
import java.net.InetAddress
import java.net.Socket
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * 안드로이드 4.4가 요즘 서버에 붙게 해 주는 연결.
 *  - TLS 1.2를 직접 켠다 (4.4는 지원하지만 기본으로 꺼져 있다)
 *  - 기기에 없는 요즘 인증 기관(예: ISRG Root X1, GTS Root)을 앱 안 목록(res/raw/cacerts.pem, Mozilla 목록)으로 더한다
 */
object Net {
    @Volatile private var client: OkHttpClient? = null

    fun client(ctx: Context): OkHttpClient {
        client?.let { return it }
        val tm = trustManager(ctx)
        val ssl = SSLContext.getInstance("TLS")
        ssl.init(null, arrayOf(tm), null)
        val spec = ConnectionSpec.Builder(ConnectionSpec.MODERN_TLS).tlsVersions(TlsVersion.TLS_1_2).build()
        val c = OkHttpClient.Builder()
            .sslSocketFactory(Tls12(ssl.socketFactory), tm)
            .connectionSpecs(listOf(spec, ConnectionSpec.COMPATIBLE_TLS))
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
        client = c
        return c
    }

    private fun trustManager(ctx: Context): X509TrustManager {
        val ks = KeyStore.getInstance(KeyStore.getDefaultType())
        ks.load(null, null)
        // 기기에 원래 있는 인증 기관
        try {
            val sys = KeyStore.getInstance("AndroidCAStore")
            sys.load(null, null)
            val names = sys.aliases()
            while (names.hasMoreElements()) {
                val a = names.nextElement()
                val cert = sys.getCertificate(a)
                if (cert != null) ks.setCertificateEntry("sys-$a", cert)
            }
        } catch (_: Exception) {}
        // 앱에 넣어 둔 요즘 인증 기관
        val cf = CertificateFactory.getInstance("X.509")
        ctx.resources.openRawResource(R.raw.cacerts).use { input ->
            val pem = input.readBytes().toString(Charsets.US_ASCII)
            var i = 0
            Regex("-----BEGIN CERTIFICATE-----[\\s\\S]+?-----END CERTIFICATE-----").findAll(pem).forEach { m ->
                try {
                    val cert = cf.generateCertificate(m.value.toByteArray(Charsets.US_ASCII).inputStream()) as X509Certificate
                    ks.setCertificateEntry("app-" + (i++), cert)
                } catch (_: Exception) {}
            }
        }
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tmf.init(ks)
        return tmf.trustManagers.first { it is X509TrustManager } as X509TrustManager
    }

    /** 만드는 소켓마다 TLS 1.2를 켠다 */
    private class Tls12(private val d: SSLSocketFactory) : SSLSocketFactory() {
        private fun on(s: Socket): Socket {
            if (s is SSLSocket) {
                val want = arrayOf("TLSv1.2", "TLSv1.1")
                s.enabledProtocols = want.filter { s.supportedProtocols.contains(it) }.toTypedArray().ifEmpty { s.enabledProtocols }
            }
            return s
        }
        override fun getDefaultCipherSuites(): Array<String> = d.defaultCipherSuites
        override fun getSupportedCipherSuites(): Array<String> = d.supportedCipherSuites
        override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket = on(d.createSocket(s, host, port, autoClose))
        override fun createSocket(host: String, port: Int): Socket = on(d.createSocket(host, port))
        override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket = on(d.createSocket(host, port, local, localPort))
        override fun createSocket(host: InetAddress, port: Int): Socket = on(d.createSocket(host, port))
        override fun createSocket(address: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket = on(d.createSocket(address, port, local, localPort))
    }
}
