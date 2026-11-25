package run.jianyun.coplay.hud

internal object EcarxArrowCode {
    init { run.jianyun.coplay.airplay.NativeMedia.requireAvailable() }

    fun amapToEcarx(iconId: Int, aroundNum: Int = 0): Int = NativeClusterArrow.amapToEcarx(iconId, aroundNum)
    fun ecarxToAmap(arrowId: Int): Int = NativeClusterArrow.ecarxToAmap(arrowId)
    fun appleToAmap(type: Int, drivingSide: Int): Int = NativeClusterArrow.appleToAmap(type, drivingSide)
    fun arrowId(appleType: Int, drivingSide: Int): Int = NativeClusterArrow.arrowId(appleType, drivingSide)

    const val NO_ARROW = 0
    const val NO_ICON = 120
}

internal object NativeClusterArrow {
    @JvmStatic external fun amapToEcarx(iconId: Int, aroundNum: Int): Int
    @JvmStatic external fun ecarxToAmap(arrowId: Int): Int
    @JvmStatic external fun appleToAmap(type: Int, drivingSide: Int): Int
    @JvmStatic external fun arrowId(appleType: Int, drivingSide: Int): Int
}
