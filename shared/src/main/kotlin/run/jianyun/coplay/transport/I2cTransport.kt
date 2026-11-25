package run.jianyun.coplay.transport

import java.io.IOException

interface I2cTransport {
    @Throws(I2cTransportException::class)
    fun transaction(address7Bit: Int, writeData: ByteArray, readLength: Int): ByteArray

}

sealed class I2cTransportException(message: String, cause: Throwable? = null) : IOException(message, cause) {
    class InvalidRequest(message: String) : I2cTransportException(message)
    class DeviceUnavailable(message: String, cause: Throwable? = null) : I2cTransportException(message, cause)
    class PermissionDenied(message: String) : I2cTransportException(message)
    class TimedOut(message: String, cause: Throwable? = null) : I2cTransportException(message, cause)
    class Nack(message: String) : I2cTransportException(message)
    class Protocol(message: String, cause: Throwable? = null) : I2cTransportException(message, cause)
}
