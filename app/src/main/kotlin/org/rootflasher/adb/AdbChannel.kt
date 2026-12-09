package org.rootflasher.adb

/**
 * A reliable, ordered, bidirectional byte pipe the ADB message layer runs over.
 * Implemented by USB bulk endpoints and by plain / TLS TCP sockets, so the same
 * [AdbConnection] protocol drives every transport.
 */
interface AdbChannel {
    fun writeFully(data: ByteArray)
    fun readFully(count: Int): ByteArray
    fun close()
}
