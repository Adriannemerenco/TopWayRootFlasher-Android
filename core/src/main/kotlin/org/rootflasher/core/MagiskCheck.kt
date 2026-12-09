package org.rootflasher.core

/** Confirms Magisk is actually granting root after setup — port of the C# `MagiskCheck`. */
object MagiskCheck {
    fun verify(adb: Shell): String {
        if (adb.shell("getprop sys.boot_completed") != "1")
            throw FlashException("Wait for Android to finish booting, then check again.")
        if (adb.shell("pidof magiskd || true").isBlank())
            throw FlashException("Magisk is not running yet. Finish setup in the app and reboot the unit.")
        val version = adb.shell("s=\$(command -v su) || s=/debug_ramdisk/su; \"\$s\" -v")
        if (!version.contains("MAGISKSU")) throw FlashException("The su command is not recognized as Magisk.")
        val identity = adb.shell("s=\$(command -v su) || s=/debug_ramdisk/su; timeout 60 \"\$s\" -c /system/bin/id", 70)
        if (!identity.startsWith("uid=0(root)") || !identity.contains("u:r:magisk:s0"))
            throw FlashException("Magisk hasn't granted root yet. Grant Shell access on the unit's screen and check again.")
        return version + System.lineSeparator() + identity
    }
}
