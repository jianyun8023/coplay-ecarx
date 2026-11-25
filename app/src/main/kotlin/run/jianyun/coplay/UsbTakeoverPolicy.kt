// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

import run.jianyun.coplay.orchestration.HostUsbRecovery

internal object UsbTakeoverPolicy {
    fun shouldTakeOver(
        savedWireless: Boolean,
        wirelessSetupPresent: Boolean,
        usbAutoTakeover: Boolean,
        defaultModeUsb: Boolean,
    ): Boolean = HostUsbRecovery.shouldTakeOver(savedWireless, wirelessSetupPresent, usbAutoTakeover, defaultModeUsb)
}
