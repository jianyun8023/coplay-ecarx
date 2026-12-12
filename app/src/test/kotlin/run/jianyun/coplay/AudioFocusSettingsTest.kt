package run.jianyun.coplay

import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Switch
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en-w1920dp-h1080dp-land-mdpi", manifest = Config.NONE)
class AudioFocusSettingsTest {
    @Test fun audioFocusTogglesRetainDependentPreferencesAndLeaveMediaKeysIndependent() {
        val activity = Robolectric.buildActivity(CoPlayActivity::class.java).get()
        activity.setTheme(android.R.style.Theme_Material_NoActionBar)
        activity.getSharedPreferences("coplay_settings", 0).edit().clear().commit()
        assertTrue(AirPlayPersistence.loadAdvancedAudioChannelMapping(activity))
        assertEquals(0, AirPlayPersistence.loadMediaAudioChannel(activity))
        assertEquals(0, AirPlayPersistence.loadNavigationAudioChannel(activity))
        AirPlayPersistence.saveAudioFocusAutoYield(activity, false)
        val page = LinearLayout(activity)
        activity.audioFocusControls(page)
        val switches = views(page).filterIsInstance<Switch>().toList()
        fun control(title: Int) = switches.single { it.contentDescription == activity.getString(title) }
        fun View.visibleInPage() = generateSequence(this) { it.parent as? View }
            .firstOrNull { it === page || it.visibility != View.VISIBLE } === page
        val focus = control(R.string.contrib_audio_home_toggle_audio_focus)
        val mute = control(R.string.audio_focus_auto_yield)
        val prompts = control(R.string.settings_navigation_prompt_audio_focus)
        val mediaKeys = control(R.string.settings_disable_media_key_audio_focus)
        assertTrue(focus.isChecked)
        assertTrue(prompts.isChecked)
        assertFalse(mediaKeys.isChecked)
        assertFalse(mute.isChecked)
        assertTrue(mute.visibleInPage() && prompts.visibleInPage())

        mute.isChecked = true
        focus.isChecked = false
        assertFalse(AirPlayPersistence.loadAudioFocusEnabled(activity))
        assertFalse(mute.visibleInPage())
        assertFalse(prompts.visibleInPage())
        assertTrue(AirPlayPersistence.loadAudioFocusAutoYield(activity))
        assertTrue(AirPlayPersistence.loadNavigationPromptAudioFocus(activity))
        assertTrue(mediaKeys.visibleInPage())
        mediaKeys.isChecked = true
        assertTrue(AirPlayPersistence.loadDisableMediaKeyAudioFocus(activity))
        assertFalse(mute.visibleInPage())

        focus.isChecked = true
        assertTrue(mute.visibleInPage() && mute.isChecked)
        assertTrue(prompts.visibleInPage() && prompts.isChecked)
        prompts.isChecked = false
        assertFalse(AirPlayPersistence.loadNavigationPromptAudioFocus(activity))
        AirPlayPersistence.saveAdvancedAudioChannelMapping(activity, false)
        assertFalse(AirPlayPersistence.loadAdvancedAudioChannelMapping(activity))
    }

    private fun views(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(views(view.getChildAt(index)))
    }
}
