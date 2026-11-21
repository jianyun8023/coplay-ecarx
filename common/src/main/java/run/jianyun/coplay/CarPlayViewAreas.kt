package run.jianyun.coplay

import run.jianyun.coplay.airplay.AirPlayInfoPlist
import run.jianyun.coplay.airplay.AirPlayViewArea

/** The two full-canvas dock positions share the same live CarPlay session. */
class CarPlayViewAreas private constructor(val areas: List<AirPlayViewArea>, initial: Int) {
    @Volatile var current: Int = initial
        private set

    fun withDock(dockEdge: Int): Int? = areas.indexOfFirst { it.dockEdge == dockEdge }.takeIf { it >= 0 }

    fun use(index: Int) {
        current = index.coerceIn(0, areas.lastIndex)
    }

    companion object {
        fun build(width: Int, height: Int, dock: CarPlayDock): CarPlayViewAreas? {
            val edge = dock.edge ?: return null
            val driverSide = AirPlayViewArea(width, height, dockEdge = AirPlayInfoPlist.DOCK_EDGE_DRIVER_SIDE)
            val bottom = AirPlayViewArea(width, height, dockEdge = AirPlayInfoPlist.DOCK_EDGE_BOTTOM)
            return CarPlayViewAreas(listOf(driverSide, bottom), if (edge == driverSide.dockEdge) 0 else 1)
        }
    }
}
