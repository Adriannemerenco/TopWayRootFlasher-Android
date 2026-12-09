package org.rootflasher.wifi

import org.conscrypt.Conscrypt
import org.rootflasher.adb.AdbIdentity
import java.net.Socket
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/**
 * TLS 1.3 for ADB wireless debugging, via Conscrypt (which also exposes the RFC-5705
 * keying-material export the pairing handshake needs). Mirrors AOSP's `tls_connection`:
 * present the adb key's self-signed cert as the client identity, and accept any peer
 * cert (the device authenticates us by matching our public key to the paired key).
 */
object AdbTls {
    private val provider by lazy { Conscrypt.newProvider() }

    /** TLS context whose client identity is [identity]'s cert + key; trusts any peer. */
    fun context(identity: AdbIdentity): SSLContext {
        val ks = KeyStore.getInstance("PKCS12").apply { load(null, null) }
        ks.setKeyEntry("adb", identity.privateKey, CHARS, arrayOf<java.security.cert.Certificate>(identity.certificate))
        val kmf = KeyManagerFactory.getInstance("PKIX").apply { init(ks, CHARS) }
        val ctx = SSLContext.getInstance("TLS", provider)
        ctx.init(kmf.keyManagers, arrayOf(TRUST_ALL), SecureRandom())
        return ctx
    }

    /** Upgrade an already-connected plaintext [socket] to TLS (STARTTLS-style). */
    fun startTls(ctx: SSLContext, socket: Socket, host: String, port: Int): SSLSocket {
        val ssl = ctx.socketFactory.createSocket(socket, host, port, true) as SSLSocket
        ssl.enabledProtocols = arrayOf("TLSv1.3")
        ssl.useClientMode = true
        ssl.startHandshake()
        return ssl
    }

    /** RFC 5705 exporter — label "adb-label\0" (NUL included), 64 bytes, as AOSP uses. */
    fun exportKeyingMaterial(ssl: SSLSocket): ByteArray =
        Conscrypt.exportKeyingMaterial(ssl, "adb-label\u0000", null, 64)

    private val CHARS = CharArray(0)

    private val TRUST_ALL = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
    }
}
