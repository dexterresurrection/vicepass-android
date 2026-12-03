package uk.zjd.cloudpass

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.kunzisoft.keepass.R
import com.kunzisoft.keepass.settings.PreferencesUtil
import uk.zjd.cloudpass.home.HomeActivity
import uk.zjd.cvdesign.CvIconSet
import uk.zjd.cvdesign.CvLauncherIcon
import uk.zjd.cvdesign.CvLook
import uk.zjd.cvdesign.CvSeason
import uk.zjd.cvdesign.CvXmasViews

/**
 * Праздник «Новый год и Рождество» — не режим по датам, а новогодние темы в списке тем (правило владельца 03.12.2026,
 * набор aed73aa): «Новогодняя ночь», «Новогодний день», «Vice: новогодняя
 * ночь», «Vice: новогодний день» — пункты CvThemeChoice в кнопке темы (CvThemeButton). Пункт = обычная тема KeePassDX +
 * праздник CvSeason ON; хранится рядом с темой: общие настройки, [KEY] ("on" | "off"; новый человек — "off") и [KEY_FX].
 * Слой (гирлянда под вкладками, снег) — только на главном экране «Пароли / Токены»; на вводе мастер-пароля, в записи,
 * автозаполнении и прочих экранах его нет. Значок на рабочем столе — по линии APK и празднику (CvLauncherIcon).
 */
object Holiday {
    const val KEY = "cv_season"
    const val KEY_FX = "cv_season_fx"

    /** Ярлыки запуска в манифесте; имена CloudLauncher и ViceLauncher — как в 0.2.0 (значок не переезжает). */
    private val ALIASES = mapOf(
        CvIconSet.CLOUD.key to "uk.zjd.cloudpass.CloudLauncher",
        CvIconSet.CLOUD_XMAS.key to "uk.zjd.cloudpass.CloudXmasLauncher",
        CvIconSet.VICE.key to "uk.zjd.cloudpass.ViceLauncher",
        CvIconSet.VICE_XMAS.key to "uk.zjd.cloudpass.ViceXmasLauncher",
    )

    private fun prefs(ctx: Context) = PreferenceManager.getDefaultSharedPreferences(ctx)

    fun init(app: Application) {
        val p = prefs(app)
        CvSeason.load(p.getString(KEY, "off"), p.getBoolean(KEY_FX, true))
        CvSeason.onChange { p.edit { putString(KEY, CvSeason.mode.id); putBoolean(KEY_FX, CvSeason.fx) } }
        // обычная тема тёмная или светлая — по настройке яркости KeePassDX (как Stylish), а не по ночному режиму системы
        CvXmasViews.plainNight = { ctx -> night(ctx) }
        CvXmasViews.install(app, look = { a -> CvLook.of(Themes.current(a)) }, options = CvXmasViews.Options(
            anchor = { a -> (a as? HomeActivity)?.xmasAnchor() },
            skip = { a -> a !is HomeActivity },
        ))
        // линия значка — линия APK (brand.json), а не темы: Cloud Pass с темой Vice остаётся Cloud Pass
        CvLauncherIcon.install(app, ALIASES) { CvIconSet.of(Brand.get(app).vice, CvSeason.chosen()) }
    }

    private fun night(ctx: Context): Boolean = when (PreferencesUtil.getStyleBrightness(ctx)) {
        ctx.getString(R.string.list_style_brightness_light) -> false
        ctx.getString(R.string.list_style_brightness_night) -> true
        else -> (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }
}
