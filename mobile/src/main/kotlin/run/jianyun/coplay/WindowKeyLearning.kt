// SPDX-License-Identifier: AGPL-3.0-only
package run.jianyun.coplay

/**
 * Pending in-window key-learning session state. Extracted from CoPlayActivity (C2 refactor) into its
 * own file so the Activity's key-learning concern has a named owner.
 */
internal class WindowKeyLearning(
    val role: WheelZoomSettings.Role,
    val cancelled: () -> Unit,
    val refused: (WheelZoomSettings.Role) -> Unit,
    val done: (WheelKey) -> Unit,
)
