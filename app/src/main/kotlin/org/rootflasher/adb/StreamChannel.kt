package org.rootflasher.adb

import org.rootflasher.core.FlashException
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream

/** [AdbChannel] over a socket's streams — plain TCP or a TLS-wrapped socket. */
class StreamChannel(
    private val input: InputStream,
    private val output: OutputStream,
    private val closeable: Closeable,
) : AdbChannel {
    override fun writeFully(data: ByteArray) {
        output.write(data)
        output.flush()
    }

    override fun readFully(count: Int): ByteArray {
        val out = ByteArray(count)
        var filled = 0
        while (filled < count) {
            val n = input.read(out, filled, count - filled)
            if (n < 0) throw FlashException("Connection closed by the unit.")
            filled += n
        }
        return out
    }

    override fun close() { runCatching { closeable.close() } }
}
