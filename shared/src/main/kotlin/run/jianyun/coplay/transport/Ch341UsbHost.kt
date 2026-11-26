package run.jianyun.coplay.transport

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.util.Log
import java.io.Closeable
import java.util.Locale
import java.util.concurrent.Executor

class Ch341UsbHost(
    context: Context,
    private val usbManager: UsbManager,
    private val matcher: Ch341DeviceMatcher,
    private val permissionAction: String = "${context.packageName}.CH341_USB_PERMISSION",
) {
    private val appContext = context.applicationContext
    sealed class PermissionRequest {
        data class AlreadyGranted(val device: UsbDevice) : PermissionRequest()
        data class Requested(val device: UsbDevice) : PermissionRequest()
    }

    sealed class PermissionResult {
        data class Granted(val device: UsbDevice) : PermissionResult()
        data class Denied(val device: UsbDevice) : PermissionResult()
    }

    sealed class OpenResult {
        data class Connected(val session: Ch341UsbSession) : OpenResult()
        data class Failed(val error: I2cTransportException) : OpenResult()
    }

    fun discover(): List<UsbDevice> =
        usbManager.deviceList.values.filter { matcher.matches(it.vendorId, it.productId) }

    fun listedDevices(): List<String> =
        usbManager.deviceList.values.map(::describe).sorted()

    @Throws(I2cTransportException::class)
    fun requestPermission(device: UsbDevice): PermissionRequest {
        requireConfiguredDevice(device)
        if (usbManager.hasPermission(device)) return PermissionRequest.AlreadyGranted(device)

        usbManager.requestPermission(device, permissionPendingIntent())
        return PermissionRequest.Requested(device)
    }

    fun parsePermissionResult(intent: Intent): PermissionResult? {
        if (intent.action != permissionAction) return null
        val device = intent.usbDevice() ?: return null
        if (!matcher.matches(device.vendorId, device.productId)) return null
        return if (intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
            PermissionResult.Granted(device)
        } else {
            PermissionResult.Denied(device)
        }
    }

    fun registerPermissionReceiver(onResult: (PermissionResult) -> Unit): Closeable {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                parsePermissionResult(intent)?.let(onResult)
            }
        }
        val filter = IntentFilter(permissionAction)
        UsbPermissionBroadcast.register(appContext, receiver, filter)
        return Closeable { appContext.unregisterReceiver(receiver) }
    }

    fun openAsync(device: UsbDevice, executor: Executor, callback: (OpenResult) -> Unit) {
        executor.execute {
            try {
                callback(OpenResult.Connected(open(device)))
            } catch (error: I2cTransportException) {
                callback(OpenResult.Failed(error))
            }
        }
    }

    private fun open(device: UsbDevice): Ch341UsbSession {
        requireConfiguredDevice(device)
        if (!usbManager.hasPermission(device)) {
            throw I2cTransportException.PermissionDenied("USB permission has not been granted")
        }
        val endpoints = findBulkEndpoints(device)
            ?: throw I2cTransportException.DeviceUnavailable("No USB interface has both bulk IN and OUT endpoints")
        val connection = usbManager.openDevice(device)
            ?: throw I2cTransportException.DeviceUnavailable("UsbManager could not open the CH341 device")

        if (!connection.claimInterface(endpoints.usbInterface, true)) {
            connection.close()
            throw I2cTransportException.DeviceUnavailable("Could not claim CH341 USB interface")
        }
        return Ch341UsbSession(connection, endpoints.usbInterface, endpoints.input, endpoints.output)
    }

    private fun requireConfiguredDevice(device: UsbDevice) {
        if (!matcher.matches(device.vendorId, device.productId)) {
            throw I2cTransportException.DeviceUnavailable("USB device is not a configured CH341 identity")
        }
    }

    private fun permissionPendingIntent(): PendingIntent {
        val intent = Intent(permissionAction).setPackage(appContext.packageName)
        return PendingIntent.getBroadcast(
            appContext,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun Intent.usbDevice(): UsbDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
    } else {
        @Suppress("DEPRECATION")
        getParcelableExtra(UsbManager.EXTRA_DEVICE)
    }

    private fun findBulkEndpoints(device: UsbDevice): BulkEndpoints? {
        for (index in 0 until device.interfaceCount) {
            val usbInterface = device.getInterface(index)
            var input: UsbEndpoint? = null
            var output: UsbEndpoint? = null
            for (endpointIndex in 0 until usbInterface.endpointCount) {
                val endpoint = usbInterface.getEndpoint(endpointIndex)
                if (endpoint.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
                when (endpoint.direction) {
                    UsbConstants.USB_DIR_IN -> input = input ?: endpoint
                    UsbConstants.USB_DIR_OUT -> output = output ?: endpoint
                }
            }
            if (input != null && output != null) return BulkEndpoints(usbInterface, input, output)
        }
        return null
    }

    private data class BulkEndpoints(
        val usbInterface: UsbInterface,
        val input: UsbEndpoint,
        val output: UsbEndpoint,
    )

    companion object {
        fun describe(device: UsbDevice): String =
            "%04x:%04x %s".format(Locale.ROOT, device.vendorId, device.productId, device.deviceName)
    }
}

class Ch341UsbSession internal constructor(
    private val connection: UsbDeviceConnection,
    private val usbInterface: UsbInterface,
    val inputEndpoint: UsbEndpoint,
    val outputEndpoint: UsbEndpoint,
) : Closeable {
    private var closed = false

    @Synchronized
    internal fun bulkWrite(data: ByteArray, timeoutMillis: Int) {
        val transferred = transfer(outputEndpoint, data, timeoutMillis, "write")
        if (transferred != data.size) {
            Log.w(TAG, "bulk write sent $transferred of ${data.size} bytes: ${data.toHexPreview()}")
            throw I2cTransportException.Protocol(
                "CH341 bulk write transferred $transferred of ${data.size} bytes",
            )
        }
    }

    @Synchronized
    internal fun bulkReadAtMost(
        maxLength: Int,
        firstPacketMillis: Int,
        quietMillis: Int,
        allowEmpty: Boolean,
    ): ByteArray {
        if (maxLength < 0) {
            throw I2cTransportException.InvalidRequest("Bulk read length must not be negative")
        }
        if (maxLength == 0) return ByteArray(0)
        if (firstPacketMillis <= 0 || quietMillis <= 0) {
            throw I2cTransportException.InvalidRequest("Bulk transfer timeout must be positive")
        }
        val data = ByteArray(maxLength)
        val packetSize = minOf(inputEndpoint.maxPacketSize.coerceAtLeast(1), MAX_USB_PACKET_BYTES)
        var offset = 0
        while (offset < maxLength) {
            val packet = ByteArray(minOf(maxLength - offset, packetSize))
            val waitMillis = if (offset == 0) firstPacketMillis else quietMillis
            val fatal = offset == 0 && !allowEmpty
            val transferred = try {
                transfer(inputEndpoint, packet, waitMillis, "read", clearHaltOnFailure = fatal)
            } catch (error: I2cTransportException.DeviceUnavailable) {
                if (offset > 0 || allowEmpty) {
                    Log.d(
                        TAG,
                        "bulk read ended early at $offset of $maxLength bytes " +
                            "(quiet-packet timeout of ${waitMillis}ms; accepted as end of answer)",
                    )
                    break
                }
                throw error
            }
            if (transferred <= 0) {
                if (offset > 0 || allowEmpty) break
                throw I2cTransportException.DeviceUnavailable("CH341 bulk read returned no data")
            }
            System.arraycopy(packet, 0, data, offset, transferred)
            offset += transferred
        }
        if (offset != maxLength) {
            Log.d(TAG, "bulk read answered $offset of $maxLength bytes (allowEmpty=$allowEmpty)")
        }
        return data.copyOf(offset)
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        connection.releaseInterface(usbInterface)
        connection.close()
    }

    private fun transfer(
        endpoint: UsbEndpoint,
        data: ByteArray,
        timeoutMillis: Int,
        operation: String,
        clearHaltOnFailure: Boolean = true,
    ): Int {
        if (closed) throw I2cTransportException.DeviceUnavailable("CH341 USB session is closed")
        if (data.isEmpty()) throw I2cTransportException.InvalidRequest("Bulk $operation data must not be empty")
        if (timeoutMillis <= 0) {
            throw I2cTransportException.InvalidRequest("Bulk transfer timeout must be positive")
        }

        val transferred = try {
            connection.bulkTransfer(endpoint, data, data.size, timeoutMillis)
        } catch (error: SecurityException) {
            throw I2cTransportException.PermissionDenied("USB permission was denied during bulk $operation")
        } catch (error: RuntimeException) {
            throw I2cTransportException.DeviceUnavailable("CH341 bulk $operation failed", error)
        }
        if (transferred < 0) {
            clearEndpointHalt(endpoint, operation)
            throw I2cTransportException.DeviceUnavailable("CH341 bulk $operation failed or timed out")
        }
        return transferred
    }

    private fun clearEndpointHalt(endpoint: UsbEndpoint, operation: String) {
        val result = try {
            connection.controlTransfer(
                UsbConstants.USB_DIR_OUT or UsbConstants.USB_TYPE_STANDARD or
                    USB_RECIP_ENDPOINT,
                USB_REQUEST_CLEAR_FEATURE,
                USB_FEATURE_ENDPOINT_HALT,
                endpoint.address,
                null,
                0,
                RECOVERY_TIMEOUT_MILLIS,
            )
        } catch (error: RuntimeException) {
            Log.w(TAG, "halt clear on endpoint ${endpoint.address} threw after failed bulk $operation", error)
            -1
        }
        Log.w(TAG, "bulk $operation failed; halt clear on endpoint ${endpoint.address} returned $result")
    }

    private fun ByteArray.toHexPreview(): String = joinToString(" ") { "%02x".format(Locale.ROOT, it) }

    private companion object {
        const val NANOS_PER_MILLI = 1_000_000L

        const val MAX_USB_PACKET_BYTES = 32

        const val TAG = "Ch341UsbHost"

        const val RECOVERY_TIMEOUT_MILLIS = 200

        const val USB_REQUEST_CLEAR_FEATURE = 0x01
        const val USB_FEATURE_ENDPOINT_HALT = 0x0000
        const val USB_RECIP_ENDPOINT = 0x02
    }
}
