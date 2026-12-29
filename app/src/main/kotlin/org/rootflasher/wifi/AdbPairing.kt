package org.rootflasher.wifi

import org.rootflasher.core.tr

import com.flyfish233.crypto.spake2.Spake2Context
import com.flyfish233.crypto.spake2.Spake2Role
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.HKDFParameters
import org.rootflasher.adb.AdbIdentity
import org.rootflasher.core.FlashException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Android 11+ "pair with code" — the one-time handshake that teaches the head unit to
 * trust this app's ADB key. Port of AOSP `pairing_connection` + `pairing_auth`:
 *
 *   TLS 1.3 → export 64 bytes keying material (label "adb-label\0")
 *   → password = pairingCode + exported → SPAKE2 (BoringSSL, names "adb pair client/server\0")
 *   → HKDF-SHA256 → AES-128-GCM → exchange 8192-byte PeerInfo (our ADB public key).
 *
 * A wrong 6-digit code makes the GCM open fail — surfaced as a clear error.
 *
 * NOT runtime-tested without a real TS105; implemented strictly to the AOSP/BoringSSL spec.
 */
object AdbPairing {
    private const val SPAKE2_MSG = 0
    private const val PEER_INFO = 1
    private const val PEER_INFO_SIZE = 8192
    private const val ADB_RSA_PUB_KEY = 0

    fun pair(host: String, port: Int, code: String, identity: AdbIdentity) {
        val socket = Socket()
        socket.connect(InetSocketAddress(host, port), 10_000)
        try {
            val ssl = AdbTls.startTls(AdbTls.context(identity), socket, host, port)
            val exported = AdbTls.exportKeyingMaterial(ssl)
            val password = code.toByteArray(Charsets.UTF_8) + exported

            val spake = Spake2Context(
                Spake2Role.Alice,
                "adb pair client\u0000".toByteArray(Charsets.UTF_8),
                "adb pair server\u0000".toByteArray(Charsets.UTF_8),
            )
            val input = ssl.inputStream
            val output = ssl.outputStream
            try {
                val myMsg = spake.generateMessage(password)
                writePacket(output, SPAKE2_MSG, myMsg)
                val (type1, peerMsg) = readPacket(input)
                if (type1 != SPAKE2_MSG) throw FlashException("Pairing: unexpected packet type $type1.")
                val sharedKey = spake.processMessage(peerMsg)

                val cipher = Aes128Gcm(sharedKey)
                val peerInfo = buildPeerInfo(identity.adbPublicKey)
                writePacket(output, PEER_INFO, cipher.encrypt(peerInfo))
                val (type2, encPeer) = readPacket(input)
                if (type2 != PEER_INFO) throw FlashException("Pairing: unexpected response type $type2.")
                val decrypted = try {
                    cipher.decrypt(encPeer)
                } catch (e: Exception) {
                    throw FlashException(tr("Pairing failed — check the 6-digit code and try again.", "Сопряжение не удалось — проверьте 6-значный код и повторите."))
                }
                if (decrypted.size != PEER_INFO_SIZE) throw FlashException("Pairing: malformed peer info.")
                // Success: the head unit now trusts our ADB key.
            } finally {
                runCatching { spake.close() }
                runCatching { ssl.close() }
            }
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun buildPeerInfo(adbPublicKey: ByteArray): ByteArray {
        val info = ByteArray(PEER_INFO_SIZE)
        info[0] = ADB_RSA_PUB_KEY.toByte()
        val n = minOf(adbPublicKey.size, PEER_INFO_SIZE - 1)
        System.arraycopy(adbPublicKey, 0, info, 1, n)
        return info
    }

    // ---- pairing packet framing: [version=1][type=1B][payload uint32 BIG-ENDIAN] ----

    private fun writePacket(out: OutputStream, type: Int, payload: ByteArray) {
        val header = ByteArray(6)
        header[0] = 1 // version
        header[1] = type.toByte()
        header[2] = ((payload.size ushr 24) and 0xff).toByte()
        header[3] = ((payload.size ushr 16) and 0xff).toByte()
        header[4] = ((payload.size ushr 8) and 0xff).toByte()
        header[5] = (payload.size and 0xff).toByte()
        out.write(header)
        out.write(payload)
        out.flush()
    }

    private fun readPacket(input: InputStream): Pair<Int, ByteArray> {
        val header = readFully(input, 6)
        if (header[0].toInt() != 1) throw FlashException("Pairing: unsupported header version ${header[0]}.")
        val type = header[1].toInt() and 0xff
        val len = ((header[2].toInt() and 0xff) shl 24) or ((header[3].toInt() and 0xff) shl 16) or
            ((header[4].toInt() and 0xff) shl 8) or (header[5].toInt() and 0xff)
        if (len <= 0 || len > PEER_INFO_SIZE * 2) throw FlashException("Pairing: bad payload length $len.")
        return type to readFully(input, len)
    }

    private fun readFully(input: InputStream, count: Int): ByteArray {
        val out = ByteArray(count)
        var filled = 0
        while (filled < count) {
            val n = input.read(out, filled, count - filled)
            if (n < 0) throw FlashException("Pairing: connection closed by the unit.")
            filled += n
        }
        return out
    }

    /**
     * AES-128-GCM with the key derived via HKDF-SHA256, and the 12-byte nonce built from
     * a per-direction little-endian counter — exactly AOSP's `Aes128Gcm`.
     */
    private class Aes128Gcm(keyMaterial: ByteArray) {
        private val key: SecretKeySpec
        private var encSeq = 0L
        private var decSeq = 0L

        init {
            val info = "adb pairing_auth aes-128-gcm key".toByteArray(Charsets.UTF_8)
            val hkdf = HKDFBytesGenerator(SHA256Digest())
            hkdf.init(HKDFParameters(keyMaterial, null, info))
            val out = ByteArray(16)
            hkdf.generateBytes(out, 0, 16)
            key = SecretKeySpec(out, "AES")
        }

        private fun nonce(counter: Long): ByteArray {
            val n = ByteArray(12)
            for (i in 0 until 8) n[i] = ((counter ushr (8 * i)) and 0xff).toByte()
            return n
        }

        fun encrypt(plaintext: ByteArray): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, nonce(encSeq)))
            val out = cipher.doFinal(plaintext)
            encSeq++
            return out
        }

        fun decrypt(ciphertext: ByteArray): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, nonce(decSeq)))
            val out = cipher.doFinal(ciphertext)
            decSeq++
            return out
        }
    }
}
