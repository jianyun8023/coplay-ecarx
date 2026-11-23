package run.jianyun.coplay.ui.components

import androidx.annotation.DrawableRes
import run.jianyun.coplay.host.R

/** Apple's RouteGuidanceManeuverType, grouped as CoPlay's cluster outputs group it. */
@DrawableRes
internal fun maneuverIcon(type: Int, drivingSide: Int): Int = when (type) {
    1, 20 -> R.drawable.ic_maneuver_left
    2, 21 -> R.drawable.ic_maneuver_right
    47 -> R.drawable.ic_maneuver_sharp_left
    48 -> R.drawable.ic_maneuver_sharp_right
    13, 22, 49, 52 -> R.drawable.ic_maneuver_slight_left
    14, 23, 50, 53 -> R.drawable.ic_maneuver_slight_right
    4, 18, 19, 26 -> if (drivingSide == 1) R.drawable.ic_maneuver_u_turn_right else R.drawable.ic_maneuver_u_turn_left
    6, 7, in 28..46 -> R.drawable.ic_maneuver_roundabout
    10, 12, 24, 25, 27 -> R.drawable.ic_maneuver_destination
    else -> R.drawable.ic_maneuver_straight
}
