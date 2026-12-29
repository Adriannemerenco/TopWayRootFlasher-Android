package org.rootflasher.transport.local

import org.rootflasher.core.FlashException
import org.rootflasher.core.Marker
import org.rootflasher.core.Shell
import org.rootflasher.core.tr
import java.util.concurrent.TimeUnit

/**
 * SELF-ROOT backend: the app runs ON the head unit and roots the device it is
 * installed on, with no second machine and no ADB. The same shared
 * [org.rootflasher.core.Flasher] drives it — only the channel changes.
 *
 * Crucial difference from host mode: on the desktop, `adb.shell` runs as the **shell**
 * user (uid 2000), which can write `/data/local/tmp`, `/sdcard`, and read the
 * shell-owned backup it pulls. Here the app runs as an ordinary **app uid**, which
 * cannot do any of that — so even the "unprivileged" head-unit operations must use the
 * root we already hold via the factory `run-as` marker. Every command and every file
 * copy therefore goes through run-as. `push`/`pull` become local copies (host and
 * device are one filesystem), made as root with a world-readable result so the app uid
 * can read back a pulled backup.
 *
 * NOTE: the exploit path (`run-as` → root) is the load-bearing assumption; it is the
 * same one host mode relies on, just driven locally.
 */
class LocalShell(private val marker: Marker) : Shell {

    override var target: String = "local"

    override fun shell(command: String, seconds: Int): String = asRoot(command, seconds)

    override fun root(command: String, marker: String, seconds: Int): String = asRoot(command, seconds)

    override fun run(arguments: List<String>, seconds: Int): String {
        val verb = arguments.getOrNull(2) ?: arguments.getOrNull(0)
        return when (verb) {
            // push (local→remote) and pull (remote→local) are both copy(src=args[3], dst=args[4]).
            "push", "pull" -> { copyAsRoot(arguments[3], arguments[4], seconds); "" }
            "reboot" -> { asRoot("svc power reboot || reboot", seconds); "" }
            else -> throw FlashException(tr("Unsupported local command: $verb", "Неподдерживаемая локальная команда: $verb"))
        }
    }

    private fun copyAsRoot(from: String, to: String, seconds: Int) {
        // chmod 666 so the app uid can read a root/shell-owned file this pulled.
        asRoot("cp " + Shell.quote(from) + " " + Shell.quote(to) + " && chmod 666 " + Shell.quote(to), seconds)
    }

    private fun asRoot(command: String, seconds: Int): String =
        exec(listOf("/system/bin/run-as", marker.marker(), "/system/bin/sh", "-c", command), seconds)

    private fun exec(command: List<String>, seconds: Int): String {
        val process = try {
            ProcessBuilder(command).redirectErrorStream(true).start()
        } catch (e: Exception) {
            throw FlashException(tr("Could not start process: ${e.message}", "Не удалось запустить процесс: ${e.message}"))
        }
        val output = process.inputStream.bufferedReader().readText()
        val finished = process.waitFor(seconds.toLong(), TimeUnit.SECONDS)
        if (!finished) {
            process.destroyForcibly()
            throw FlashException(tr("The command did not respond in time.", "Команда не ответила вовремя."))
        }
        val text = output.trim()
        if (process.exitValue() != 0)
            throw FlashException(text.ifEmpty { tr("The command failed.", "Команда завершилась с ошибкой.") })
        return text
    }
}
