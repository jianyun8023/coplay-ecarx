// SPDX-License-Identifier: AGPL-3.0-only OR LicenseRef-CoPlay-Commercial
package run.jianyun.coplay

internal class WindowKeyLearning(
    val role: WheelZoomSettings.Role,
    val cancelled: () -> Unit,
    val refused: (WheelZoomSettings.Role) -> Unit,
    val done: (WheelKey) -> Unit,
)
