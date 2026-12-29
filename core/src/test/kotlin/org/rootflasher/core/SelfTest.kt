package org.rootflasher.core

import java.io.File
import java.nio.file.Files
import java.util.UUID

/**
 * Offline regression checks — a port of the C# `SelfTests`. No real transport is
 * created: a [FakeShell] stands in for the head unit. Exercises the full OTA
 * extraction against a real firmware ZIP, the whole [Flasher] orchestration across
 * every failure mode, and the Magisk check.
 *
 * Usage: SelfTest <firmware.zip> <dataDir> [report.txt]
 *   dataDir must contain init_boot_p.img, Magisk-v30.4.apk, magisk.sha256, factory-run-as.bin
 */
object SelfTest {
    @JvmStatic
    fun main(args: Array<String>) {
        // Pin the locale so the English message assertions below are deterministic.
        java.util.Locale.setDefault(java.util.Locale.ENGLISH)
        val reportPath = if (args.size > 2) args[2] else "self-test.txt"
        val lines = ArrayList<String>()
        val work = Files.createTempDirectory("RootFlasherTests-" + UUID.randomUUID().toString().replace("-", "")).toFile()
        var exit = 0
        try {
            require(args.isNotEmpty()) { "Provide the reference firmware ZIP." }
            val zip = args[0]
            val dataDir = File(if (args.size > 1) args[1] else ".")
            val marker = Marker(dataDir)

            val reference = Firmware.read(zip, work) { }
            lines.add("INFO: firmware version=${reference.version} stockHash=${reference.stockHash}")
            // The desktop self-test pins one known firmware hash; here we accept any real ZIP
            // and let an EXPECT_STOCK_HASH env var assert it when a known build is used.
            System.getenv("EXPECT_STOCK_HASH")?.let {
                if (reference.stockHash != it) throw Exception("Reference did not match the known hash.")
            }
            lines.add("PASS: full OTA extraction, operation hashes, partition hash and boot header")

            try {
                BootImage.validate(ByteArray(8 * 1024 * 1024)); throw Exception("Invalid boot accepted")
            } catch (_: FlashException) {
                lines.add("PASS: invalid boot rejected")
            }

            val patched = File(dataDir, "init_boot_p.img").readBytes()
            val magiskApk = File(dataDir, "Magisk-v30.4.apk").path

            for (mode in listOf("success", "already-patched", "wrong-slot", "wrong-stock",
                    "no-root", "readback-error", "rollback-error", "bad-backup", "apk-install-error",
                    "other-build", "other-build-other-boot")) {
                val fake = FakeShell(mode, reference.stock, patched, reference.version)
                val flasher = Flasher(fake, { }, { }, marker, File(work, "backups/$mode"))
                var failed = false
                var error = ""
                try {
                    flasher.install(FlashFiles(zip, File(dataDir, "init_boot_p.img").path, magiskApk))
                } catch (e: Exception) { failed = true; error = e.message ?: "" }

                if (failed != (mode != "success" && mode != "already-patched" && mode != "other-build"))
                    throw Exception("Unexpected result: $mode: $error")
                if ((mode == "success" || mode == "other-build") && (fake.writes != 1 || !fake.current.contentEquals(patched)))
                    throw Exception("Write check failed")
                if (mode == "success" && fake.apkInstalls != 1) throw Exception("APK was not installed")
                if (mode == "already-patched" && fake.apkInstalls != 0) throw Exception("Newer manager was replaced")
                if (mode == "readback-error" && (fake.writes != 2 || !fake.current.contentEquals(reference.stock) || !error.contains("restored")))
                    throw Exception("Rollback check failed")
                if (mode == "rollback-error" && !error.contains("Do not reboot"))
                    throw Exception("Uncertain write warning missing")
                if (mode in listOf("wrong-slot", "wrong-stock", "other-build-other-boot", "no-root", "bad-backup", "already-patched", "apk-install-error") && fake.writes != 0)
                    throw Exception("Unexpected partition write: $mode")
                lines.add("PASS: $mode")
            }

            for (mode in listOf("success", "no-daemon", "unexpected-su", "denied-su", "not-booted")) {
                var failed = false
                try { MagiskCheck.verify(FakeShell(mode, reference.stock, patched, reference.version)) }
                catch (_: FlashException) { failed = true }
                if (failed != (mode != "success")) throw Exception("Incorrect Magisk confirmation: $mode")
                lines.add("PASS: Magisk check $mode")
            }

            lines.add("All checks passed. Physical device was not used.")
        } catch (error: Exception) {
            lines.add("FAIL: $error")
            exit = 1
        } finally {
            File(reportPath).writeText(lines.joinToString(System.lineSeparator()))
            try { work.deleteRecursively() } catch (_: Exception) { }
        }
        lines.forEach(::println)
        if (exit != 0) kotlin.system.exitProcess(exit)
    }
}

/** In-memory head unit — port of the C# `FakeAdb`, parameterised by firmware so any ZIP works. */
class FakeShell(
    private val mode: String,
    private val stock: ByteArray,
    private val patched: ByteArray,
    private val version: String,
) : Shell {
    override var target: String = "test-device"
    var current: ByteArray = if (mode == "already-patched") patched else stock
    var writes: Int = 0
    var apkInstalls: Int = 0
    private val remote = HashMap<String, ByteArray>()

    override fun run(arguments: List<String>, seconds: Int): String {
        when (arguments[2]) {
            "push" -> remote[arguments[4]] = File(arguments[3]).readBytes()
            "pull" -> File(arguments[4]).writeBytes(if (mode == "bad-backup") ByteArray(stock.size) else remote[arguments[3]]!!)
            else -> throw Exception("Unexpected fake command")
        }
        return ""
    }

    override fun shell(command: String, seconds: Int): String = when {
        command == "getprop ro.tw.version" -> if (mode.startsWith("other-build")) "V17.1.1_20270301.120000_OS-EN" else version
        command == "getprop ro.product.device" -> "uis7865_6h10_go"
        command == "getprop ro.boot.flash.locked" -> "0"
        command == "getprop ro.boot.slot_suffix" -> if (mode == "wrong-slot") "_x" else "_a"
        command == "getprop sys.boot_completed" -> if (mode == "not-booted") "" else "1"
        command == "pidof magiskd || true" -> if (mode == "no-daemon") "" else "488"
        command.startsWith("dumpsys package ") -> if (mode == "already-patched") "versionCode=30700" else ""
        command == "pm path com.topjohnwu.magisk" -> "package:/data/app/com.topjohnwu.magisk/base.apk"
        command.startsWith("s=\$(command -v su)") ->
            if (command.endsWith("-v")) (if (mode == "unexpected-su") "other-su" else "30.7:MAGISKSU")
            else (if (mode == "denied-su") "uid=2000(shell)" else "uid=0(root) gid=0(root) context=u:r:magisk:s0")
        command.startsWith("mktemp ") ->
            if (command.contains("magiskapk.")) "/data/local/tmp/magiskapk.TEST1234" else "/data/local/tmp/rootflasher.TEST1234"
        command.startsWith("mkdir ") || command.startsWith("rm ") -> ""
        else -> throw Exception("Unexpected fake shell: $command")
    }

    override fun root(command: String, marker: String, seconds: Int): String {
        if (command == "id -u") return if (mode == "no-root") "2000" else "0"
        if (command.startsWith("test -b ")) return "8388608"
        if (command.startsWith("blockdev --getro ")) return "0"
        if (command.startsWith("sha256sum ")) {
            val path = command.substring(10).trim('\'')
            val hash = when {
                path == "/system/bin/run-as" -> Marker.HELPER_HASH
                path.contains("/by-name/") ->
                    if (mode == "wrong-stock" || mode == "other-build-other-boot" || ((mode == "readback-error" || mode == "rollback-error") && writes == 1))
                        "0".repeat(64) else Firmware.hash(current)
                else -> Firmware.hash(remote[path]!!)
            }
            return "$hash  $path"
        }
        if (command.startsWith("cp ")) {
            val parts = command.split(' ')
            remote[parts[2]] = if (parts[1].contains("/by-name/")) stock else remote[parts[1]]!!
            return ""
        }
        if (command.startsWith("pm install -r ")) {
            apkInstalls++
            return if (mode == "apk-install-error") "Failure [INSTALL_FAILED_TEST]" else "Success"
        }
        if (command.startsWith("dd ")) {
            writes++
            if (mode == "rollback-error" && writes > 1) throw FlashException("Device disconnected")
            val source = command.split(' ')[1].substring(3)
            current = remote[source]!!
            return ""
        }
        throw Exception("Unexpected fake root command")
    }
}
