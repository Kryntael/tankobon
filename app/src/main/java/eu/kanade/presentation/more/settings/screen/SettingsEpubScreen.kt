package eu.kanade.presentation.more.settings.screen

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.tachiyomi.ui.reader.epub.EpubFontFamily
import eu.kanade.tachiyomi.ui.reader.epub.EpubTheme
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.collections.immutable.persistentMapOf
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.math.roundToInt

/**
 * Dedicated settings section for the offline reflowable EPUB / novel reader.
 */
object SettingsEpubScreen : SearchableSettings {

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = MR.strings.pref_category_epub

    @Composable
    override fun getPreferences(): List<Preference> {
        val readerPreferences = remember { Injekt.get<ReaderPreferences>() }
        val context = LocalContext.current

        val fontSizeSp by readerPreferences.epubFontSizeSp.collectAsState()
        val lineHeight by readerPreferences.epubLineHeight.collectAsState()
        val marginDp by readerPreferences.epubMarginDp.collectAsState()
        val pageMode by readerPreferences.epubPageMode.collectAsState()
        val warmth by readerPreferences.epubWarmth.collectAsState()
        val brightness by readerPreferences.epubBrightness.collectAsState()

        return listOf(
            Preference.PreferenceItem.InfoPreference(
                title = "Applies to reflowable text EPUB books and light novels. " +
                    "Image-only manga EPUBs keep using the standard manga reader.",
            ),
            Preference.PreferenceGroup(
                title = "Appearance & Typography",
                preferenceItems = listOf(
                    Preference.PreferenceItem.ListPreference(
                        preference = readerPreferences.epubTheme,
                        entries = EpubTheme.entries
                            .associate { it.id to it.label }
                            .let { persistentMapOf(*it.toList().toTypedArray()) },
                        title = "Reading theme",
                    ),
                    Preference.PreferenceItem.ListPreference(
                        preference = readerPreferences.epubFontFamily,
                        entries = EpubFontFamily.entries.associate { it.key to it.label }
                            .let { persistentMapOf(*it.toList().toTypedArray()) },
                        title = "Font family",
                    ),
                    Preference.PreferenceItem.SliderPreference(
                        value = fontSizeSp,
                        valueRange = 13..26,
                        title = "Text size",
                        valueString = "${fontSizeSp}sp",
                        onValueChanged = { readerPreferences.epubFontSizeSp.set(it) },
                    ),
                    Preference.PreferenceItem.SliderPreference(
                        value = (lineHeight * 20f).roundToInt(),
                        valueRange = 26..42,
                        title = "Line spacing",
                        valueString = String.format("%.2f×", (lineHeight * 20f).roundToInt() / 20f),
                        onValueChanged = { readerPreferences.epubLineHeight.set(it / 20f) },
                    ),
                    Preference.PreferenceItem.SliderPreference(
                        value = marginDp,
                        valueRange = 16..48,
                        title = "Side margins",
                        valueString = "${marginDp}dp",
                        onValueChanged = { readerPreferences.epubMarginDp.set(it) },
                    ),
                    Preference.PreferenceItem.ListPreference(
                        preference = readerPreferences.epubTextAlign,
                        entries = persistentMapOf(
                            "justify" to "Justified",
                            "left" to "Left aligned",
                        ),
                        title = "Text alignment",
                    ),
                ),
            ),
            Preference.PreferenceGroup(
                title = "Navigation & Layout",
                preferenceItems = listOf(
                    Preference.PreferenceItem.ListPreference(
                        preference = readerPreferences.epubPageMode,
                        entries = persistentMapOf(
                            "paginated" to "Paginated (horizontal pages)",
                            "scroll" to "Continuous scroll",
                        ),
                        title = "Reading layout",
                    ),
                    Preference.PreferenceItem.ListPreference(
                        preference = readerPreferences.epubPageAnim,
                        entries = persistentMapOf(
                            "curl" to "Page curl",
                            "slide" to "Smooth slide",
                            "none" to "None (instant)",
                        ),
                        title = "Page turn animation",
                        enabled = pageMode == "paginated",
                    ),
                    Preference.PreferenceItem.ListPreference(
                        preference = readerPreferences.epubTapNavMode,
                        entries = persistentMapOf(
                            "standard" to "Standard (left prev / right next)",
                            "right_hand" to "One-handed right (wide next zone)",
                            "disabled" to "Disabled (tap toggles controls only)",
                        ),
                        title = "Tap zone navigation",
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = readerPreferences.epubVolumeKeys,
                        title = "Turn pages with volume keys",
                        subtitle = "Works even if volume-key turning is off for manga",
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = readerPreferences.epubKeepScreenOn,
                        title = "Keep screen on while reading",
                    ),
                ),
            ),
            Preference.PreferenceGroup(
                title = "Comfort & Reset",
                preferenceItems = listOf(
                    Preference.PreferenceItem.SliderPreference(
                        value = (brightness * 100f).roundToInt(),
                        valueRange = 0..100,
                        title = "Default brightness",
                        valueString = if (brightness <= 0.01f) "Auto" else "${(brightness * 100f).roundToInt()}%",
                        onValueChanged = { readerPreferences.epubBrightness.set(it / 100f) },
                    ),
                    Preference.PreferenceItem.SliderPreference(
                        value = (warmth * 100f).roundToInt(),
                        valueRange = 0..100,
                        title = "Warmth (night light)",
                        valueString = "${(warmth * 100f).roundToInt()}%",
                        onValueChanged = { readerPreferences.epubWarmth.set(it / 100f) },
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = "Reset EPUB reader defaults",
                        subtitle = "Restore theme, font, spacing, layout, and comfort settings",
                        onClick = {
                            readerPreferences.epubTheme.delete()
                            readerPreferences.epubFontFamily.delete()
                            readerPreferences.epubFontSizeSp.delete()
                            readerPreferences.epubLineHeight.delete()
                            readerPreferences.epubMarginDp.delete()
                            readerPreferences.epubTextAlign.delete()
                            readerPreferences.epubPageMode.delete()
                            readerPreferences.epubPageAnim.delete()
                            readerPreferences.epubTapNavMode.delete()
                            readerPreferences.epubVolumeKeys.delete()
                            readerPreferences.epubKeepScreenOn.delete()
                            readerPreferences.epubWarmth.delete()
                            readerPreferences.epubBrightness.delete()
                            context.toast("EPUB reader settings reset")
                        },
                    ),
                ),
            ),
        )
    }
}
