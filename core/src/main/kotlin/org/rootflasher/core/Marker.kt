package org.rootflasher.core

import java.io.File

/**
 * The bundled service data: the Magisk APK's expected hash and the factory
 * `run-as` marker. Ports the `Flasher.HelperHash` / `MagiskHash` / `Marker()`
 * members of the C# app.
 *
 * [dataDir] holds `factory-run-as.bin` and `magisk.sha256` — on the desktop app
 * these sit in the `data` folder; on Android they are copied out of the APK's
 * assets into app-private storage before flashing.
 */
class Marker(private val dataDir: File) {

    /** SHA-256 of the proven factory `/system/bin/run-as`. */
    val helperHash: String get() = HELPER_HASH

    /** Expected SHA-256 of the official Magisk 30.4 APK, read from `magisk.sha256`. */
    val magiskHash: String get() = File(dataDir, "magisk.sha256").readText().trim()

    /**
     * Extract the opaque `run-as` argument from `factory-run-as.bin`, gated on the
     * file's own hash and shape so a tampered helper can never be used. This value
     * is a secret: never log it.
     */
    fun marker(): String {
        val helper = File(dataDir, "factory-run-as.bin").readBytes()
        require(Hashing.sha256(helper) == HELPER_HASH) { tr("The app's service data is corrupt.", "Служебные данные приложения повреждены.") }
        require(helper.size == 10160 && helper[3032].toInt() == 0) { tr("Invalid service data format.", "Недопустимый формат служебных данных.") }
        return String(helper, 2997, 35, Charsets.US_ASCII)
    }

    private fun require(condition: Boolean, message: () -> String) {
        if (!condition) throw FlashException(message())
    }

    companion object {
        const val HELPER_HASH = "44170d2c18f8b06c4742fc9ab53ae09bb46f983c92d944da9ecccbb4faf59090"
    }
}
