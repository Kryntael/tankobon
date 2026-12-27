package eu.kanade.domain.ui.model

import dev.icerock.moko.resources.StringResource
import tachiyomi.i18n.MR

/**
 * Selectable app interface style allowing users to toggle between the classic layout and the
 * refreshed modern card & floating navigation layout.
 */
enum class UiStyle(val titleRes: StringResource) {
    CLASSIC(MR.strings.ui_style_classic),
    MODERN(MR.strings.ui_style_modern),
}
