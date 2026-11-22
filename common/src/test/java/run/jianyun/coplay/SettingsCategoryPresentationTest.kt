package run.jianyun.coplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsCategoryPresentationTest {
    @Test fun everyCategoryHasIconAndTitle() {
        for (category in SettingsCategory.entries) {
            assertTrue("icon missing for $category", SettingsCategoryPresentation.iconRes(category) != 0)
            assertTrue("title missing for $category", SettingsCategoryPresentation.titleRes(category) != 0)
        }
    }

    @Test fun iconsAreDistinctSoTheRailIsUnambiguous() {
        val icons = SettingsCategory.entries.map { SettingsCategoryPresentation.iconRes(it) }
        assertEquals(icons.size, icons.toSet().size)
    }

    @Test fun knownCategoriesMapToTheirExpectedResources() {
        assertEquals(run.jianyun.coplay.host.R.string.settings_overview,
            SettingsCategoryPresentation.titleRes(SettingsCategory.OVERVIEW))
        assertEquals(run.jianyun.coplay.host.R.drawable.ic_dp_connection,
            SettingsCategoryPresentation.iconRes(SettingsCategory.CONNECTION))
    }
}
