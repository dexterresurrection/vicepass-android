package uk.zjd.cloudpass

import android.app.Activity
import android.content.Context
import android.view.Menu
import android.view.MenuItem
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.kunzisoft.keepass.R
import com.kunzisoft.keepass.activities.stylish.Stylish
import com.kunzisoft.keepass.settings.PreferencesUtil
import uk.zjd.cvdesign.CvTheme
import uk.zjd.cvdesign.CvThemeButton

/**
 * Кнопка темы набора (G3) в шапке. С 12 темами оформления (кит 067025d, [Skins]): нажатие — следующая из 12, долгое —
 * лист «Оформление»; выбор ставит базовую тему (стиль KeePassDX + яркость), праздник (CvSeason, хранит [Holiday]) и id
 * темы оформления. Все темы KeePassDX — по-прежнему в настройках.
 */
object Themes {
    private fun parts(t: CvTheme): Pair<Int, Int> = when (t) {
        CvTheme.DARK -> R.string.list_style_name_light to R.string.list_style_brightness_night
        CvTheme.FF7 -> R.string.list_style_name_cp_ff7 to R.string.list_style_brightness_night
        CvTheme.VICE_NIGHT -> R.string.list_style_name_cp_vice_day to R.string.list_style_brightness_night
        CvTheme.VICE_DAY -> R.string.list_style_name_cp_vice_day to R.string.list_style_brightness_light
        CvTheme.LIGHT -> R.string.list_style_name_light to R.string.list_style_brightness_light
    }

    fun current(ctx: Context): CvTheme = when (Stylish.getThemeId(ctx)) {
        R.style.CloudPassStyle_Ff7 -> CvTheme.FF7
        R.style.CloudPassStyle_ViceNight -> CvTheme.VICE_NIGHT
        R.style.CloudPassStyle_ViceDay -> CvTheme.VICE_DAY
        R.style.KeepassDXStyle_Light -> CvTheme.LIGHT
        else -> CvTheme.DARK
    }

    /** Стиль KeePassDX — одна из пяти тем набора (а не свой стиль из настроек: синий, красный, Material You…). */
    fun mapped(ctx: Context): Boolean = when (Stylish.getThemeId(ctx)) {
        R.style.CloudPassStyle_Ff7, R.style.CloudPassStyle_ViceNight, R.style.CloudPassStyle_ViceDay,
        R.style.KeepassDXStyle_Light, R.style.KeepassDXStyle_Night -> true
        else -> false
    }

    /** [iconTint] — цвет значка (на небе темы оформления); null — из темы экрана. */
    fun addTo(activity: Activity, menu: Menu, iconTint: Int? = null) {
        menu.add(Menu.NONE, R.id.menu_cp_theme, 60, R.string.cp_theme).apply {
            setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
            actionView = CvThemeButton(activity).apply {
                me = "pass"
                current = { current(activity) }
                onPick = { pick(activity, it) }
                skin = { Skins.current(activity) }
                onSkin = { Skins.choose(activity, it) }
                tint = iconTint
            }
        }
    }

    /** Базовая тема: стиль KeePassDX и яркость (без перерисовки экрана). */
    fun setBase(ctx: Context, t: CvTheme) {
        if (mapped(ctx) && current(ctx) == t) return
        val (style, brightness) = parts(t)
        PreferenceManager.getDefaultSharedPreferences(ctx).edit(commit = true) {
            putString(ctx.getString(R.string.setting_style_brightness_key), ctx.getString(brightness))
        }
        PreferencesUtil.setStyle(ctx, ctx.getString(style))
    }

    /** Запасной путь кнопки (без тем оформления): только базовая тема. */
    private fun pick(activity: Activity, t: CvTheme) {
        val before = Stylish.getThemeId(activity)
        setBase(activity, t)
        if (Stylish.getThemeId(activity) != before) activity.recreate()
    }
}
