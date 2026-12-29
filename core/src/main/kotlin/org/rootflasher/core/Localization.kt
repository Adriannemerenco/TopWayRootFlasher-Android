package org.rootflasher.core

import java.util.Locale

/**
 * Minimal localization. Every user-facing string ships as English and Russian
 * side by side, and the device's current language decides which is shown; the
 * app follows the system language. Used across the core, the ADB/USB/Wi-Fi
 * transports and the Compose UI, so one mechanism covers the whole app
 * (including this pure-JVM core module, which cannot use Android resources).
 *
 * Only text a person reads is wrapped — never shell commands, getprop keys,
 * paths, hashes or other functional strings.
 */
fun tr(en: String, ru: String): String =
    if (Locale.getDefault().language == "ru") ru else en
