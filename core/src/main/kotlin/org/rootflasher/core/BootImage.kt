package org.rootflasher.core

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Validation of an Android boot/init_boot image header — port of `Firmware.ValidateBoot`. */
object BootImage {
    const val SIZE = 8 * 1024 * 1024

    /**
     * Accept only an 8 MiB init_boot v4 image with a plausible ramdisk.
     * Throws [FlashException] otherwise, so a stock partition image or a corrupt
     * file can never be written to the device.
     */
    fun validate(image: ByteArray) {
        val buf = ByteBuffer.wrap(image).order(ByteOrder.LITTLE_ENDIAN)
        val magicOk = image.size == SIZE &&
            image.copyOfRange(0, 8).contentEquals("ANDROID!".toByteArray(Charsets.US_ASCII)) &&
            buf.getInt(8) == 0 &&   // kernel_size must be 0 for init_boot
            buf.getInt(40) == 4     // header_version == 4
        if (!magicOk) throw FlashException(tr("Expected an 8 MiB init_boot v4 image.", "Ожидается образ init_boot v4 размером 8 МиБ."))
        val ramdisk = buf.getInt(12).toLong() and 0xffffffffL
        if (ramdisk == 0L || ramdisk > image.size - 4096L)
            throw FlashException(tr("Invalid init_boot ramdisk.", "Недопустимый ramdisk init_boot."))
    }
}
