package org.rootflasher.core

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/** SHA-256 helpers, matching the lowercase-hex convention of the C# `Firmware.Hash`. */
object Hashing {
    fun hex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xff
            sb.append(HEX[v ushr 4]); sb.append(HEX[v and 0x0f])
        }
        return sb.toString()
    }

    fun sha256(data: ByteArray): String = hex(MessageDigest.getInstance("SHA-256").digest(data))

    fun sha256(stream: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(1 shl 20)
        while (true) {
            val n = stream.read(buffer)
            if (n < 0) break
            digest.update(buffer, 0, n)
        }
        return hex(digest.digest())
    }

    fun sha256File(path: String): String = File(path).inputStream().buffered().use { sha256(it) }

    private val HEX = "0123456789abcdef".toCharArray()
}
