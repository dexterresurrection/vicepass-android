package uk.zjd.cloudpass

import android.app.Activity
import android.app.Application
import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import uk.zjd.cvdesign.CvHostSkin
import uk.zjd.cvdesign.CvSeason
import uk.zjd.cvdesign.CvSeasonMode
import uk.zjd.cvdesign.CvSkin
import uk.zjd.cvdesign.CvSkinActivities
import uk.zjd.cvdesign.CvSkinBackgroundView
import uk.zjd.cvdesign.CvSkinPicker
import uk.zjd.cvdesign.CvSkinRes
import uk.zjd.cvdesign.CvThemeButton

/**
 * 12 тем оформления набора (владелец 15.12.2026: «приведём все наши приложения и адон к единому виду»; кит 9ba21e5,
 * 067025d — CvSkins.kt, CvSkinViews.kt). Тема = базовая тема (она же стиль KeePassDX, см. [Themes]) + праздник
 * ([Holiday], CvSeason) + своя тема оформления. Храним три значения рядом: стиль KeePassDX и яркость (как раньше),
 * праздник [Holiday.KEY] и id темы оформления [KEY]. Сохранённый id годится, только пока сходится с темой и праздником
 * (CvSkin.resolve) — переносить старые настройки не нужно.
 *
 * Вид: фон темы (небо, движение, сцена) — на главном экране «Пароли / Токены» и первом экране; на вводе мастер-пароля —
 * небо и сцена без движения; строки и карточки — окна темы (CvSkinWindow); акценты — оверлей темы поверх стиля
 * KeePassDX ([afterTheme] из StylishActivity: стиль ставится в onCreate после super, поэтому оверлей — после него).
 * Свой стиль KeePassDX вне пяти тем набора (синий, красный, Material You…) — классический вид без темы оформления.
 */
object Skins {
    const val KEY = "cv_skin"
    private const val ME = "pass"

    private fun prefs(ctx: Context) = PreferenceManager.getDefaultSharedPreferences(ctx)

    /** Тема оформления для кнопки и листа: сохранённая (если сходится с темой и праздником), иначе по ним. */
    fun current(ctx: Context): CvSkin = CvSkin.current(ME, prefs(ctx).getString(KEY, null), Themes.current(ctx), CvSeason.active())

    /** Тема оформления на экранах; null — человек выбрал в настройках свой стиль KeePassDX (классический вид). */
    fun shown(ctx: Context): CvSkin? = if (Themes.mapped(ctx)) current(ctx) else null

    fun init(app: Application) {
        CvHostSkin.set(ME, current(app))
        // небо окна и цвета полос — на всех экранах; оверлей ещё раз — после стиля KeePassDX (afterTheme)
        CvSkinActivities.install(app, { shown(app) ?: CvSkin.RPG })
    }

    /** Выбор человека (кнопка темы, лист «Оформление»): базовая тема, праздник и id — разом. */
    fun save(ctx: Context, s: CvSkin) {
        CvSeason.batch {
            CvSeason.set(if (s.xmas) CvSeasonMode.ON else CvSeasonMode.OFF)
            Themes.setBase(ctx, s.base)
        }
        prefs(ctx).edit(commit = true) { putString(KEY, s.id) }
        CvHostSkin.set(ME, s)
    }

    /** Выбор человека на экране [a]: сохранить и перерисовать экран (прочие экраны обновятся сами при возврате). */
    fun choose(a: Activity, s: CvSkin) {
        save(a, s)
        a.recreate()
    }

    /** Лист «Оформление» (как в Vice Me): «Ещё → Оформление» и долгое нажатие на кнопку темы. */
    fun picker(a: Activity) {
        CvSkinPicker.show(a, current(a), CvSkin.ORDER, CvThemeButton.russian(a)) { choose(a, it) }
    }

    /** StylishActivity.onCreate после setTheme: оверлей темы оформления поверх стиля KeePassDX. Вернёт id (или ""). */
    @JvmStatic
    fun afterTheme(a: Activity): String {
        val s = shown(a) ?: return ""
        val style = CvSkinRes.overlay(a, s)
        if (style != 0) a.theme.applyStyle(style, true)
        return s.id
    }

    /** Тема оформления сменилась, пока экран был под другим: перерисовать (StylishActivity.onResume). */
    @JvmStatic
    fun changed(a: Activity, applied: String?): Boolean = applied != null && applied != (shown(a)?.id ?: "")

    /**
     * Фон темы под содержимым [content]: возвращает рамку с фоном (MATCH_PARENT) и содержимым поверх. [animate] = false —
     * небо и сцена без движения (экраны ввода паролей). Без темы оформления — само содержимое.
     */
    fun wrap(a: Activity, content: View, animate: Boolean = true): View {
        val s = shown(a) ?: return content
        return FrameLayout(a).apply {
            addView(CvSkinBackgroundView(a).apply { this.animate = animate; skin = s },
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        }
    }

    /** Фон темы первым слоем в готовую рамку [frame] (разметка KeePassDX). */
    fun under(a: Activity, frame: ViewGroup, animate: Boolean): CvSkinBackgroundView? {
        val s = shown(a) ?: return null
        val bg = CvSkinBackgroundView(a).apply { this.animate = animate; skin = s }
        frame.addView(bg, 0, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        return bg
    }

    /** Цвет текста прямо на небе темы (шапка, вкладки): у светлых небес — тёмный текст темы, у тёмных — светлый. */
    fun onSky(s: CvSkin): Int = s.text.toInt()

    /** Цвет с прозрачностью (0..1). */
    fun alpha(argb: Int, a: Float): Int = ((a.coerceIn(0f, 1f) * 255f + 0.5f).toInt() shl 24) or (argb and 0xFFFFFF)
}
