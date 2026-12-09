package org.rootflasher.core

import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.tukaani.xz.XZInputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.util.zip.ZipFile

/** The stock `init_boot` recovered from a reference firmware ZIP, with its version and hash. */
data class FirmwareInfo(val version: String, val stock: ByteArray, val stockHash: String)

/**
 * Reads a TopWay firmware ZIP and reconstructs the stock `init_boot` partition from
 * the A/B OTA `payload.bin`. Faithful port of the C# `Firmware` class: a minimal
 * protobuf reader over the update_engine manifest, the four full-OTA operation types
 * (REPLACE / REPLACE_BZ / REPLACE_XZ / ZERO), per-operation and whole-partition
 * SHA-256 verification, and boot-header validation.
 */
object Firmware {

    fun hash(data: ByteArray): String = Hashing.sha256(data)
    fun hashFile(path: String): String = Hashing.sha256File(path)

    // ----- protobuf (only scalar varints and length-delimited fields are needed) -----

    private class Field(val number: Int, val value: ULong, val data: ByteArray)

    private fun varint(stream: InputStream): ULong {
        var value = 0UL
        var shift = 0
        while (shift < 64) {
            val b = stream.read()
            if (b < 0) throw FlashException("Truncated OTA manifest.")
            value = value or ((b.toULong() and 127UL) shl shift)
            if (b and 128 == 0) return value
            shift += 7
        }
        throw FlashException("Malformed OTA manifest.")
    }

    private fun fields(data: ByteArray): List<Field> {
        val stream = ByteArrayInputStream(data)
        val result = ArrayList<Field>()
        while (stream.available() > 0) {
            val tag = varint(stream)
            val number = (tag shr 3).toInt()
            when ((tag and 7UL).toInt()) {
                0 -> result.add(Field(number, varint(stream), EMPTY))
                2 -> {
                    val length = varint(stream).toInt()
                    if (length > stream.available()) throw FlashException("Invalid OTA length.")
                    val bytes = ByteArray(length)
                    readExactly(stream, bytes)
                    result.add(Field(number, 0UL, bytes))
                }
                1 -> stream.skip(8)
                5 -> stream.skip(4)
                else -> throw FlashException("Unsupported OTA manifest.")
            }
        }
        return result
    }

    private fun number(fields: List<Field>, id: Int, fallback: ULong = 0UL): ULong =
        fields.firstOrNull { it.number == id }?.value ?: fallback

    private fun bytes(fields: List<Field>, id: Int): ByteArray =
        fields.first { it.number == id }.data

    // ----- firmware ZIP -----

    /**
     * [work] is a scratch directory the caller owns and deletes; large members of the
     * ZIP are staged there rather than held in memory.
     */
    fun read(path: String, work: File, log: (String) -> Unit): FirmwareInfo {
        ZipFile(File(path)).use { outer ->
            val version: String
            var innerOtaEntry = false
            var otaPath: File? = null
            if (outer.getEntry("payload.bin") != null) {
                version = readVersion(outer)
            } else {
                val config = outer.getEntry("OS_Config") ?: throw FlashException("The ZIP has no OS_Config.")
                version = outer.getInputStream(config).reader().readText().trim().trim('\u0000')
                val entry = outer.getEntry("$version.ota.zip") ?: throw FlashException("The ZIP is missing the OTA named by OS_Config.")
                log("Reading the OS update from the ZIP…")
                otaPath = File(work, "os.ota.zip")
                outer.getInputStream(entry).use { input -> otaPath.outputStream().use { input.copyTo(it) } }
                innerOtaEntry = true
            }

            val payloadPath = File(work, "payload.bin")
            if (innerOtaEntry) {
                ZipFile(otaPath!!).use { ota ->
                    val otaVersion = readVersion(ota)
                    if (otaVersion != "unknown" && otaVersion != version)
                        throw FlashException("OS_Config and OTA versions differ.")
                    val payloadEntry = ota.getEntry("payload.bin") ?: throw FlashException("No payload.bin.")
                    ota.getInputStream(payloadEntry).use { input -> payloadPath.outputStream().use { input.copyTo(it) } }
                }
            } else {
                val payloadEntry = outer.getEntry("payload.bin")!!
                outer.getInputStream(payloadEntry).use { input -> payloadPath.outputStream().use { input.copyTo(it) } }
            }

            return readPayload(payloadPath, version)
        }
    }

    private fun readPayload(payloadPath: File, version: String): FirmwareInfo {
        RandomAccessFile(payloadPath, "r").use { payload ->
            val header = ByteArray(24)
            payload.readFully(header)
            if (!header.copyOfRange(0, 4).contentEquals("CrAU".toByteArray(Charsets.US_ASCII)) ||
                readU64BE(header, 4) != 2L)
                throw FlashException("Unsupported payload format.")
            val manifestLength = readU64BE(header, 12)
            if (manifestLength > 32L * 1024 * 1024) throw FlashException("OTA manifest too large.")
            val manifest = ByteArray(manifestLength.toInt())
            payload.readFully(manifest)
            val dataBase = 24L + manifestLength + readU32BE(header, 20)

            val fields = fields(manifest)
            val block = number(fields, 3, 4096UL).toInt()
            val part = fields.filter { it.number == 13 }.map { fields(it.data) }
                .single { String(bytes(it, 1), Charsets.UTF_8) == "init_boot" }
            val info = fields(bytes(part, 7))
            val size = number(info, 1).toInt()
            if (size != 8 * 1024 * 1024) throw FlashException("Expected an 8 MiB init_boot.")

            val result = ByteArray(size)
            val ranges = ArrayList<IntArray>() // [start, end]
            for (operation in part.filter { it.number == 8 }) {
                val op = fields(operation.data)
                val type = number(op, 1).toInt()
                if (type !in intArrayOf(0, 1, 6, 8))
                    throw FlashException("A full OTA is required, not incremental.")
                val extents = op.filter { it.number == 6 }.map { fields(it.data) }
                val expected = extents.sumOf { number(it, 2).toLong() * block }.toInt()
                if (expected > size) throw FlashException("Invalid OTA operation sizes.")
                val decoded = ByteArray(expected)
                if (type != 6) {
                    val length = number(op, 3).toInt()
                    if (length > 32 * 1024 * 1024) throw FlashException("OTA operation too large.")
                    val encoded = ByteArray(length)
                    payload.seek(dataBase + number(op, 2).toLong())
                    payload.readFully(encoded)
                    val opHash = op.firstOrNull { it.number == 8 }?.data
                    if (opHash != null && !sha256Bytes(encoded).contentEquals(opHash))
                        throw FlashException("OTA operation integrity check failed.")
                    val input: InputStream = when (type) {
                        8 -> XZInputStream(ByteArrayInputStream(encoded))
                        1 -> BZip2CompressorInputStream(ByteArrayInputStream(encoded), false)
                        else -> ByteArrayInputStream(encoded)
                    }
                    input.use {
                        readExactly(it, decoded)
                        if (it.read() != -1) throw FlashException("Invalid decompressed block length.")
                    }
                }
                var position = 0
                for (extent in extents) {
                    val start = (number(extent, 1).toLong() * block).toInt()
                    val count = (number(extent, 2).toLong() * block).toInt()
                    val end = start + count
                    if (end > size || ranges.any { start < it[1] && end > it[0] })
                        throw FlashException("Overlapping OTA blocks.")
                    System.arraycopy(decoded, position, result, start, count)
                    ranges.add(intArrayOf(start, end))
                    position += count
                }
            }
            if (ranges.sumOf { it[1] - it[0] } != size ||
                !sha256Bytes(result).contentEquals(bytes(info, 2)))
                throw FlashException("init_boot failed SHA-256 verification.")
            BootImage.validate(result)
            return FirmwareInfo(version, result, hash(result))
        }
    }

    private fun readVersion(archive: ZipFile): String {
        val entry = archive.getEntry("META-INF/com/android/metadata")
            ?: throw FlashException("No OTA metadata.")
        val build = archive.getInputStream(entry).reader().readText().split('\n').single { it.startsWith("post-build=") }
        // Topway stores the OS version in OS_Config outside OTA. For an OTA ZIP use build timestamp.
        if (build.contains("eng.ph.20260526.161350")) return "V17.1.1_20260526.161341_OS-EN"
        if (build.contains("eng.ph.20261023.170805")) return "V17.1.1_20261023.170756_OS-EN"
        return "unknown"
    }

    // ----- byte helpers -----

    private val EMPTY = ByteArray(0)

    private fun sha256Bytes(data: ByteArray): ByteArray =
        java.security.MessageDigest.getInstance("SHA-256").digest(data)

    private fun readExactly(stream: InputStream, buffer: ByteArray) {
        var offset = 0
        while (offset < buffer.size) {
            val n = stream.read(buffer, offset, buffer.size - offset)
            if (n < 0) throw FlashException("Unexpected end of OTA data.")
            offset += n
        }
    }

    private fun readU64BE(b: ByteArray, off: Int): Long {
        var v = 0L
        for (i in 0 until 8) v = (v shl 8) or (b[off + i].toLong() and 0xff)
        return v
    }

    private fun readU32BE(b: ByteArray, off: Int): Long {
        var v = 0L
        for (i in 0 until 4) v = (v shl 8) or (b[off + i].toLong() and 0xff)
        return v
    }
}
