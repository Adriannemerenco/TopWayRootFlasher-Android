package org.rootflasher.adb

import org.rootflasher.core.tr

import org.rootflasher.core.FlashException
import org.rootflasher.core.Shell
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Host mode the way the desktop app does it: shell out to Google's real `adb`.
 *
 * On Android there is no system adb, so a native adb (AOSP, Apache-2.0) is bundled as
 * `libadb.so` and extracted to the app's native-library dir (which is executable). This
 * is a near-exact port of the C# `AdbClient`: `pair` / `connect` / `shell` / `push` /
 * `pull`, with the same [Shell] seam the core [org.rootflasher.core.Flasher] drives.
 * adb itself handles the TLS 1.3 + SPAKE2 pairing natively — no reimplementation.
 *
 * [home] is a writable dir used as HOME/TMPDIR so adb keeps its own key and server state.
 */
class AdbBinaryShell(private val adbPath: String, private val home: File) : Shell {
    override var target: String = ""

    init { home.mkdirs() }

    /** Android 11 wireless pairing (6-digit code), handled entirely by native adb. */
    fun pair(host: String, port: Int, code: String) {
        // Pass the code as an argument AND on stdin — different adb builds want one or the other.
        val (out, _) = exec(listOf("pair", "$host:$port", code), 30, stdin = "$code\n")
        if (!out.contains("Successfully paired"))
            throw FlashException(tr("Pairing failed. Check the IP:port and the 6-digit code.\n$out", "Сопряжение не удалось. Проверьте IP:port и 6-значный код.\n$out"))
    }

    /** Connect to a wireless-debugging (or `adb tcpip`) endpoint; sets [target]. */
    fun connect(host: String, port: Int) {
        val (out, _) = exec(listOf("connect", "$host:$port"), 30)
        if (!out.contains("connected to")) throw FlashException(tr("Connect failed: $out", "Подключение не удалось: $out"))
        target = "$host:$port"
    }

    fun close() {
        runCatching { if (target.isNotEmpty()) exec(listOf("disconnect", target), 10) }
        runCatching { exec(listOf("kill-server"), 10) }
    }

    override fun run(arguments: List<String>, seconds: Int): String {
        val (out, code) = exec(arguments, seconds)
        if (code != 0) throw FlashException(out.ifBlank { "adb command failed." })
        return out
    }

    override fun shell(command: String, seconds: Int): String =
        run(listOf("-s", target, "shell", "-T", command), seconds)

    override fun root(command: String, marker: String, seconds: Int): String =
        shell("exec /system/bin/run-as " + Shell.quote(marker) + " /system/bin/sh -c " + Shell.quote(command), seconds)

    private fun exec(args: List<String>, seconds: Int, stdin: String? = null): Pair<String, Int> {
        val pb = ProcessBuilder(listOf(adbPath) + args).redirectErrorStream(true)
        pb.environment()["HOME"] = home.absolutePath
        pb.environment()["TMPDIR"] = home.absolutePath
        val process = try {
            pb.start()
        } catch (e: Exception) {
            throw FlashException(tr("Could not start adb: ${e.message}", "Не удалось запустить adb: ${e.message}"))
        }
        if (stdin != null) runCatching { process.outputStream.use { it.write(stdin.toByteArray()); it.flush() } }
        val output = process.inputStream.bufferedReader().readText()
        if (!process.waitFor(seconds.toLong(), TimeUnit.SECONDS)) {
            process.destroyForcibly()
            throw FlashException(tr("adb did not respond in time.", "adb не ответил вовремя."))
        }
        return output.trim() to process.exitValue()
    }
}
