package org.rootflasher.core

/** Confirms Magisk is actually granting root after setup — port of the C# `MagiskCheck`. */
object MagiskCheck {
    fun verify(adb: Shell): String {
        if (adb.shell("getprop sys.boot_completed") != "1")
            throw FlashException(tr("Wait for Android to finish booting, then check again.", "Дождитесь загрузки Android и проверьте снова."))
        if (adb.shell("pidof magiskd || true").isBlank())
            throw FlashException(tr("Magisk is not running yet. Finish setup in the app and reboot the unit.", "Magisk ещё не запущен. Завершите настройку в приложении и перезагрузите магнитолу."))
        val version = adb.shell("s=\$(command -v su) || s=/debug_ramdisk/su; \"\$s\" -v")
        if (!version.contains("MAGISKSU")) throw FlashException(tr("The su command is not recognized as Magisk.", "Команда su не распознаётся как Magisk."))
        val identity = adb.shell("s=\$(command -v su) || s=/debug_ramdisk/su; timeout 60 \"\$s\" -c /system/bin/id", 70)
        if (!identity.startsWith("uid=0(root)") || !identity.contains("u:r:magisk:s0"))
            throw FlashException(tr("Magisk hasn't granted root yet. Grant Shell access on the unit's screen and check again.", "Magisk ещё не выдал root. Разрешите доступ Shell на экране магнитолы и проверьте снова."))
        return version + System.lineSeparator() + identity
    }
}
