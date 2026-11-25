@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package run.jianyun.coplay.hud

internal object KotlinEcarxArrowCode {

    fun amapToEcarx(iconId: Int, aroundNum: Int = 0): Int =
        kotlinAmapToEcarx(iconId, aroundNum)

    fun ecarxToAmap(arrowId: Int): Int =
        kotlinEcarxToAmap(arrowId)

    fun appleToAmap(type: Int, drivingSide: Int): Int =
        kotlinAppleToAmap(type, drivingSide)

    fun arrowId(appleType: Int, drivingSide: Int): Int =
        kotlinArrowId(appleType, drivingSide)

    const val NO_ARROW = 0

    const val NO_ICON = 120

    private fun kotlinAmapToEcarx(iconId: Int, aroundNum: Int = 0): Int {
        val id = when {
            aroundNum in 1..10 && (iconId == 11 || iconId == 12 || iconId == 22) -> aroundNum + 0x78
            aroundNum in 1..10 && (iconId == 17 || iconId == 18 || iconId == 25) -> aroundNum + 0x82
            else -> iconId
        }
        return when (id) {
            in 1..20 -> id + 100
            21 -> 141
            22 -> 142
            23 -> 112
            24 -> 143
            25 -> 144
            26 -> 145
            27 -> 118
            28 -> 146
            in 121..140 -> id
            else -> NO_ARROW
        }
    }

    private fun kotlinEcarxToAmap(arrowId: Int): Int {
        for (id in 1..28) {
            if (amapToEcarx(id) == arrowId) return id
        }
        for (id in 121..140) {
            if (amapToEcarx(id) == arrowId) return id
        }
        return -1
    }

    private fun kotlinAppleToAmap(type: Int, drivingSide: Int): Int = when (type) {
        0, 3 -> 9
        1, 20, 47 -> 2
        2, 21, 48 -> 3
        13, 49, 52 -> 4
        14, 50, 53 -> 5
        8, 9 -> if (drivingSide == 1) 4 else 5
        4, 18, 26 -> 8
        19 -> 24
        5, 15, 16, 17, 51 -> 20
        6 -> 11
        7 -> 12
        in 28..46 -> type + 93
        10, 12, 24, 25, 27 -> 15
        11 -> 1
        22 -> 4
        23 -> 5
        else -> -1
    }

    private fun kotlinArrowId(appleType: Int, drivingSide: Int): Int {
        val amap = appleToAmap(appleType, drivingSide)
        return if (amap > 0) amapToEcarx(amap) else NO_ARROW
    }
}
