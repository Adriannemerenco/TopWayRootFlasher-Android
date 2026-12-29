package org.rootflasher.core

import java.io.File
import java.nio.file.Files
import java.util.UUID

/** The three files the install consumes. */
data class FlashFiles(val firmware: String, val initBoot: String, val magisk: String)

/** Outcome of a successful install. */
data class FlashResult(val backupDirectory: String, val slot: String, val alreadyPatched: Boolean)

/**
 * The whole root install, ported line-for-line from the C# `Flasher`.
 *
 * Safety invariants preserved verbatim:
 *  - every file and partition is SHA-256 verified before and after it is touched;
 *  - the stock `init_boot` is pulled to the host and hash-checked *before* any write;
 *  - the write is confirmed by reading the partition back;
 *  - a failed write between "started" and "verified" triggers an automatic restore
 *    of the verified stock image, and only then surfaces the error;
 *  - if even the restore cannot be confirmed, the caller is told not to reboot.
 *
 * [marker] supplies the `run-as` secret and the Magisk hash; [backupRoot] is a
 * caller-owned directory where host-side backups are written.
 */
class Flasher(
    private val adb: Shell,
    private val log: (String) -> Unit,
    private val progress: (Int) -> Unit,
    private val marker: Marker,
    private val backupRoot: File,
) {
    private fun require(condition: Boolean, message: String) {
        if (!condition) throw FlashException(message)
    }

    private fun root(command: String, seconds: Int = 60): String = adb.root(command, marker.marker(), seconds)

    private fun remoteHash(path: String): String =
        root("sha256sum " + Shell.quote(path)).split(' ').filter { it.isNotEmpty() }[0]

    fun install(files: FlashFiles): FlashResult {
        for (file in listOf(files.firmware, files.initBoot, files.magisk))
            require(File(file).exists(), tr("File not found: $file", "Файл не найден: $file"))
        progress(5); log(tr("Checking image and Magisk app…", "Проверка образа и приложения Magisk…"))
        val patched = File(files.initBoot).readBytes()
        BootImage.validate(patched)
        val patchedHash = Firmware.hash(patched)
        require(Firmware.hashFile(files.magisk) == marker.magiskHash,
            tr("Select the official Magisk 30.4. The chosen APK's SHA-256 differs.", "Выберите официальный Magisk 30.4. SHA-256 выбранного APK не совпадает."))

        val work = Files.createTempDirectory("TopWayRootFlasher-" + UUID.randomUUID().toString().replace("-", "")).toFile()
        try {
            val firmware = Firmware.read(files.firmware, work, log)
            progress(25); log(tr("Reference init_boot verified against the OTA manifest.", "Эталонный init_boot проверен по манифесту OTA."))
            require(patchedHash != firmware.stockHash, tr("A stock init_boot was selected. Choose the Magisk-patched image.", "Выбран штатный init_boot. Выберите образ с патчем Magisk."))
            // Any OS build is accepted when its live init_boot is byte-identical to this ZIP's
            // stock image (or already the chosen patch): that hash check below is the gate,
            // not the version string. Topway ships the same init_boot across many builds.
            val version = adb.shell("getprop ro.tw.version")
            require(OS_VERSION.matches(version), tr("Unrecognised OS version on the head unit: \"$version\"", "Нераспознанная версия ОС на магнитоле: \"$version\""))
            if (version != firmware.version)
                log(tr("Unit OS $version differs from the ZIP (${firmware.version}). ", "ОС магнитолы $version отличается от ZIP (${firmware.version}). ") +
                    tr("Continuing only if the unit's init_boot is identical to the ZIP's stock image.", "Продолжаю только если init_boot магнитолы идентичен штатному образу из ZIP."))
            require(adb.shell("getprop ro.product.device").startsWith("uis7865"),
                tr("Expected a TS105 / UIS7865 head unit.", "Ожидается магнитола TS105 / UIS7865."))
            require(adb.shell("getprop ro.boot.flash.locked") == "0",
                tr("The bootloader does not report unlocked. Write stopped.", "Загрузчик не сообщает о разблокировке. Запись остановлена."))
            require(root("id -u") == "0", tr("Factory run-as did not grant root access.", "Заводской run-as не дал root-доступ."))
            require(remoteHash("/system/bin/run-as") == marker.helperHash,
                tr("Factory run-as differs from the verified one. Write stopped.", "Заводской run-as отличается от проверенного. Запись остановлена."))
            val slot = adb.shell("getprop ro.boot.slot_suffix")
            require(slot == "_a" || slot == "_b", tr("Could not determine the current slot.", "Не удалось определить текущий слот."))
            val node = "/dev/block/by-name/init_boot$slot"
            require(root("test -b $node && blockdev --getsize64 $node") == "8388608",
                tr("Unexpected init_boot partition size.", "Неожиданный размер раздела init_boot."))
            val currentHash = remoteHash(node)
            require(currentHash == firmware.stockHash || currentHash == patchedHash,
                tr("The current init_boot differs from both the reference and the chosen patch. Write stopped.\n", "Текущий init_boot отличается и от эталона, и от выбранного патча. Запись остановлена.\n") +
                    "Unit: $version\nZIP: ${firmware.version}\nUnit init_boot SHA-256: $currentHash")
            log(tr("OS $version. Current slot ${slot.substring(1).uppercase()}. Root access obtained.", "ОС $version. Текущий слот ${slot.substring(1).uppercase()}. Root-доступ получен."))

            val backup = File(backupRoot, timestamp() + "-" + UUID.randomUUID().toString().replace("-", "").substring(0, 6))
            backup.mkdirs()
            val stockPath = File(backup, "stock-init_boot$slot.img")
            val rollbackNote = tr("Stock init_boot, slot $slot. OS $version", "Штатный init_boot, слот $slot. ОС $version") + System.lineSeparator() +
                "SHA-256 ${firmware.stockHash}" + System.lineSeparator() +
                tr("With root you can restore this image to init_boot$slot. fastboot availability depends on the device.", "С root можно восстановить этот образ в init_boot$slot. Доступность fastboot зависит от устройства.")
            File(backup, "Restore.txt").writeText(rollbackNote)

            if (currentHash == patchedHash) {
                stockPath.writeBytes(firmware.stock)
                log(tr("The chosen patch is already written. Saved the reference image from the OTA.", "Выбранный патч уже записан. Эталонный образ сохранён из OTA."))
                uploadMagisk(files.magisk)
                progress(100); return FlashResult(backup.path, slot, true)
            }

            require(root("blockdev --getro $node") == "0", tr("The partition is read-only.", "Раздел доступен только для чтения."))
            val remote = adb.shell("mktemp -d /data/local/tmp/rootflasher.XXXXXXXX")
            require(Regex("""\A/data/local/tmp/rootflasher\.[A-Za-z0-9]+\z""").matches(remote),
                tr("Could not create a working directory on the unit.", "Не удалось создать рабочую папку на магнитоле."))
            var wrote = false
            var verified = false
            try {
                log(tr("Backing up stock init_boot to the host…", "Резервное копирование штатного init_boot…")); progress(35)
                root("cp $node $remote/stock.img && chown shell:shell $remote/stock.img && chmod 600 $remote/stock.img")
                adb.run(listOf("-s", adb.target, "pull", "$remote/stock.img", stockPath.path), 300)
                require(Firmware.hashFile(stockPath.path) == firmware.stockHash,
                    tr("The backup failed verification. Write stopped.", "Резервная копия не прошла проверку. Запись остановлена."))
                log(tr("Backup verified. $backup", "Резервная копия проверена. $backup")); progress(55)
                uploadMagisk(files.magisk)
                log(tr("Transferring the patched init_boot…", "Передача init_boot с патчем…"))
                adb.run(listOf("-s", adb.target, "push", files.initBoot, "$remote/patched.img"), 300)
                require(remoteHash("$remote/patched.img") == patchedHash, tr("Error transferring the patched image.", "Ошибка передачи образа с патчем."))
                require(adb.shell("getprop ro.boot.slot_suffix") == slot && remoteHash(node) == firmware.stockHash,
                    tr("The unit's state changed. Write stopped.", "Состояние магнитолы изменилось. Запись остановлена."))
                File(backup, "operation.json").writeText(
                    operationJson(version, slot, firmware.stockHash, patchedHash, "write-started"))
                log(tr("Writing init_boot$slot… Do not power off the unit.", "Запись init_boot$slot… Не выключайте магнитолу.")); progress(75); wrote = true
                root("dd if=$remote/patched.img of=$node bs=4096 conv=fsync", 120)
                verified = remoteHash(node) == patchedHash
                require(verified, tr("The partition hash after writing differs.", "Хеш раздела после записи не совпадает."))
                File(backup, "operation.json").writeText(
                    operationJson(version, slot, firmware.stockHash, patchedHash, "verified"))
                log(tr("Write verified by read-back. Magisk 30.4 is in Download.", "Запись подтверждена обратным чтением. Magisk 30.4 — в папке Download.")); progress(100)
                return FlashResult(backup.path, slot, false)
            } catch (error: Exception) {
                if (!(wrote && !verified)) throw error
                log(tr("Write error. Attempting to restore the stock image…", "Ошибка записи. Попытка восстановить штатный образ…"))
                try {
                    require(remoteHash("$remote/stock.img") == firmware.stockHash, tr("Invalid backup for restore.", "Недействительная резервная копия для восстановления."))
                    root("dd if=$remote/stock.img of=$node bs=4096 conv=fsync", 120)
                    require(remoteHash(node) == firmware.stockHash, tr("Restore not confirmed.", "Восстановление не подтверждено."))
                    throw RestoredException(tr("Write cancelled. The stock init_boot was restored and verified.", "Запись отменена. Штатный init_boot восстановлен и проверен.") + "\n${error.message}")
                } catch (restore: Exception) {
                    if (restore is RestoredException) throw restore
                    throw FlashException(tr("Do not reboot or power off the unit. The partition state is unconfirmed.", "Не перезагружайте и не выключайте магнитолу. Состояние раздела не подтверждено.") + "\nBackup: $backup\n${restore.message}")
                }
            } finally {
                if (!wrote || verified) {
                    try { adb.shell("rm -f $remote/stock.img $remote/patched.img; rmdir $remote") }
                    catch (_: Exception) { log(tr("Temporary directory kept on the unit: $remote", "Временная папка оставлена на магнитоле: $remote")) }
                }
            }
        } finally {
            try { work.deleteRecursively() } catch (_: Exception) { log(tr("Host temporary files left in $work", "Временные файлы оставлены в $work")) }
        }
    }

    private fun uploadMagisk(path: String) {
        log(tr("Copying Magisk 30.4 to Download…", "Копирование Magisk 30.4 в Download…"))
        adb.shell("mkdir -p /sdcard/Download")
        adb.run(listOf("-s", adb.target, "push", path, "/sdcard/Download/Magisk-v30.4.apk"), 300)
        require(remoteHash("/sdcard/Download/Magisk-v30.4.apk") == marker.magiskHash, tr("The APK on the unit failed verification.", "APK на магнитоле не прошёл проверку."))
        log(tr("Installing the Magisk app…", "Установка приложения Magisk…"))
        val installed = adb.shell("dumpsys package com.topjohnwu.magisk | grep -m 1 versionCode || true")
        val match = Regex("""versionCode=(\d+)""").find(installed)
        val code = match?.groupValues?.get(1)?.toLongOrNull()
        if (code != null && code > 30400) {
            log(tr("A newer Magisk app version is already installed on the unit.", "На магнитоле уже установлена более новая версия Magisk."))
            return
        }
        val directory = adb.shell("mktemp -d /data/local/tmp/magiskapk.XXXXXXXX")
        require(Regex("""\A/data/local/tmp/magiskapk\.[A-Za-z0-9]+\z""").matches(directory),
            tr("Could not prepare the APK install.", "Не удалось подготовить установку APK."))
        try {
            val apk = "$directory/Magisk.apk"
            root("cp /sdcard/Download/Magisk-v30.4.apk $apk && chmod 644 $apk")
            require(remoteHash(apk) == marker.magiskHash, tr("The APK failed verification before install.", "APK не прошёл проверку перед установкой."))
            val result = root("pm install -r $apk", 120)
            require(result.split('\n').any { it.trim() == "Success" }, tr("Android did not confirm the Magisk install.\n$result", "Android не подтвердил установку Magisk.\n$result"))
            require(adb.shell("pm path com.topjohnwu.magisk").startsWith("package:"), tr("The Magisk app is not registered.", "Приложение Magisk не зарегистрировано."))
            log(tr("Magisk app installed.", "Приложение Magisk установлено."))
        } finally {
            try { adb.shell("rm -f $directory/Magisk.apk; rmdir $directory") }
            catch (_: Exception) { log(tr("APK temporary directory kept on the unit.", "Временная папка APK оставлена на магнитоле.")) }
        }
    }

    private companion object {
        val OS_VERSION = Regex("""V[0-9.]+_[0-9]{8}\.[0-9]{6}_OS-[A-Za-z0-9_-]+""")
    }

    private fun operationJson(version: String, slot: String, stockHash: String, patchedHash: String, status: String): String =
        """
        {
          "version": "$version",
          "slot": "$slot",
          "stockHash": "$stockHash",
          "patchedHash": "$patchedHash",
          "status": "$status"
        }
        """.trimIndent()

    // Date.now()/Random are forbidden in some sandboxes; System.currentTimeMillis is fine here.
    private fun timestamp(): String {
        val fmt = java.text.SimpleDateFormat("yyyyMMdd-HHmmss")
        return fmt.format(java.util.Date())
    }
}
