package org.rootflasher.adb

import org.rootflasher.core.FlashException
import org.rootflasher.core.Shell
import java.io.File

/**
 * The core [Shell] seam over a connected [AdbConnection] — identical for USB and
 * Wi-Fi-TLS, since both end up as the same ADB stream protocol. `root` wraps a
 * command through the factory `run-as` marker exactly as the desktop app did.
 */
class AdbConnectionShell(private val conn: AdbConnection, override var target: String) : Shell {

    override fun run(arguments: List<String>, seconds: Int): String {
        val verb = arguments.getOrNull(2) ?: arguments.getOrNull(0)
        return when (verb) {
            "push" -> { conn.push(File(arguments[3]), arguments[4]); "" }
            "pull" -> { conn.pull(arguments[3], File(arguments[4])); "" }
            "reboot" -> { conn.shellV2("reboot"); "" }
            else -> throw FlashException("Unsupported ADB command: $verb")
        }
    }

    override fun shell(command: String, seconds: Int): String {
        val (output, exit) = conn.shellV2(command)
        if (exit > 0) throw FlashException(output.ifEmpty { "The ADB command failed." })
        return output
    }

    override fun root(command: String, marker: String, seconds: Int): String =
        shell("exec /system/bin/run-as " + Shell.quote(marker) + " /system/bin/sh -c " + Shell.quote(command), seconds)

    fun close() = conn.close()
}
