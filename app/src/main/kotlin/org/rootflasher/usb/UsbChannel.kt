package org.rootflasher.usb

import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import org.rootflasher.adb.AdbChannel
import org.rootflasher.core.FlashException

/** [AdbChannel] over USB bulk endpoints, with read buffering for partial transfers. */
class UsbChannel(
    private val connection: UsbDeviceConnection,
    private val inEp: UsbEndpoint,
    private val outEp: UsbEndpoint,
) : AdbChannel {
    private var carry = ByteArray(0)

    override fun writeFully(data: ByteArray) {
        var offset = 0
        while (offset < data.size) {
            val n = connection.bulkTransfer(outEp, data.copyOfRange(offset, data.size), data.size - offset, TIMEOUT)
            if (n < 0) throw FlashException("USB write error.")
            offset += n
        }
    }

    override fun readFully(count: Int): ByteArray {
        val out = ByteArray(count)
        var filled = 0
        if (carry.isNotEmpty()) {
            val take = minOf(carry.size, count)
            System.arraycopy(carry, 0, out, 0, take)
            carry = carry.copyOfRange(take, carry.size)
            filled = take
        }
        val chunk = ByteArray(16 * 1024)
        while (filled < count) {
            val n = connection.bulkTransfer(inEp, chunk, chunk.size, TIMEOUT)
            if (n < 0) throw FlashException("USB read error (no response from the unit).")
            val use = minOf(n, count - filled)
            System.arraycopy(chunk, 0, out, filled, use)
            filled += use
            if (n > use) carry += chunk.copyOfRange(use, n)
        }
        return out
    }

    override fun close() { runCatching { connection.close() } }

    private companion object { const val TIMEOUT = 15000 }
}
