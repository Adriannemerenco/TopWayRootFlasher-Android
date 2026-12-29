package org.rootflasher.usb

import org.rootflasher.core.tr

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import org.rootflasher.adb.AdbConnectionShell
import org.rootflasher.adb.AdbIdentity
import org.rootflasher.core.FlashException
import java.io.File
import kotlin.coroutines.resume

/**
 * Finds the head unit on USB-OTG, asks the user for USB permission, claims the ADB
 * interface, and hands back a connected [UsbAdbShell].
 *
 * NOTE: the discovery/permission wiring is standard Android USB-host code, but the
 * end-to-end path is only confirmable with a physical OTG connection to a TS105.
 */
object UsbConnector {
    private const val ACTION_PERMISSION = "org.rootflasher.USB_PERMISSION"

    fun findAdbDevice(manager: UsbManager): UsbDevice? =
        manager.deviceList.values.firstOrNull { device ->
            (0 until device.interfaceCount).any { adbInterface(device.getInterface(it)) }
        }

    private fun adbInterface(iface: UsbInterface): Boolean =
        iface.interfaceClass == ADB_CLASS &&
            iface.interfaceSubclass == ADB_SUBCLASS &&
            iface.interfaceProtocol == ADB_PROTOCOL

    suspend fun connect(context: Context, keysDir: File): AdbConnectionShell {
        val manager = context.getSystemService(Context.USB_SERVICE) as UsbManager
        val device = findAdbDevice(manager)
            ?: throw FlashException(tr("No ADB USB device found. Connect the unit via OTG and enable USB debugging.", "USB-устройство ADB не найдено. Подключите магнитолу по OTG и включите отладку по USB."))

        if (!manager.hasPermission(device)) {
            if (!requestPermission(context, manager, device))
                throw FlashException(tr("USB device permission not granted.", "Нет разрешения на USB-устройство."))
        }

        val iface = (0 until device.interfaceCount).map { device.getInterface(it) }.first(::adbInterface)
        var inEp: UsbEndpoint? = null
        var outEp: UsbEndpoint? = null
        for (e in 0 until iface.endpointCount) {
            val ep = iface.getEndpoint(e)
            if (ep.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
            if (ep.direction == UsbConstants.USB_DIR_IN) inEp = ep else outEp = ep
        }
        if (inEp == null || outEp == null) throw FlashException(tr("The ADB interface has no bulk endpoints.", "У интерфейса ADB нет bulk-эндпоинтов."))

        val connection = manager.openDevice(device) ?: throw FlashException(tr("Could not open the USB device.", "Не удалось открыть USB-устройство."))
        if (!connection.claimInterface(iface, true)) {
            connection.close()
            throw FlashException(tr("Could not claim the USB ADB interface.", "Не удалось захватить интерфейс USB ADB."))
        }
        val channel = UsbChannel(connection, inEp, outEp)
        return UsbAdb.connect(channel, AdbIdentity.load(keysDir))
    }

    const val ADB_CLASS = 0xff
    const val ADB_SUBCLASS = 0x42
    const val ADB_PROTOCOL = 0x01

    private suspend fun requestPermission(context: Context, manager: UsbManager, device: UsbDevice): Boolean =
        suspendCancellableCoroutine { cont ->
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context, intent: Intent) {
                    if (intent.action != ACTION_PERMISSION) return
                    context.unregisterReceiver(this)
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    if (cont.isActive) cont.resume(granted)
                }
            }
            ContextCompat.registerReceiver(
                context, receiver, IntentFilter(ACTION_PERMISSION), ContextCompat.RECEIVER_NOT_EXPORTED
            )
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            val pending = PendingIntent.getBroadcast(context, 0, Intent(ACTION_PERMISSION).setPackage(context.packageName), flags)
            manager.requestPermission(device, pending)
            cont.invokeOnCancellation { runCatching { context.unregisterReceiver(receiver) } }
        }
}
