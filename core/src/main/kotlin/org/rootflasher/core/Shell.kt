package org.rootflasher.core

/** One device visible to the ADB host (host mode only). */
data class AdbDevice(val serial: String, val state: String, val description: String)

/**
 * The single seam the whole flasher is built on — a port of the C# `IAdbClient`.
 *
 * Every privileged step the [Flasher] performs goes through one of three calls:
 *  - [run]   — a raw transport command (`push` / `pull` / `connect` / `reboot` / …)
 *  - [shell] — an unprivileged shell command on the head unit
 *  - [root]  — a shell command run as root via the factory `run-as` marker
 *
 * Host mode supplies an implementation that speaks the ADB protocol to a remote
 * head unit; self-root mode supplies one that runs everything locally on the unit
 * it is installed on. The core logic never knows which it is talking to.
 *
 * Implementations are blocking; callers move them onto a background dispatcher.
 */
interface Shell {
    /** The ADB target (serial or `ip:port`) in host mode; ignored by local mode. */
    var target: String

    /** Run a raw transport command. `seconds` is a hard timeout. */
    fun run(arguments: List<String>, seconds: Int = 30): String

    /** Run an unprivileged shell command on the head unit. */
    fun shell(command: String, seconds: Int = 30): String

    /**
     * Run [command] as root. [marker] is the opaque factory `run-as` argument
     * extracted from `factory-run-as.bin`; it must never be written to a log.
     */
    fun root(command: String, marker: String, seconds: Int = 60): String

    companion object {
        /** Single-quote a string for `/system/bin/sh -c`, exactly as the C# `AdbClient.Quote`. */
        fun quote(text: String): String = "'" + text.replace("'", "'\"'\"'") + "'"
    }
}

/** Raised by every guarded failure in the core, carrying a user-facing (localized) message. */
open class FlashException(message: String) : Exception(message)

/**
 * A failed write that was automatically rolled back and re-verified. Carries a
 * user-facing message; the type (not the message text) signals the rollback
 * succeeded, so the message can be localized without changing control flow.
 */
class RestoredException(message: String) : FlashException(message)
