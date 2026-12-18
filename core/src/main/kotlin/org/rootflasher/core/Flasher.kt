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
            require(File(file).exists(), "File not found: $file")
        progress(5); log("Checking image and Magisk app…")
        val patched = File(files.initBoot).readBytes()
        BootImage.validate(patched)
        val patchedHash = Firmware.hash(patched)
        require(Firmware.hashFile(files.magisk) == marker.magiskHash,
            "Select the official Magisk 30.4. The chosen APK's SHA-256 differs.")

        val work = Files.createTempDirectory("TopWayRootFlasher-" + UUID.randomUUID().toString().replace("-", "")).toFile()
        try {
            val firmware = Firmware.read(files.firmware, work, log)
            progress(25); log("Reference init_boot verified against the OTA manifest.")
            require(patchedHash != firmware.stockHash, "A stock init_boot was selected. Choose the Magisk-patched image.")
            // Any OS build is accepted when its live init_boot is byte-identical to this ZIP's
            // stock image (or already the chosen patch): that hash check below is the gate,
            // not the version string. Topway ships the same init_boot across many builds.
            val version = adb.shell("getprop ro.tw.version")
            require(OS_VERSION.matches(version), "Unrecognised OS version on the head unit: \"$version\"")
            if (version != firmware.version)
                log("Unit OS $version differs from the ZIP (${firmware.version}). " +
                    "Continuing only if the unit's init_boot is identical to the ZIP's stock image.")
            require(adb.shell("getprop ro.product.device").startsWith("uis7865"),
                "Expected a TS105 / UIS7865 head unit.")
            require(adb.shell("getprop ro.boot.flash.locked") == "0",
                "The bootloader does not report unlocked. Write stopped.")
            require(root("id -u") == "0", "Factory run-as did not grant root access.")
            require(remoteHash("/system/bin/run-as") == marker.helperHash,
                "Factory run-as differs from the verified one. Write stopped.")
            val slot = adb.shell("getprop ro.boot.slot_suffix")
            require(slot == "_a" || slot == "_b", "Could not determine the current slot.")
            val node = "/dev/block/by-name/init_boot$slot"
            require(root("test -b $node && blockdev --getsize64 $node") == "8388608",
                "Unexpected init_boot partition size.")
            val currentHash = remoteHash(node)
            require(currentHash == firmware.stockHash || currentHash == patchedHash,
                "The current init_boot differs from both the reference and the chosen patch. Write stopped.\n" +
                    "Unit: $version\nZIP: ${firmware.version}\nUnit init_boot SHA-256: $currentHash")
            log("OS $version. Current slot ${slot.substring(1).uppercase()}. Root access obtained.")

            val backup = File(backupRoot, timestamp() + "-" + UUID.randomUUID().toString().replace("-", "").substring(0, 6))
            backup.mkdirs()
            val stockPath = File(backup, "stock-init_boot$slot.img")
            val rollbackNote = "Stock init_boot, slot $slot. OS $version" + System.lineSeparator() +
                "SHA-256 ${firmware.stockHash}" + System.lineSeparator() +
                "With root you can restore this image to init_boot$slot. fastboot availability depends on the device."
            File(backup, "Restore.txt").writeText(rollbackNote)

            if (currentHash == patchedHash) {
                stockPath.writeBytes(firmware.stock)
                log("The chosen patch is already written. Saved the reference image from the OTA.")
                uploadMagisk(files.magisk)
                progress(100); return FlashResult(backup.path, slot, true)
            }

            require(root("blockdev --getro $node") == "0", "The partition is read-only.")
            val remote = adb.shell("mktemp -d /data/local/tmp/rootflasher.XXXXXXXX")
            require(Regex("""\A/data/local/tmp/rootflasher\.[A-Za-z0-9]+\z""").matches(remote),
                "Could not create a working directory on the unit.")
            var wrote = false
            var verified = false
            try {
                log("Backing up stock init_boot to the host…"); progress(35)
                root("cp $node $remote/stock.img && chown shell:shell $remote/stock.img && chmod 600 $remote/stock.img")
                adb.run(listOf("-s", adb.target, "pull", "$remote/stock.img", stockPath.path), 300)
                require(Firmware.hashFile(stockPath.path) == firmware.stockHash,
                    "The backup failed verification. Write stopped.")
                log("Backup verified. $backup"); progress(55)
                uploadMagisk(files.magisk)
                log("Transferring the patched init_boot…")
                adb.run(listOf("-s", adb.target, "push", files.initBoot, "$remote/patched.img"), 300)
                require(remoteHash("$remote/patched.img") == patchedHash, "Error transferring the patched image.")
                require(adb.shell("getprop ro.boot.slot_suffix") == slot && remoteHash(node) == firmware.stockHash,
                    "The unit's state changed. Write stopped.")
                File(backup, "operation.json").writeText(
                    operationJson(version, slot, firmware.stockHash, patchedHash, "write-started"))
                log("Writing init_boot$slot… Do not power off the unit."); progress(75); wrote = true
                root("dd if=$remote/patched.img of=$node bs=4096 conv=fsync", 120)
                verified = remoteHash(node) == patchedHash
                require(verified, "The partition hash after writing differs.")
                File(backup, "operation.json").writeText(
                    operationJson(version, slot, firmware.stockHash, patchedHash, "verified"))
                log("Write verified by read-back. Magisk 30.4 is in Download."); progress(100)
                return FlashResult(backup.path, slot, false)
            } catch (error: Exception) {
                if (!(wrote && !verified)) throw error
                log("Write error. Attempting to restore the stock image…")
                try {
                    require(remoteHash("$remote/stock.img") == firmware.stockHash, "Invalid backup for restore.")
                    root("dd if=$remote/stock.img of=$node bs=4096 conv=fsync", 120)
                    require(remoteHash(node) == firmware.stockHash, "Restore not confirmed.")
                    throw FlashException("Write cancelled. The stock init_boot was restored and verified.\n${error.message}")
                } catch (restore: Exception) {
                    if (restore.message?.startsWith("Write cancelled.") == true) throw restore
                    throw FlashException("Do not reboot or power off the unit. The partition state is unconfirmed.\nBackup: $backup\n${restore.message}")
                }
            } finally {
                if (!wrote || verified) {
                    try { adb.shell("rm -f $remote/stock.img $remote/patched.img; rmdir $remote") }
                    catch (_: Exception) { log("Temporary directory kept on the unit: $remote") }
                }
            }
        } finally {
            try { work.deleteRecursively() } catch (_: Exception) { log("Host temporary files left in $work") }
        }
    }

    private fun uploadMagisk(path: String) {
        log("Copying Magisk 30.4 to Download…")
        adb.shell("mkdir -p /sdcard/Download")
        adb.run(listOf("-s", adb.target, "push", path, "/sdcard/Download/Magisk-v30.4.apk"), 300)
        require(remoteHash("/sdcard/Download/Magisk-v30.4.apk") == marker.magiskHash, "The APK on the unit failed verification.")
        log("Installing the Magisk app…")
        val installed = adb.shell("dumpsys package com.topjohnwu.magisk | grep -m 1 versionCode || true")
        val match = Regex("""versionCode=(\d+)""").find(installed)
        val code = match?.groupValues?.get(1)?.toLongOrNull()
        if (code != null && code > 30400) {
            log("A newer Magisk app version is already installed on the unit.")
            return
        }
        val directory = adb.shell("mktemp -d /data/local/tmp/magiskapk.XXXXXXXX")
        require(Regex("""\A/data/local/tmp/magiskapk\.[A-Za-z0-9]+\z""").matches(directory),
            "Could not prepare the APK install.")
        try {
            val apk = "$directory/Magisk.apk"
            root("cp /sdcard/Download/Magisk-v30.4.apk $apk && chmod 644 $apk")
            require(remoteHash(apk) == marker.magiskHash, "The APK failed verification before install.")
            val result = root("pm install -r $apk", 120)
            require(result.split('\n').any { it.trim() == "Success" }, "Android did not confirm the Magisk install.\n$result")
            require(adb.shell("pm path com.topjohnwu.magisk").startsWith("package:"), "The Magisk app is not registered.")
            log("Magisk app installed.")
        } finally {
            try { adb.shell("rm -f $directory/Magisk.apk; rmdir $directory") }
            catch (_: Exception) { log("APK temporary directory kept on the unit.") }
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
