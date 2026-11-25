package run.jianyun.coplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsLayoutPolicyTest {
    @Test fun currentHeadUnitFitsTheRailAndOverviewColumns() {
        assertTrue(SettingsLayoutPolicy.isExpanded(1280, 720, 1f))
        assertTrue(SettingsLayoutPolicy.overviewHasTwoColumns(1280, 1f))
        assertEquals(280, SettingsLayoutPolicy.railWidthDp(1f))
    }

    @Test fun railFitsTheHeightItGets() {
        val count = SettingsInformationArchitecture.primaryCategories.size
        assertEquals(SettingsLayoutPolicy.RailSpacing(72, 16), SettingsLayoutPolicy.railSpacing(700f, count))
        val car = SettingsLayoutPolicy.railSpacing(529f, count)
        assertEquals(SettingsLayoutPolicy.RailSpacing(72, 13), car)
        assertTrue(count * car.itemDp + (count - 1) * car.gapDp + SettingsLayoutPolicy.RAIL_FRAME_DP <= 529)
        assertEquals(SettingsLayoutPolicy.RailSpacing(68, 12), SettingsLayoutPolicy.railSpacing(500f, count))
        assertEquals(SettingsLayoutPolicy.RailSpacing(64, 12), SettingsLayoutPolicy.railSpacing(300f, count))
    }

    @Test fun everySettingsSectionHasExactlyOneDestination() {
        assertEquals(SettingsCategory.entries.toSet(), SettingsInformationArchitecture.sectionsByCategory.keys)
        val assignments = SettingsInformationArchitecture.sectionsByCategory.values.flatten()
        assertEquals(SettingsSection.entries.toSet(), assignments.toSet())
        assertEquals(assignments.toSet().size, assignments.size)
    }
}
