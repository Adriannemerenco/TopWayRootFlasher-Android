package org.rootflasher.adb

import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import org.bouncycastle.asn1.x500.X500Name
import java.io.File
import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPrivateCrtKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.RSAPublicKeySpec
import java.util.Base64
import java.util.Date

/**
 * The app's persistent ADB RSA identity. One 2048-bit key drives three things:
 *  - USB AUTH signing and the `AUTH(type=3)` / pairing PeerInfo public key, both in
 *    adb's `ANDROID_PUBKEY` wire format ([adbPublicKey]);
 *  - the self-signed X.509 client certificate presented during Wi-Fi TLS ([certificate]),
 *    whose RSA public key the device matches against the paired key.
 *
 * The key is generated once and stored (PKCS#8 PEM) so the head unit remembers the
 * grant and the pairing across runs.
 */
class AdbIdentity private constructor(
    val privateKey: PrivateKey,
    val publicKey: RSAPublicKey,
    val adbPublicKey: ByteArray,
) {
    /** A fresh self-signed cert from this key (regenerated per use; the device keys on the public key). */
    val certificate: X509Certificate by lazy {
        val name = X500Name("CN=RootFlasher")
        val now = System.currentTimeMillis()
        val builder = JcaX509v3CertificateBuilder(
            name,
            BigInteger.valueOf(now),
            Date(now - 24L * 3600 * 1000),
            Date(now + 20L * 365 * 24 * 3600 * 1000),
            name,
            publicKey,
        )
        val signer = JcaContentSignerBuilder("SHA256withRSA").build(privateKey)
        JcaX509CertificateConverter().getCertificate(builder.build(signer))
    }

    /** Sign an ADB AUTH token: PKCS#1 v1.5 over SHA-1 DigestInfo prefix + token (adb's RSA_sign). */
    fun signToken(token: ByteArray): ByteArray {
        val cipher = javax.crypto.Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, privateKey)
        return cipher.doFinal(SHA1_PREFIX + token)
    }

    companion object {
        // PKCS#1 v1.5 DigestInfo prefix for SHA-1.
        private val SHA1_PREFIX = byteArrayOf(
            0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14
        )

        fun load(dir: File, name: String = "adbkey"): AdbIdentity {
            dir.mkdirs()
            val priv = File(dir, name)
            val pub = File(dir, "$name.pub")
            if (!priv.exists() || !pub.exists()) generate(priv, pub)
            val pem = priv.readText()
                .replace("-----BEGIN PRIVATE KEY-----", "")
                .replace("-----END PRIVATE KEY-----", "")
                .replace(Regex("\\s"), "")
            val privateKey = KeyFactory.getInstance("RSA")
                .generatePrivate(PKCS8EncodedKeySpec(Base64.getDecoder().decode(pem)))
            val crt = privateKey as RSAPrivateCrtKey
            val publicKey = KeyFactory.getInstance("RSA")
                .generatePublic(RSAPublicKeySpec(crt.modulus, crt.publicExponent)) as RSAPublicKey
            return AdbIdentity(privateKey, publicKey, pub.readBytes())
        }

        private fun generate(privFile: File, pubFile: File) {
            val gen = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
            val pair = gen.generateKeyPair()
            val crt = pair.private as RSAPrivateCrtKey
            val publicKey = KeyFactory.getInstance("RSA")
                .generatePublic(RSAPublicKeySpec(crt.modulus, crt.publicExponent)) as RSAPublicKey
            val b64 = Base64.getEncoder()
            privFile.writeText(
                "-----BEGIN PRIVATE KEY-----\n" +
                    b64.encodeToString(pair.private.encoded).chunked(64).joinToString("\n") +
                    "\n-----END PRIVATE KEY-----\n"
            )
            pubFile.writeText(encodeAdbPublicKey(publicKey) + " rootflasher@android\u0000")
        }

        // ---- adb ANDROID_PUBKEY encoding (mirrors adb's android_pubkey.c) ----
        private const val MODULUS_BYTES = 256
        private const val WORDS = MODULUS_BYTES / 4

        private fun encodeAdbPublicKey(key: RSAPublicKey): String {
            val n = key.modulus
            val r32 = BigInteger.ONE.shiftLeft(32)
            val n0inv = (r32 - n.mod(r32).modInverse(r32)).toLong() and 0xffffffffL
            val rr = BigInteger.ONE.shiftLeft(MODULUS_BYTES * 8 * 2).mod(n)
            val buf = ByteBuffer.allocate(3 * 4 + 2 * MODULUS_BYTES).order(ByteOrder.LITTLE_ENDIAN)
            buf.putInt(WORDS)
            buf.putInt(n0inv.toInt())
            buf.put(toLittleEndian(n, MODULUS_BYTES))
            buf.put(toLittleEndian(rr, MODULUS_BYTES))
            buf.putInt(key.publicExponent.toInt())
            return Base64.getEncoder().encodeToString(buf.array())
        }

        private fun toLittleEndian(value: BigInteger, length: Int): ByteArray {
            var be = value.toByteArray()
            if (be.size > length) be = be.copyOfRange(be.size - length, be.size)
            val le = ByteArray(length)
            for (i in be.indices) le[i] = be[be.size - 1 - i]
            return le
        }
    }
}
