package org.rootflasher.usb

import org.rootflasher.adb.AdbConnection
import org.rootflasher.adb.AdbConnection.Companion.A_AUTH
import org.rootflasher.adb.AdbConnection.Companion.A_CNXN
import org.rootflasher.adb.AdbConnection.Companion.AUTH_RSAPUBLICKEY
import org.rootflasher.adb.AdbConnection.Companion.AUTH_SIGNATURE
import org.rootflasher.adb.AdbConnection.Companion.AUTH_TOKEN
import org.rootflasher.adb.AdbConnection.Companion.MAXDATA
import org.rootflasher.adb.AdbConnection.Companion.VERSION
import org.rootflasher.adb.AdbConnectionShell
import org.rootflasher.adb.AdbIdentity
import org.rootflasher.core.FlashException

/**
 * USB-OTG host handshake: open the shared [AdbConnection] over a [UsbChannel] and run
 * the ADB CNXN/AUTH exchange (RSA-signing the device's token, offering the public key
 * so the "Allow debugging?" dialog appears). The post-handshake work is the shared
 * [AdbConnectionShell].
 */
object UsbAdb {
    fun connect(channel: UsbChannel, identity: AdbIdentity): AdbConnectionShell {
        val conn = AdbConnection(channel)
        conn.send(AdbConnection.Msg(A_CNXN, VERSION, MAXDATA, AdbConnection.cnxnBanner()))
        var sentSignature = false
        while (true) {
            val m = conn.recv()
            when (m.command) {
                A_CNXN -> { conn.acceptCnxn(m); return AdbConnectionShell(conn, "usb") }
                A_AUTH -> {
                    if (m.arg0 != AUTH_TOKEN) throw FlashException("Unexpected ADB response (AUTH ${m.arg0}).")
                    if (!sentSignature) {
                        conn.send(AdbConnection.Msg(A_AUTH, AUTH_SIGNATURE, 0, identity.signToken(m.payload)))
                        sentSignature = true
                    } else {
                        conn.send(AdbConnection.Msg(A_AUTH, AUTH_RSAPUBLICKEY, 0, identity.adbPublicKey))
                    }
                }
                else -> throw FlashException("Unexpected ADB packet 0x${m.command.toString(16)} during connect.")
            }
        }
    }
}
