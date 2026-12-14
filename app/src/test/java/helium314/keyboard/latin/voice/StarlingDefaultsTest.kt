// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.voice

import android.content.Context
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.latin.InputAttributes
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.settings.SettingsValuesForSuggestion
import helium314.keyboard.latin.settings.SettingsSubtype.Companion.toSettingsSubtype
import helium314.keyboard.latin.utils.SubtypeSettings
import helium314.keyboard.latin.utils.getSecondaryLocales
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
class StarlingDefaultsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun freshInstallUsesOneBilingualKeyboard() {
        val prefs = context.getSharedPreferences("fresh", 0)
        SubtypeSettings.setUpMultilingualDefault(prefs)
        val enabled = prefs.getString(Settings.PREF_ENABLED_SUBTYPES, null)!!
        assertEquals(enabled, prefs.getString(Settings.PREF_SELECTED_SUBTYPE, null))
        assertEquals(Locale.GERMANY, enabled.toSettingsSubtype().locale)
        assertEquals("qwertz", enabled.toSettingsSubtype().mainLayoutName())
        assertEquals(listOf(Locale.US), getSecondaryLocales(enabled.toSettingsSubtype().extraValues))
        assertTrue(enabled.toSettingsSubtype().isAdditionalSubtype(prefs))
    }

    @Test
    fun existingLanguagesRemainUntouched() {
        val prefs = context.getSharedPreferences("existing", 0)
        prefs.edit().putString(Settings.PREF_ENABLED_SUBTYPES, "custom").apply()
        SubtypeSettings.setUpMultilingualDefault(prefs)
        assertEquals("custom", prefs.getString(Settings.PREF_ENABLED_SUBTYPES, null))
        assertFalse(prefs.contains(Settings.PREF_SELECTED_SUBTYPE))
    }

    @Test
    fun privateSuggestionWorkCarriesNoAppLanguageKey() {
        val privateSettings = SettingsValuesForSuggestion(false, false, "example", true)
        assertTrue(privateSettings.mPrivateField)
        assertNull(privateSettings.mAppLanguageKey)
        assertEquals("example", SettingsValuesForSuggestion(false, false, "example", false).mAppLanguageKey)
    }

    @Test
    fun privacyOptionChangeForcesSettingsReloadEvenOnRestart() {
        val info = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT }
        val previous = InputAttributes(info, false, "example")
        info.imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        assertFalse(previous.isSameInputType(info))
        assertTrue(InputAttributes(info, false, "example").mNoLearning)
        info.inputType = InputType.TYPE_CLASS_NUMBER
        assertTrue(InputAttributes(info, false, "example").mNoLearning)
    }
}
