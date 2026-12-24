package eu.kanade.domain.ui.model

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import dev.icerock.moko.resources.StringResource
import tachiyomi.i18n.MR

/**
 * Selectable launcher icons backed by `<activity-alias>` entries in `AndroidManifest.xml`.
 */
enum class AppIcon(
    val titleRes: StringResource,
    private val aliasClassName: String,
) {
    ORIGINAL(MR.strings.app_icon_original, "eu.kanade.tachiyomi.ui.main.MainActivityOriginal"),
    GOLD(MR.strings.app_icon_gold, "eu.kanade.tachiyomi.ui.main.MainActivityGold"),
    ;

    fun apply(context: Context) {
        val pm = context.packageManager
        entries.forEach { icon ->
            val state = if (icon == this) {
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            } else {
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            }
            val component = ComponentName(context.packageName, icon.aliasClassName)
            if (pm.getComponentEnabledSetting(component) != state) {
                pm.setComponentEnabledSetting(
                    component,
                    state,
                    PackageManager.DONT_KILL_APP,
                )
            }
        }
    }
}
