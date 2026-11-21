package run.jianyun.coplay

import org.junit.Assert.*
import org.junit.Test

class CarPlayViewAreasTest {
    @Test fun automaticDockUsesTheDefaultFullCanvas() {
        assertNull(CarPlayViewAreas.build(1920, 944, CarPlayDock.AUTOMATIC))
    }

    @Test fun fixedDockMovesLiveBetweenTwoFullCanvasAreas() {
        val areas = checkNotNull(CarPlayViewAreas.build(1920, 944, CarPlayDock.BOTTOM))
        assertEquals(listOf(CarPlayDock.DRIVER_SIDE.edge, CarPlayDock.BOTTOM.edge), areas.areas.map { it.dockEdge })
        assertTrue(areas.areas.all { it.width == 1920 && it.height == 944 })
        assertEquals(CarPlayDock.BOTTOM.edge, areas.areas[areas.current].dockEdge)

        areas.use(checkNotNull(areas.withDock(checkNotNull(CarPlayDock.DRIVER_SIDE.edge))))
        assertEquals(CarPlayDock.DRIVER_SIDE.edge, areas.areas[areas.current].dockEdge)
        assertNull(areas.withDock(-1))
    }
}
