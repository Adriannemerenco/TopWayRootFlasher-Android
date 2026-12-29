package org.rootflasher.wifi

import org.rootflasher.core.tr

import org.rootflasher.adb.AdbConnection
import org.rootflasher.adb.AdbConnection.Companion.A_AUTH
import org.rootflasher.adb.AdbConnection.Companion.A_CNXN
import org.rootflasher.adb.AdbConnection.Companion.A_STLS
import org.rootflasher.adb.AdbConnection.Companion.AUTH_RSAPUBLICKEY
import org.rootflasher.adb.AdbConnection.Companion.AUTH_SIGNATURE
import org.rootflasher.adb.AdbConnection.Companion.AUTH_TOKEN
import org.rootflasher.adb.AdbConnection.Companion.MAXDATA
import org.rootflasher.adb.AdbConnection.Companion.STLS_VERSION
import org.rootflasher.adb.AdbConnection.Companion.VERSION
import org.rootflasher.adb.AdbConnectionShell
import org.rootflasher.adb.AdbIdentity
import org.rootflasher.adb.StreamChannel
import org.rootflasher.core.FlashException
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Wi-Fi host connection. Handles all three ADB-over-TCP entry points:
 *  - A_STLS: Android 11+ "Wireless debugging" — upgrade to TLS (device trusts our paired cert);
 *  - A_AUTH: plain `adb tcpip` — RSA-sign the token (classic allow dialog);
 *  - A_CNXN: already trusted.
 *
 * Post-handshake, everything is the shared [AdbConnectionShell]. The TLS path needs the
 * head unit to have been paired first ([AdbPairing]).
 */
object WifiAdb {
    fun connect(host: String, port: Int, identity: AdbIdentity): AdbConnectionShell {
        val socket = Socket()
        socket.connect(InetSocketAddress(host, port), 10_000)
        val conn = AdbConnection(StreamChannel(socket.inputStream, socket.outputStream, socket))
        conn.send(AdbConnection.Msg(A_CNXN, VERSION, MAXDATA, AdbConnection.cnxnBanner()))

        var sentSignature = false
        while (true) {
            val m = conn.recv()
            when (m.command) {
                A_CNXN -> { conn.acceptCnxn(m); return AdbConnectionShell(conn, "$host:$port") }
                A_STLS -> {
                    conn.send(AdbConnection.Msg(A_STLS, STLS_VERSION, 0, ByteArray(0)))
                    // Platform TLS provider for the connection: it presents the client cert in
                    // STARTTLS mode; the bundled Conscrypt (used for pairing) does not here.
                    val ssl = AdbTls.upgrade(AdbTls.connectionContext(identity), socket, host, port)
                    conn.setChannel(StreamChannel(ssl.inputStream, ssl.outputStream, ssl))
                    val after = conn.recv()
                    if (after.command != A_CNXN)
                        throw FlashException(tr("Expected CNXN after TLS, got 0x${after.command.toString(16)}. Pair the unit first?", "Ожидался CNXN после TLS, получено 0x${after.command.toString(16)}. Магнитола сопряжена?"))
                    conn.acceptCnxn(after)
                    return AdbConnectionShell(conn, "$host:$port")
                }
                A_AUTH -> {
                    if (m.arg0 != AUTH_TOKEN) throw FlashException("Unexpected ADB response (AUTH ${m.arg0}).")
                    if (!sentSignature) {
                        conn.send(AdbConnection.Msg(A_AUTH, AUTH_SIGNATURE, 0, identity.signToken(m.payload)))
                        sentSignature = true
                    } else {
                        conn.send(AdbConnection.Msg(A_AUTH, AUTH_RSAPUBLICKEY, 0, identity.adbPublicKey))
                    }
                }
                else -> throw FlashException("Unexpected ADB packet 0x${m.command.toString(16)} on connect.")
            }
        }
    }
}
