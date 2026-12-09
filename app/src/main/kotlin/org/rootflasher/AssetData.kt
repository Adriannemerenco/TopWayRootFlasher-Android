package org.rootflasher

import android.content.Context
import java.io.File

/**
 * Extracts the bundled service files out of the APK's assets into app-private
 * storage, so the core [org.rootflasher.core.Marker] / [org.rootflasher.core.Flasher]
 * can read them as ordinary files (the desktop app's `data` folder).
 */
object AssetData {
    private val FILES = listOf("init_boot_p.img", "Magisk-v30.4.apk", "magisk.sha256", "factory-run-as.bin")

    fun ensure(context: Context): File {
        val dir = File(context.filesDir, "data")
        dir.mkdirs()
        // Stamp with the app version so assets are refreshed after an update.
        val stamp = File(dir, ".version")
        val current = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: ""
        }.getOrDefault("")
        val fresh = stamp.takeIf { it.exists() }?.readText() == current
        for (name in FILES) {
            val out = File(dir, name)
            if (!fresh || !out.exists()) {
                context.assets.open(name).use { input -> out.outputStream().use { input.copyTo(it) } }
            }
        }
        stamp.writeText(current)
        return dir
    }

    fun initBoot(dir: File) = File(dir, "init_boot_p.img").path
    fun magiskApk(dir: File) = File(dir, "Magisk-v30.4.apk").path
}
