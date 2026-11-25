package run.jianyun.coplay.transport

data class UsbDeviceId(val vendorId: Int, val productId: Int)

class Ch341DeviceMatcher(allowedDevices: Collection<UsbDeviceId>) {
    private val allowedDevices = allowedDevices.toSet()

    fun matches(vendorId: Int, productId: Int): Boolean =
        UsbDeviceId(vendorId, productId) in allowedDevices
}
