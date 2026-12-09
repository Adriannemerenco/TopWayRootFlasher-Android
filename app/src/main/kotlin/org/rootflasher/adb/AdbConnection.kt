package org.rootflasher.adb

import org.rootflasher.core.FlashException
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The ADB wire protocol (CNXN/OPEN/OKAY/WRTE/CLSE, `shell,v2`, `sync:`) over any
 * [AdbChannel]. Extracted from the USB client so USB and Wi-Fi-TLS share one
 * implementation; the channel is swappable so the Wi-Fi transport can upgrade the
 * same connection from a plain socket to TLS mid-handshake (the A_STLS flow).
 *
 * NOT runtime-tested without a real device; the shared [org.rootflasher.core.Flasher]
 * that drives it is the verified part.
 */
class AdbConnection(private var channel: AdbChannel) {

    var maxData: Int = 256 * 1024
        private set
    private var nextLocalId = 1

    /** Swap the underlying channel (e.g. after a TLS upgrade). */
    fun setChannel(newChannel: AdbChannel) { channel = newChannel }

    class Msg(val command: Int, val arg0: Long, val arg1: Long, val payload: ByteArray)

    fun send(m: Msg) {
        val header = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        header.putInt(m.command)
        header.putInt(m.arg0.toInt())
        header.putInt(m.arg1.toInt())
        header.putInt(m.payload.size)
        header.putInt(checksum(m.payload))
        header.putInt(m.command xor -1)
        channel.writeFully(header.array())
        if (m.payload.isNotEmpty()) channel.writeFully(m.payload)
    }

    fun recv(): Msg {
        val header = channel.readFully(24)
        val buf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val command = buf.getInt(0)
        val arg0 = buf.getInt(4).toLong() and 0xffffffffL
        val arg1 = buf.getInt(8).toLong() and 0xffffffffL
        val length = buf.getInt(12)
        val payload = if (length > 0) channel.readFully(length) else ByteArray(0)
        return Msg(command, arg0, arg1, payload)
    }

    /** Record the device's max payload from its CNXN banner. */
    fun acceptCnxn(m: Msg) { maxData = m.arg1.toInt().coerceIn(4096, 1 shl 20) }

    fun close() = channel.close()

    // ---- high-level operations ----

    /** Run a command and return (combined output, exit code) via the shell v2 protocol. */
    fun shellV2(command: String): Pair<String, Int> {
        val stream = openStream("shell,v2,raw:$command")
        val out = ByteArrayOutputStream()
        var exit = -1
        loop@ while (true) {
            val packet = stream.read() ?: break
            var i = 0
            while (i < packet.size) {
                val id = packet[i].toInt() and 0xff
                val len = le32(packet, i + 1)
                val from = i + 5
                when (id) {
                    SHELL_STDOUT, SHELL_STDERR -> out.write(packet, from, len)
                    SHELL_EXIT -> { exit = if (len > 0) packet[from].toInt() and 0xff else 0; break@loop }
                }
                i = from + len
            }
        }
        stream.close()
        return String(out.toByteArray()).trim() to exit
    }

    fun push(local: File, remotePath: String, mode: Int = 0b110_100_100) {
        val stream = openStream("sync:")
        stream.write(syncReq("SEND", "$remotePath,$mode".toByteArray()))
        local.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                stream.write(syncReq("DATA", buffer.copyOf(n)))
            }
        }
        stream.write(syncReq("DONE", ByteArray(0), (System.currentTimeMillis() / 1000).toInt()))
        val reply = readSyncReply(stream)
        if (reply.first != "OKAY") throw FlashException("USB/Wi-Fi push not confirmed: ${reply.first} ${String(reply.second)}")
        stream.write(syncReq("QUIT", ByteArray(0)))
        stream.close()
    }

    fun pull(remotePath: String, local: File) {
        val stream = openStream("sync:")
        stream.write(syncReq("RECV", remotePath.toByteArray()))
        local.outputStream().buffered().use { sink ->
            var carry = ByteArray(0)
            done@ while (true) {
                val packet = stream.read() ?: break
                carry += packet
                while (carry.size >= 8) {
                    val id = String(carry, 0, 4)
                    val len = le32(carry, 4)
                    if (id == "DONE") { carry = ByteArray(0); break@done }
                    if (id == "FAIL") throw FlashException("pull: ${String(carry, 8, minOf(len, carry.size - 8))}")
                    if (id != "DATA") throw FlashException("pull: unexpected block $id.")
                    if (carry.size < 8 + len) break
                    sink.write(carry, 8, len)
                    carry = carry.copyOfRange(8 + len, carry.size)
                }
            }
        }
        stream.write(syncReq("QUIT", ByteArray(0)))
        stream.close()
    }

    // ---- stream layer ----

    private fun openStream(service: String): Stream {
        val local = nextLocalId++
        send(Msg(A_OPEN, local.toLong(), 0, (service + "\u0000").toByteArray()))
        while (true) {
            val m = recv()
            if (m.arg1.toInt() != local && m.command != A_CNXN) continue
            when (m.command) {
                A_OKAY -> return Stream(local, m.arg0.toInt())
                A_CLSE -> throw FlashException("The unit rejected the service: $service")
                else -> throw FlashException("Unexpected reply to OPEN: 0x${m.command.toString(16)}")
            }
        }
    }

    private inner class Stream(val localId: Int, val remoteId: Int) {
        fun write(data: ByteArray) {
            var offset = 0
            while (offset < data.size || (offset == 0 && data.isEmpty())) {
                val chunk = data.copyOfRange(offset, minOf(offset + maxData, data.size))
                send(Msg(A_WRTE, localId.toLong(), remoteId.toLong(), chunk))
                awaitOkay()
                if (data.isEmpty()) break
                offset += chunk.size
            }
        }

        fun read(): ByteArray? {
            while (true) {
                val m = recv()
                when (m.command) {
                    A_WRTE -> { send(Msg(A_OKAY, localId.toLong(), remoteId.toLong(), ByteArray(0))); return m.payload }
                    A_OKAY -> continue
                    A_CLSE -> { send(Msg(A_CLSE, localId.toLong(), remoteId.toLong(), ByteArray(0))); return null }
                    else -> throw FlashException("Unexpected packet in stream: 0x${m.command.toString(16)}")
                }
            }
        }

        fun close() {
            send(Msg(A_CLSE, localId.toLong(), remoteId.toLong(), ByteArray(0)))
            repeat(8) { val m = recv(); if (m.command == A_CLSE) return }
        }

        private fun awaitOkay() {
            while (true) {
                val m = recv()
                when (m.command) {
                    A_OKAY -> return
                    A_WRTE -> send(Msg(A_OKAY, localId.toLong(), remoteId.toLong(), ByteArray(0)))
                    A_CLSE -> throw FlashException("The stream was closed by the unit during write.")
                    else -> throw FlashException("Unexpected packet while awaiting OKAY.")
                }
            }
        }
    }

    private fun readSyncReply(stream: Stream): Pair<String, ByteArray> {
        val packet = stream.read() ?: return "FAIL" to "stream closed".toByteArray()
        val id = String(packet, 0, 4)
        val len = le32(packet, 4)
        val data = if (packet.size >= 8 + len) packet.copyOfRange(8, 8 + len) else ByteArray(0)
        return id to data
    }

    companion object {
        const val A_CNXN = 0x4e584e43
        const val A_OPEN = 0x4e45504f
        const val A_OKAY = 0x59414b4f
        const val A_CLSE = 0x45534c43
        const val A_WRTE = 0x45545257
        const val A_AUTH = 0x48545541
        const val A_STLS = 0x534c5453
        const val VERSION = 0x01000001L
        const val MAXDATA = 256 * 1024L
        const val AUTH_TOKEN = 1L
        const val AUTH_SIGNATURE = 2L
        const val AUTH_RSAPUBLICKEY = 3L
        const val STLS_VERSION = 1L
        private const val SHELL_STDOUT = 1
        private const val SHELL_STDERR = 2
        private const val SHELL_EXIT = 3

        fun cnxnBanner(): ByteArray = "host::features=shell_v2,cmd\u0000".toByteArray()

        private fun checksum(payload: ByteArray): Int {
            var sum = 0L
            for (b in payload) sum += (b.toInt() and 0xff)
            return sum.toInt()
        }

        fun le32(b: ByteArray, off: Int): Int =
            (b[off].toInt() and 0xff) or ((b[off + 1].toInt() and 0xff) shl 8) or
                ((b[off + 2].toInt() and 0xff) shl 16) or ((b[off + 3].toInt() and 0xff) shl 24)

        fun syncReq(id: String, data: ByteArray, lenOverride: Int? = null): ByteArray {
            val len = lenOverride ?: data.size
            val out = ByteArray(8 + data.size)
            System.arraycopy(id.toByteArray(), 0, out, 0, 4)
            out[4] = (len and 0xff).toByte()
            out[5] = ((len ushr 8) and 0xff).toByte()
            out[6] = ((len ushr 16) and 0xff).toByte()
            out[7] = ((len ushr 24) and 0xff).toByte()
            System.arraycopy(data, 0, out, 8, data.size)
            return out
        }
    }
}
