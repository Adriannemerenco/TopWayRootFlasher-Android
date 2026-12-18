package org.rootflasher.wifi

import org.conscrypt.Conscrypt
import org.rootflasher.adb.AdbIdentity
import java.net.Socket
import java.net.Socket as JSocket
import java.security.Principal
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager

/**
 * TLS 1.3 for ADB wireless debugging, via Conscrypt (which also exposes the RFC-5705
 * keying-material export the pairing handshake needs). Mirrors AOSP's `tls_connection`:
 * present the adb key's self-signed cert as the client identity, and accept any peer
 * cert (the device authenticates us by matching our public key to the paired key).
 */
object AdbTls {
    private val provider by lazy { Conscrypt.newProvider() }

    /**
     * Pairing TLS context — uses the BUNDLED Conscrypt provider, which exposes the
     * RFC-5705 keying-material export the SPAKE2 password needs.
     */
    fun context(identity: AdbIdentity): SSLContext {
        val ctx = SSLContext.getInstance("TLS", provider)
        ctx.init(arrayOf(FixedKeyManager(identity)), arrayOf(TRUST_ALL), SecureRandom())
        return ctx
    }

    /**
     * Connection TLS context — uses the PLATFORM provider (system Conscrypt). Its
     * layered STARTTLS socket presents our client certificate correctly; the bundled
     * Conscrypt provider does not after plaintext I/O on the socket (the device then
     * replies `certificate_required`). Matches the working Shizuku adb client.
     */
    fun connectionContext(identity: AdbIdentity): SSLContext {
        val ctx = SSLContext.getInstance("TLSv1.3")
        ctx.init(arrayOf(FixedKeyManager(identity)), arrayOf(TRUST_ALL), SecureRandom())
        return ctx
    }

    /**
     * Always presents the adb cert, regardless of the server's requested key types or
     * acceptable-CA list. adb's CertificateRequest doesn't list our self-signed issuer,
     * so a default KeyManager would decline and the device replies with a
     * `certificate_required` TLS alert — which is exactly what we must avoid.
     */
    private class FixedKeyManager(private val identity: AdbIdentity) : X509ExtendedKeyManager() {
        private val alias = "adb"
        private val chain = arrayOf(identity.certificate)
        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?) = arrayOf(alias)
        override fun chooseClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, socket: JSocket?) = alias
        override fun chooseEngineClientAlias(keyType: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?) = alias
        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?) = arrayOf(alias)
        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: JSocket?) = alias
        override fun chooseEngineServerAlias(keyType: String?, issuers: Array<out Principal>?, engine: SSLEngine?) = alias
        override fun getCertificateChain(alias: String?): Array<X509Certificate> = chain
        override fun getPrivateKey(alias: String?): PrivateKey = identity.privateKey
    }

    /** Upgrade an already-connected plaintext [socket] to TLS (STARTTLS-style). */
    fun startTls(ctx: SSLContext, socket: Socket, host: String, port: Int): SSLSocket {
        val ssl = ctx.socketFactory.createSocket(socket, host, port, true) as SSLSocket
        ssl.enabledProtocols = arrayOf("TLSv1.3")
        ssl.useClientMode = true
        ssl.startHandshake()
        return ssl
    }

    /** Minimal STARTTLS upgrade (platform provider) — no extra SSLParameters, like Shizuku. */
    fun upgrade(ctx: SSLContext, socket: Socket, host: String, port: Int): SSLSocket {
        val ssl = ctx.socketFactory.createSocket(socket, host, port, true) as SSLSocket
        ssl.startHandshake()
        return ssl
    }

    /** RFC 5705 exporter — label "adb-label\0" (NUL included), 64 bytes, as AOSP uses. */
    fun exportKeyingMaterial(ssl: SSLSocket): ByteArray =
        Conscrypt.exportKeyingMaterial(ssl, "adb-label\u0000", null, 64)

    private val TRUST_ALL = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
    }
}
