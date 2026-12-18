package org.rootflasher

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.rootflasher.core.FlashException
import org.rootflasher.core.FlashFiles
import org.rootflasher.core.Flasher
import org.rootflasher.core.MagiskCheck
import org.rootflasher.core.Marker
import org.rootflasher.core.Shell
import org.rootflasher.adb.AdbBinaryShell
import org.rootflasher.adb.AdbConnectionShell
import org.rootflasher.adb.AdbIdentity
import org.rootflasher.transport.local.LocalShell
import org.rootflasher.usb.UsbConnector
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class Mode { HOST, LOCAL }

data class UiState(
    val mode: Mode? = null,
    val step: Int = 0,
    val firmwarePath: String? = null,
    val firmwareName: String = "",
    val address: String = "",
    val connected: Boolean = false,
    val identity: String = "Connection not verified",
    val status: String = "Connect the head unit to begin.",
    val log: List<String> = emptyList(),
    val progress: Int = 0,
    val busy: Boolean = false,
    val rebootAllowed: Boolean = false,
    val awaitingSetup: Boolean = false,
    val setupResult: String = "Waiting for Magisk setup",
    val error: String? = null,
    val pairAddress: String = "",
    val pairCode: String = "",
    val paired: Boolean = false,
)

class FlasherViewModel(app: Application) : AndroidViewModel(app) {

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val dataDir: File by lazy { AssetData.ensure(getApplication()) }
    private val marker: Marker by lazy { Marker(dataDir) }
    private val keyDir: File by lazy { File(getApplication<Application>().filesDir, "adb").also { it.mkdirs() } }
    private val identity: AdbIdentity by lazy { AdbIdentity.load(keyDir) }
    // Internal storage: in self-root mode the backup is written by root and read back by
    // the app uid, which is reliable on a real filesystem but flaky on external (FUSE) paths.
    private val backupRoot: File by lazy {
        File(getApplication<Application>().filesDir, "Backups").also { it.mkdirs() }
    }

    /** Built lazily on connect; one per selected mode. */
    private var adb: Shell? = null

    private fun update(block: UiState.() -> UiState) { _state.value = _state.value.block() }
    private fun log(line: String) {
        // Never let the run-as marker reach the log (parity with the desktop app).
        val safe = runCatching { line.replace(marker.marker(), "[service argument]") }.getOrDefault(line)
        val stamped = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date()) + "  " + safe
        update { copy(log = log + stamped) }
    }

    fun chooseMode(mode: Mode) = update { copy(mode = mode, step = 1, connected = false, identity = "Connection not verified") }
    fun goStep(step: Int) = update { copy(step = step) }

    /** True while there is somewhere to go back to in-app (so the system Back shouldn't exit). */
    fun canGoBack(): Boolean = _state.value.mode != null

    /** Step back through the wizard; from step 1 return to the mode picker. No-op while busy. */
    fun goBack() {
        if (_state.value.busy) return
        val s = _state.value
        if (s.step > 1) {
            update { copy(step = s.step - 1, error = null) }
        } else {
            closeAdb()
            update { copy(mode = null, step = 0, connected = false, error = null, identity = "Connection not verified") }
        }
    }

    private fun closeAdb() {
        (adb as? AdbConnectionShell)?.close()
        (adb as? AdbBinaryShell)?.close()
        adb = null
    }

    /** Bundled native adb (libadb.so in the native-lib dir), with a private HOME for its key/server. */
    private fun adbBinary(): AdbBinaryShell {
        val nativeDir = getApplication<Application>().applicationInfo.nativeLibraryDir
        val home = File(getApplication<Application>().filesDir, "adbhome")
        return AdbBinaryShell("$nativeDir/libadb.so", home)
    }
    fun setAddress(value: String) = update { copy(address = value, connected = false) }
    fun setPairAddress(value: String) = update { copy(pairAddress = value) }
    fun setPairCode(value: String) = update { copy(pairCode = value) }

    /** One-time Android-11 wireless pairing (6-digit code), so the TLS connect is trusted. */
    fun pair() = guarded {
        val (host, port) = parseEndpoint(_state.value.pairAddress)
        val code = _state.value.pairCode.trim()
        if (!Regex("""\d{6}""").matches(code)) throw FlashException("Enter the 6-digit pairing code from the head unit.")
        withContext(Dispatchers.IO) { adbBinary().pair(host, port, code) }
        update { copy(paired = true, pairCode = "", status = "Paired. Now enter the wireless-debugging IP:port and connect.") }
        log("Wireless debugging paired with $host:$port.")
    }

    fun pickFirmware(uri: Uri) {
        viewModelScope.launch {
            update { copy(busy = true) }
            try {
                val path = withContext(Dispatchers.IO) { resolveToFile(uri) }
                update { copy(firmwarePath = path, firmwareName = File(path).name, busy = false) }
            } catch (e: Exception) {
                update { copy(busy = false, error = "Could not open the file: ${e.message}") }
            }
        }
    }

    /** Copy a content:// firmware into cache so the core can open it with random access. */
    private fun resolveToFile(uri: Uri): String {
        if (uri.scheme == "file") return uri.path!!
        val dest = File(getApplication<Application>().cacheDir, "firmware.zip")
        getApplication<Application>().contentResolver.openInputStream(uri)!!.use { input ->
            dest.outputStream().use { input.copyTo(it) }
        }
        return dest.path
    }

    fun checkConnection() = guarded {
        when (_state.value.mode) {
            Mode.LOCAL -> {
                val shell = LocalShell(marker).also { adb = it }
                verifyIdentity(shell)
            }
            Mode.HOST -> {
                val (host, port) = parseEndpoint(_state.value.address)
                val shell = adbBinary()
                withContext(Dispatchers.IO) { shell.connect(host, port) }
                adb = shell
                verifyIdentity(shell)
            }
            null -> throw FlashException("Choose a mode first.")
        }
    }

    fun connectUsb() = guarded {
        if (_state.value.mode != Mode.HOST) throw FlashException("USB is available only in host mode.")
        val shell = withContext(Dispatchers.IO) {
            UsbConnector.connect(getApplication(), File(getApplication<Application>().filesDir, "adb"))
        }
        adb = shell
        verifyIdentity(shell)
    }

    private suspend fun verifyIdentity(shell: Shell) {
        val model = withContext(Dispatchers.IO) { shell.shell("getprop ro.product.device") }
        val version = withContext(Dispatchers.IO) { shell.shell("getprop ro.tw.version") }
        if (!model.startsWith("uis7865") || !version.startsWith("V17.1.1_"))
            throw FlashException("This device is not recognized as a TS105 / UIS7865.")
        update {
            copy(
                connected = true,
                identity = "Connected: $model\n$version",
                status = "Head unit connected.",
                step = if (awaitingSetup) 4 else 3,
            )
        }
        log("Connection verified. OS $version")
    }

    fun install() = guarded {
        val st = _state.value
        val shell = adb ?: throw FlashException("Check the connection first.")
        val firmware = st.firmwarePath ?: throw FlashException("Choose the firmware in step 1 first.")
        if (!st.connected) throw FlashException("Check the connection first.")
        update { copy(rebootAllowed = false, progress = 0, status = "Installing…", setupResult = "Waiting for Magisk setup") }
        val flasher = Flasher(
            adb = shell,
            log = ::log,
            progress = { v -> update { copy(progress = v) } },
            marker = marker,
            backupRoot = backupRoot,
        )
        val result = withContext(Dispatchers.IO) {
            flasher.install(FlashFiles(firmware, AssetData.initBoot(dataDir), AssetData.magiskApk(dataDir)))
        }
        update {
            copy(
                rebootAllowed = true,
                awaitingSetup = true,
                status = if (result.alreadyPatched) "The chosen image is already installed." else "Write verified. You can reboot the unit.",
                step = 4,
            )
        }
    }

    fun reboot() = guarded {
        val shell = adb ?: throw FlashException("Not connected to the head unit.")
        if (!_state.value.rebootAllowed) throw FlashException("Reboot is available after a confirmed write.")
        withContext(Dispatchers.IO) { shell.run(listOf("-s", shell.target, "reboot")) }
        update { copy(rebootAllowed = false, connected = false, step = 2, identity = "Reconnect after it boots.") }
    }

    fun verifyRoot() = guarded {
        val shell = adb ?: throw FlashException("Connect to the unit first.")
        update { copy(setupResult = "Checking Magisk…") }
        try {
            val result = withContext(Dispatchers.IO) { MagiskCheck.verify(shell) }
            log(result)
            update { copy(setupResult = "✓ Root confirmed", status = "Root confirmed.", awaitingSetup = false) }
        } catch (e: Exception) {
            update { copy(setupResult = "Check incomplete") }
            throw e
        }
    }

    fun openMagisk() = guarded {
        val shell = adb ?: throw FlashException("Connect to the unit first.")
        withContext(Dispatchers.IO) { shell.shell("am start -n com.topjohnwu.magisk/.ui.MainActivity") }
    }

    fun dismissError() = update { copy(error = null) }

    // ----- helpers -----

    private fun parseEndpoint(text: String): Pair<String, Int> {
        val parts = text.trim().split(":")
        val port = parts.getOrNull(1)?.toIntOrNull()
        if (parts.size != 2 || port == null || port !in 1..65535)
            throw FlashException("Enter an IPv4 address and port, e.g. 192.168.1.160:41313.")
        return parts[0] to port
    }

    private fun guarded(block: suspend () -> Unit) {
        if (_state.value.busy) return
        viewModelScope.launch {
            update { copy(busy = true, error = null) }
            try {
                block()
            } catch (e: Exception) {
                log(e.message ?: "Error")
                update { copy(status = "Operation stopped. See the log for details.", error = e.message ?: "Error") }
            } finally {
                update { copy(busy = false) }
            }
        }
    }
}
