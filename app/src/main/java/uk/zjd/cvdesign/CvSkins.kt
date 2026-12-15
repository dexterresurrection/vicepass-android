// 12 тем оформления — одинаковые во всех программах (владелец 15.12.2026: «приведём все наши приложения и адон к единому
// виду и используем эти темы»; набор Vice Me 09.12.2026). Без android.* и Compose — общее для View, Compose и Desktop.
//
// Тема (CvSkin) = базовая тема набора (CvTheme: её знают кабинет, серверы, почта, плашки, значок программы) + праздник
// (CvSeason) + свой вид: небо на весь экран и движение в нём, картинка-сцена внизу, «стекло» и рамка окон, акценты.
// Хранить три значения: тему (CvTheme), праздник (CvSeasonMode) и id темы оформления. Сохранённый id годится, только
// пока сходится с темой и праздником (CvSkin.resolve) — программа, которая знает лишь базовую тему, ничего не ломает.
//
// Выбор человека:  val s = CvSkin.VICE_SUNSET  →  тема = s.base, праздник = if (s.xmas) ON else OFF, id = s.id.
// Хост и модули — как у базовой темы (CvThemes.kt), третьим значением:
//   хост:   CvHostSkin.set("vpn", skin) рядом с CvHostTheme.set; Intent-extra CvHostSkin.EXTRA; адрес модуля —
//           CvHostSkin.withAll(url, skin) (= ?cv_theme= + ?cv_season= + ?cv_skin=); при смене в WebView —
//           evaluateJavascript(CvHostSkin.js(skin), null).
//   модуль: val skin = CvSkin.current("wallet", saved = мой id, theme = CvHostTheme.resolve(...), xmas = CvSeason.active());
//           Activity, открытая другим нашим приложением, — CvHostSkin.follow(CvSkin.byId(intent.getStringExtra(CvHostSkin.EXTRA))).
// Фон: Compose — compose/CvSkinBackground.kt, View — view/CvSkinViews.kt, веб — web/cv-skins.js. Движение рисует
// CvSkinSky (ниже) через CvSkinPen — одна формула на все платформы. Данные — tokens/skins.json (skins/build_skins.py).
package uk.zjd.cvdesign

import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

/** Движение на фоне темы. */
enum class CvSkinFx { SYNTH, CLOUDS, BIRDS, MOON, RAIN, PETALS, STARS, NONE, MATRIX, LIFESTREAM }

/** Картинка внизу: ресурс Android (drawable-nodpi), файл для веба (рядом с cv-skins.css), размер картинки. */
class CvSkinScene(val res: String, val web: String, val width: Int, val height: Int)

enum class CvSkin(
    val id: String,
    val ru: String,
    val en: String,
    /** группа «Vice» в списке (иначе «Классические», линия Cloud) */
    val viceGroup: Boolean,
    val base: CvTheme,
    val xmas: Boolean,
    val dark: Boolean,
    val fx: CvSkinFx,
    /** небо сверху вниз до горизонта картинки */
    val sky: LongArray,
    /** картинка внизу, null — без картинки */
    val scene: CvSkinScene?,
    /** где горизонт у картинки (доля её высоты) */
    val horizon: Float,
    /** доля высоты экрана под картинку */
    val sceneHeight: Float,
    val accent: Long,
    val accent2: Long,
    /** стекло окна (с прозрачностью) и рамка-градиент */
    val glass: Long,
    val border: LongArray,
    val text: Long,
    val dim: Long,
    /** Android-оверлей поверх оверлея базовой темы (res/values/cv_skins.xml); null — вид самой базовой темы */
    val overlay: String?,
) {
    // <skins>
    VICE_NIGHT("vice-night", "Vice ночь", "Vice night", true, CvTheme.VICE_NIGHT, false, true, CvSkinFx.SYNTH,
        longArrayOf(0xFF07041C, 0xFF1E0B55, 0xFF5A137F, 0xFFC21FB0, 0xFFFF2BD6, 0xFFFF7A1A), CvSkinScene("cv_skin_scene_vice_night", "skins-art/vice-night.webp", 1600, 900), 0.624f, 0.44f,
        0xFFFF2BD6, 0xFF00E5FF, 0xE0140A33, longArrayOf(0xFFFF2BD6, 0xFFFF7A1A, 0xFF00E5FF), 0xFFF5ECFF, 0xFFC9B6E8, null),
    VICE_DAY("vice-day", "Vice день", "Vice day", true, CvTheme.VICE_DAY, false, false, CvSkinFx.CLOUDS,
        longArrayOf(0xFF0FB4FF, 0xFF3FCFFF, 0xFF9FEAFF, 0xFFE6FBFF), CvSkinScene("cv_skin_scene_vice_day", "skins-art/vice-day.webp", 1600, 900), 0.81f, 0.37f,
        0xFFFF2E93, 0xFF18C4FF, 0xEBFFFBF4, longArrayOf(0xFF18C4FF, 0xFFFF6FB0, 0xFFFFC83D), 0xFF1A0A33, 0xFF5A4A7A, null),
    VICE_SUNSET("vice-sunset", "Vice закат", "Vice sunset", true, CvTheme.VICE_NIGHT, false, true, CvSkinFx.BIRDS,
        longArrayOf(0xFF1A0633, 0xFF4A0F55, 0xFFA3236E, 0xFFF0457A, 0xFFFF8A3D, 0xFFFFC46B), CvSkinScene("cv_skin_scene_vice_sunset", "skins-art/vice-sunset.webp", 1600, 900), 0.624f, 0.44f,
        0xFFFF8A3D, 0xFFFF2B8A, 0xE02A0D33, longArrayOf(0xFFFFC46B, 0xFFFF8A3D, 0xFFFF2B8A), 0xFFFFF1E6, 0xFFF0C4B8, "CvSkinSunset"),
    VICE_OCEAN("vice-ocean", "Vice океан", "Vice ocean", true, CvTheme.VICE_NIGHT, false, true, CvSkinFx.MOON,
        longArrayOf(0xFF010814, 0xFF04203D, 0xFF073B5C, 0xFF0B5F7A, 0xFF1F9AA3, 0xFF5FD8CF), CvSkinScene("cv_skin_scene_vice_ocean", "skins-art/vice-ocean.webp", 1600, 900), 0.624f, 0.44f,
        0xFF19E3C8, 0xFF3FA9FF, 0xE0041A2E, longArrayOf(0xFF19E3C8, 0xFF3FA9FF, 0xFF7C5CFF), 0xFFE8FBFF, 0xFFA9D6E0, "CvSkinOcean"),
    VICE_NOIR("vice-noir", "Неон-нуар", "Neon noir", true, CvTheme.VICE_NIGHT, false, true, CvSkinFx.RAIN,
        longArrayOf(0xFF020106, 0xFF06040F, 0xFF0D0820, 0xFF1E0B33, 0xFF3A0D3F, 0xFF6E1240), CvSkinScene("cv_skin_scene_vice_noir", "skins-art/vice-noir.webp", 1600, 900), 0.624f, 0.44f,
        0xFFFF2E63, 0xFF00E5FF, 0xE607060C, longArrayOf(0xFFFF2E63, 0xFFF4C552, 0xFF00E5FF), 0xFFF4F1FA, 0xFFB7AFC9, "CvSkinNoir"),
    VICE_TROPICS("vice-tropics", "Тропики", "Tropics", true, CvTheme.VICE_DAY, false, false, CvSkinFx.PETALS,
        longArrayOf(0xFF19B6E8, 0xFF5FD6EE, 0xFFB8F0E8, 0xFFFFF0C8), CvSkinScene("cv_skin_scene_vice_tropics", "skins-art/vice-tropics.webp", 1600, 900), 0.81f, 0.37f,
        0xFFFF4F8B, 0xFF14B88A, 0xEBFFFDF6, longArrayOf(0xFF14B88A, 0xFFFF7BB0, 0xFFFFD45E), 0xFF0F2A22, 0xFF4C6A5E, "CvSkinTropics"),
    VICE_XMAS_NIGHT("vice-xmas-night", "Vice: новогодняя ночь", "Vice: New Year night", true, CvTheme.VICE_NIGHT, true, true, CvSkinFx.STARS,
        longArrayOf(0xFF07041C, 0xFF1A0B4A, 0xFF3A0F5E), CvSkinScene("cv_xmas_scene_vice_night", "xmas-art/scene-vice-night.webp", 1600, 600), 0.86f, 0.3f,
        0xFFFF2E63, 0xFF18E08A, 0xE0140A33, longArrayOf(0xFFFF2E63, 0xFFFFC83D, 0xFF18E08A), 0xFFF5ECFF, 0xFFC9B6E8, "CvSkinViceXmasNight"),
    VICE_XMAS_DAY("vice-xmas-day", "Vice: новогодний день", "Vice: New Year day", true, CvTheme.VICE_DAY, true, false, CvSkinFx.NONE,
        longArrayOf(0xFF0FB4FF, 0xFF7FE3FF, 0xFFFFF3E2), CvSkinScene("cv_xmas_scene_vice_day", "xmas-art/scene-vice-day.webp", 1600, 600), 0.86f, 0.3f,
        0xFFD01E3A, 0xFF0C7F45, 0xEBFFFBF4, longArrayOf(0xFFD01E3A, 0xFFFFC83D, 0xFF0C7F45), 0xFF1A0A33, 0xFF5A4A7A, "CvSkinViceXmasDay"),
    MATRIX("dark", "Тёмная · Матрица", "Dark · Matrix", false, CvTheme.DARK, false, true, CvSkinFx.MATRIX,
        longArrayOf(0xFF000301, 0xFF010804, 0xFF031209, 0xFF041A0D), null, 1f, 0f,
        0xFF2CAF08, 0xFF4DDF30, 0xE6020B05, longArrayOf(0xFF1F7A12, 0xFF4DDF30, 0xFF1F7A12), 0xFFDDFFD4, 0xFF8FC98A, "CvSkinMatrix"),
    RPG("ff7", "Классика RPG", "Classic RPG", false, CvTheme.FF7, false, true, CvSkinFx.LIFESTREAM,
        longArrayOf(0xFF02040F, 0xFF050A24, 0xFF08113A, 0xFF0B1850), null, 1f, 0f,
        0xFF7FD1FF, 0xFF7CFFCB, 0xF0101F6E, longArrayOf(0xFFE2E6F1, 0xFF969CB2, 0xFFE2E6F1), 0xFFF2F4FA, 0xFFA9B6DD, null),
    XMAS_NIGHT("xmas-night", "Новогодняя ночь", "New Year night", false, CvTheme.DARK, true, true, CvSkinFx.STARS,
        longArrayOf(0xFF050A1C, 0xFF0A1A3A, 0xFF12305A), CvSkinScene("cv_xmas_scene_cloud_night", "xmas-art/scene-cloud-night.webp", 1600, 600), 0.86f, 0.3f,
        0xFFFF4D63, 0xFFF4C552, 0xE00B1730, longArrayOf(0xFFD02840, 0xFFF4C552, 0xFF16704A), 0xFFEEF4FF, 0xFFAFC0DD, "CvSkinXmasNight"),
    XMAS_DAY("xmas-day", "Новогодний день", "New Year day", false, CvTheme.LIGHT, true, false, CvSkinFx.NONE,
        longArrayOf(0xFFCFE3FF, 0xFFE9F2FF, 0xFFFFFFFF), CvSkinScene("cv_xmas_scene_cloud_day", "xmas-art/scene-cloud-day.webp", 1600, 600), 0.86f, 0.3f,
        0xFFC21F38, 0xFF16704A, 0xF0FFFFFF, longArrayOf(0xFFC21F38, 0xFFF4C552, 0xFF16704A), 0xFF10203A, 0xFF4A5A78, "CvSkinXmasDay");
    // </skins>

    fun title(russian: Boolean) = if (russian) ru else en

    /** Линия Vice (значок, имена программ) — по базовой теме. */
    val vice: Boolean get() = base.vice

    /** Свой вид поверх базовой темы (у Vice ночь, Vice день и «Классики RPG» — вид самого набора). */
    val own: Boolean get() = overlay != null

    /** Текст и фон кнопки с акцентом. */
    val onAccent: Long get() = if (dark) 0xFF0B0616 else 0xFFFFFFFF

    companion object {
        val ORDER: List<CvSkin> = values().toList()
        /** Порядок в списке: Vice, затем классические (Cloud). */
        val VICE: List<CvSkin> = ORDER.filter { it.viceGroup }
        val CLASSIC: List<CvSkin> = ORDER.filter { !it.viceGroup }

        fun byId(id: String?): CvSkin? = ORDER.firstOrNull { it.id == id }

        /** Тема по базовой теме и празднику — когда своей темы оформления нет (старая версия, модуль старого хоста). */
        fun of(t: CvTheme, xmas: Boolean): CvSkin = when (t) {
            CvTheme.VICE_NIGHT -> if (xmas) VICE_XMAS_NIGHT else VICE_NIGHT
            CvTheme.VICE_DAY -> if (xmas) VICE_XMAS_DAY else VICE_DAY
            CvTheme.FF7 -> if (xmas) XMAS_NIGHT else RPG
            CvTheme.DARK -> if (xmas) XMAS_NIGHT else MATRIX
            CvTheme.LIGHT -> if (xmas) XMAS_DAY else VICE_DAY
        }

        /** Сохранённая тема, если она ещё сходится с базовой темой и праздником; иначе — по ним. */
        fun resolve(savedId: String?, theme: CvTheme, xmas: Boolean): CvSkin =
            byId(savedId)?.takeIf { it.base == theme && it.xmas == xmas } ?: of(theme, xmas)

        /**
         * Тема для программы [me]: хоста, если это модуль (и она сходится с темой и праздником, которые модуль уже взял
         * у хоста), иначе своя сохранённая [saved], иначе — по теме и празднику.
         */
        fun current(me: String, saved: String?, theme: CvTheme, xmas: Boolean): CvSkin {
            val host = CvHostSkin.resolve(me, null)
            if (host != null && host.base == theme && host.xmas == xmas) return host
            return resolve(saved, theme, xmas)
        }
    }
}

/** Тема оформления хоста для модулей этого процесса (как CvHostTheme). Менять — из главного потока. */
object CvHostSkin {
    /** Intent-extra с id темы оформления хоста (String). */
    const val EXTRA = "cv_skin"
    /** Параметр адреса для WebView и <iframe>. */
    const val PARAM = "cv_skin"

    @Volatile
    var owner: String? = null
        private set
    @Volatile
    private var skin: CvSkin? = null
    @Volatile
    private var followed: CvSkin? = null
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    /** Программа [me] объявляет свою тему. Хост — первый объявивший (Application); чужих потом не слушаем. */
    fun set(me: String, s: CvSkin) {
        if (owner != null && owner != me) return
        owner = me
        if (skin == s) return
        skin = s
        fire()
    }

    /** Экран открыло другое наше приложение в своей теме; null — снова своя. */
    fun follow(s: CvSkin?) {
        if (followed == s) return
        followed = s
        fire()
    }

    fun hosted(me: String): Boolean = followed != null || (owner != null && owner != me)

    /** Тема хоста для [me], если это модуль, иначе [own]. */
    fun resolve(me: String, own: CvSkin?): CvSkin? = followed ?: (if (owner != null && owner != me) skin else null) ?: own

    private fun fire() { for (l in listeners) l() }

    fun onChange(fn: () -> Unit): () -> Unit {
        listeners.add(fn)
        return { listeners.remove(fn) }
    }

    /** Адрес модуля с темой оформления (прежнее значение параметра заменяется). */
    fun withSkin(url: String, s: CvSkin): String = param(url, PARAM, s.id)

    /** Вся тема хоста в адресе модуля: cv_theme, cv_season и cv_skin. */
    fun withAll(url: String, s: CvSkin): String =
        withSkin(param(CvHostTheme.withTheme(url, s.base), CvSeason.PARAM, if (s.xmas) "xmas" else "none"), s)

    private fun param(url: String, name: String, value: String): String {
        val hash = url.indexOf('#').let { if (it < 0) "" else url.substring(it) }
        var base = if (hash.isEmpty()) url else url.substring(0, url.length - hash.length)
        base = base.replace(Regex("([?&])$name=[^&]*&?")) { it.groupValues[1] }.trimEnd('&', '?')
        return base + (if ('?' in base) '&' else '?') + name + "=" + value + hash
    }

    /** Сменить тему открытой страницы (WebView.evaluateJavascript): тема, праздник и тема оформления. */
    fun js(s: CvSkin): String =
        "window.CvSkins?CvSkins.follow('${s.id}'):(window.CvTheme&&CvTheme.follow('${s.base.id}'),window.CvSeason&&CvSeason.follow('${if (s.xmas) "xmas" else "none"}'))"
}

// ── фон: небо, движение, сцена ──

/** Чем рисовать фон темы: Compose, Canvas Android, Compose Desktop. Цвета — ARGB. Координаты — пиксели. */
interface CvSkinPen {
    val width: Float
    val height: Float
    val density: Float

    /** Прямоугольник одним цветом. */
    fun rect(left: Float, top: Float, right: Float, bottom: Float, argb: Int)
    /** Небо: прямоугольник 0..[bottom], вертикальный градиент [colors] от 0 до [gradientEnd] (равные доли). */
    fun skyRect(bottom: Float, gradientEnd: Float, colors: IntArray)
    /** Весь экран, градиент слева направо (равные доли). */
    fun hGradient(colors: IntArray)
    fun circle(cx: Float, cy: Float, r: Float, argb: Int)
    /** Круг радиальным градиентом [argb] → прозрачный (0x00000000). */
    fun glow(cx: Float, cy: Float, r: Float, argb: Int)
    /** Отрезок с круглыми концами. */
    fun line(x1: Float, y1: Float, x2: Float, y2: Float, width: Float, argb: Int)
    /** Отрезок с круглыми концами и градиентом вдоль него: [from] в (x1,y1), [to] в (x2,y2). */
    fun fadeLine(x1: Float, y1: Float, x2: Float, y2: Float, width: Float, from: Int, to: Int)
    /** Овал в прямоугольнике, повёрнутый на [degrees] вокруг (px, py). */
    fun oval(left: Float, top: Float, w: Float, h: Float, argb: Int, degrees: Float = 0f, px: Float = 0f, py: Float = 0f)
    /** Птица: ломаная из двух квадратичных кривых (x0,y0)→(c1)→(x1,y1)→(c2)→(x2,y2), линия с круглыми концами. */
    fun wing(x0: Float, y0: Float, c1x: Float, c1y: Float, x1: Float, y1: Float, c2x: Float, c2y: Float, x2: Float, y2: Float, width: Float, argb: Int)
    /** Полоса: ломаная по [n] точкам, затем до низа экрана; заливка вертикальным градиентом [top]→[bottom] от gTop до gBottom. */
    fun band(xs: FloatArray, ys: FloatArray, n: Int, gTop: Float, gBottom: Float, top: Int, bottom: Int)
    /** Один знак моноширинным шрифтом; [baseline] — линия шрифта. */
    fun glyph(chars: CharArray, index: Int, x: Float, baseline: Float, sizePx: Float, argb: Int)
}

/** Где лежит картинка: по высоте доли экрана (лишнее по бокам обрезается), на широком экране — по ширине. */
class CvSkinGeom(val top: Float, val h: Float, val scale: Float, val horizon: Float) {
    /** Какую часть картинки (srcX, ширина) класть на всю ширину экрана. */
    fun srcX(imgW: Int, screenW: Float): Int = ((imgW - srcW(imgW, screenW)) / 2f).toInt()
    fun srcW(imgW: Int, screenW: Float): Float = min(imgW.toFloat(), screenW / scale)
}

/** Заранее разбросанные частицы темы (одно и то же место при каждом показе). */
class CvSkinParts(skin: CvSkin) {
    private val r = Random(skin.id.hashCode())
    val stars = FloatArray(90 * 4) { r.nextFloat() }          // x, y, размер, фаза
    val clouds = FloatArray(6 * 4) { r.nextFloat() }          // y, скорость, размер, сдвиг
    val birds = FloatArray(5 * 4) { r.nextFloat() }
    val drops = FloatArray(110 * 3) { r.nextFloat() }         // x, сдвиг, длина
    val petals = FloatArray(22 * 4) { r.nextFloat() }
    val columns = FloatArray(40 * 3) { r.nextFloat() }        // скорость, сдвиг, набор знаков
    val motes = FloatArray(46 * 4) { r.nextFloat() }
    val glyphs = "01アイウエオカキクケコサシスセソタチツテトナニヌネノハヒフヘホ7Z42ΞΣΛ".toCharArray()
    internal val bandX = FloatArray(32)
    internal val bandY = FloatArray(32)
}

/**
 * Небо, движение и место сцены — формулы фона темы (как в Vice Me 2.0.2+). Движение лёгкое (≤ ~25 кадров/с, сотни
 * штрихов), частицы — по формуле от времени [t] в секундах, без выделения памяти на кадр. Слои снизу вверх:
 * [sky] → [back] → картинка ([geom]) → [front] (только если [hasFront]).
 */
object CvSkinSky {
    /** Есть ли движение у темы. */
    fun moving(s: CvSkin): Boolean = s.fx != CvSkinFx.NONE

    /** Есть ли слой перед картинкой (дорожка луны, дождь и неон, лепестки). */
    fun hasFront(s: CvSkin): Boolean = s.fx == CvSkinFx.MOON || s.fx == CvSkinFx.RAIN || s.fx == CvSkinFx.PETALS

    /** Место картинки; [imgW]/[imgH] = 0 — картинки нет (не загрузилась или у темы её нет). */
    fun geom(s: CvSkin, imgW: Int, imgH: Int, w: Float, h: Float): CvSkinGeom {
        if (imgW <= 0 || imgH <= 0 || s.sceneHeight <= 0f) return CvSkinGeom(h, 0f, 1f, h)
        var sh = h * s.sceneHeight
        var scale = sh / imgH
        if (imgW * scale < w) {
            scale = w / imgW
            sh = imgH * scale
        }
        val top = h - sh
        return CvSkinGeom(top, sh, scale, top + sh * s.horizon)
    }

    /** Небо до горизонта картинки и цвет его низа ниже. */
    fun sky(p: CvSkinPen, s: CvSkin, g: CvSkinGeom) {
        val c = IntArray(s.sky.size) { s.sky[it].toInt() }
        p.skyRect(g.horizon, max(1f, g.horizon), c)
        if (g.horizon < p.height) p.rect(0f, g.horizon, p.width, p.height, c.last())
    }

    /** За картинкой: звёзды, облака, птицы, свечение солнца/луны, цифровой дождь, поток света. */
    fun back(p: CvSkinPen, s: CvSkin, parts: CvSkinParts, t: Float, g: CvSkinGeom) {
        when (s.fx) {
            CvSkinFx.SYNTH -> { stars(p, parts, t, g.horizon, 0.9f); glow(p, s, g.top, g.h, t, 0.62f); shooting(p, t, g.horizon, 0xFFFF2BD6, 0xFF00E5FF) }
            CvSkinFx.CLOUDS -> clouds(p, parts, t, g.horizon)
            CvSkinFx.BIRDS -> { stars(p, parts, t, g.horizon * 0.55f, 0.45f); glow(p, s, g.top, g.h, t, 0.66f); birds(p, parts, t, g.horizon) }
            CvSkinFx.MOON -> { stars(p, parts, t, g.horizon, 1f); glow(p, s, g.top, g.h, t, 0.62f, 0xFFBFE9F7) }
            CvSkinFx.RAIN -> stars(p, parts, t, g.horizon * 0.6f, 0.35f)
            CvSkinFx.PETALS -> clouds(p, parts, t, g.horizon)
            CvSkinFx.STARS -> stars(p, parts, t, g.horizon, 0.9f)
            CvSkinFx.MATRIX -> { stars(p, parts, t, p.height, 0.5f, 0xFF8FFF7A); digitalRain(p, parts, t); shooting(p, t, p.height * 0.7f, 0xFF2CAF08, 0xFF4DDF30) }
            CvSkinFx.LIFESTREAM -> lifestream(p, parts, t)
            CvSkinFx.NONE -> {}
        }
    }

    /** Перед картинкой: дорожка луны, дождь и неон, лепестки. */
    fun front(p: CvSkinPen, s: CvSkin, parts: CvSkinParts, t: Float, g: CvSkinGeom) {
        when (s.fx) {
            CvSkinFx.MOON -> moonPath(p, t, g.horizon, g.h)
            CvSkinFx.RAIN -> { rain(p, parts, t); neon(p, t) }
            CvSkinFx.PETALS -> petals(p, parts, t)
            else -> {}
        }
    }

    /** Цвет с прозрачностью [alpha] (0..1), с округлением — как Compose Color.copy(alpha). */
    fun a(argb: Long, alpha: Float): Int = ((alpha.coerceIn(0f, 1f) * 255f + 0.5f).toInt() shl 24) or (argb.toInt() and 0xFFFFFF)

    /** То же без округления — как Color.argb((a * 255).toInt(), …) у знаков цифрового дождя. */
    private fun at(argb: Long, alpha: Float): Int = ((alpha.coerceIn(0f, 1f) * 255f).toInt() shl 24) or (argb.toInt() and 0xFFFFFF)

    private fun wave(t: Float, speed: Float, phase: Float) = 0.5f + 0.5f * sin(t * speed + phase * 2f * PI.toFloat())

    private fun stars(p: CvSkinPen, parts: CvSkinParts, t: Float, bottom: Float, strength: Float, color: Long = 0xFFFFFFFF) {
        val n = parts.stars.size / 4
        val d = p.density
        val st = parts.stars
        for (i in 0 until n) {
            val x = st[i * 4] * p.width
            val y = st[i * 4 + 1] * bottom * 0.92f
            val sz = (0.5f + st[i * 4 + 2] * 1.3f) * d
            val al = strength * (0.25f + 0.75f * wave(t, 0.8f + st[i * 4 + 2] * 2.2f, st[i * 4 + 3])) * (1f - y / max(1f, bottom) * 0.6f)
            p.circle(x, y, sz, a(color, al))
        }
    }

    /** Свечение вокруг солнца/луны картинки (центр по ширине, [at] — доля высоты картинки). */
    private fun glow(p: CvSkinPen, s: CvSkin, sceneTop: Float, h: Float, t: Float, at: Float, color: Long = 0xFFFF7A3D) {
        if (h <= 0f) return
        val cx = p.width / 2f
        val cy = sceneTop + h * at * s.horizon
        val r = h * 0.55f
        val al = 0.16f + 0.10f * wave(t, 0.6f, 0f)
        p.glow(cx, cy, r, a(color, al))
    }

    /** Падающая звезда раз в несколько секунд: голова и хвост. */
    private fun shooting(p: CvSkinPen, t: Float, bottom: Float, head: Long, tail: Long) {
        val period = 6.5f
        val k = floor(t / period).toInt()
        val f = (t - k * period) / 1.1f
        if (f > 1f) return
        val rx = abs(sin(k * 12.9898f)) % 1f
        val ry = abs(sin(k * 78.233f)) % 1f
        val sx = p.width * (0.15f + rx * 0.8f)
        val sy = bottom * (0.05f + ry * 0.45f)
        val len = p.width * 0.35f
        val hx = sx - len * f
        val hy = sy + len * 0.45f * f
        val al = if (f < 0.8f) 1f else (1f - f) / 0.2f
        p.fadeLine(hx + len * 0.35f, hy - len * 0.16f, hx, hy, 2.2f * p.density, a(tail, 0f), a(tail, 0.8f * al))
        p.circle(hx, hy, 2.4f * p.density, a(head, al))
    }

    private fun clouds(p: CvSkinPen, parts: CvSkinParts, t: Float, horizon: Float) {
        val n = parts.clouds.size / 4
        val cl = parts.clouds
        // непрозрачный почти белый: у полупрозрачных кругов на стыках видны швы
        val c = 0xFFF7FCFF.toInt()
        val shade = 0xFFDDEFFA.toInt()
        val d = p.density
        for (i in 0 until n) {
            // ниже строки вкладок и заголовка, выше картинки
            val y = horizon * (0.22f + cl[i * 4] * 0.42f)
            val v = (6f + cl[i * 4 + 1] * 10f) * d
            val s = (13f + cl[i * 4 + 2] * 17f) * d
            val span = p.width + s * 6f
            val x = ((cl[i * 4 + 3] * span + t * v) % span) - s * 3f
            p.oval(x - s * 0.2f, y - s * 0.05f, s * 3.2f, s * 1.05f, shade)
            p.oval(x - s * 0.2f, y - s * 0.25f, s * 3.2f, s * 1.05f, c)
            p.circle(x + s * 0.6f, y - s * 0.3f, s * 0.75f, c)
            p.circle(x + s * 1.5f, y - s * 0.55f, s, c)
            p.circle(x + s * 2.35f, y - s * 0.25f, s * 0.7f, c)
        }
    }

    private fun birds(p: CvSkinPen, parts: CvSkinParts, t: Float, horizon: Float) {
        val n = parts.birds.size / 4
        val b = parts.birds
        val c = a(0xFF2A0A33, 0.75f)
        val d = p.density
        for (i in 0 until n) {
            val y = horizon * (0.25f + b[i * 4] * 0.45f) + sin(t * 0.7f + i) * 6f * d
            val v = (14f + b[i * 4 + 1] * 12f) * d
            val s = (7f + b[i * 4 + 2] * 6f) * d
            val span = p.width + s * 8f
            val x = p.width + s * 4f - ((b[i * 4 + 3] * span + t * v) % span)
            val flap = sin(t * (5f + i)) * 0.5f * s
            p.wing(x - s, y - flap, x - s * 0.4f, y - s * 0.3f, x, y, x + s * 0.4f, y - s * 0.3f, x + s, y - flap, 1.8f * d, c)
        }
    }

    /** Лунная дорожка на воде: короткие блики под луной. */
    private fun moonPath(p: CvSkinPen, t: Float, horizon: Float, h: Float) {
        if (h <= 0f) return
        val cx = p.width / 2f
        for (k in 0 until 12) {
            val y = horizon + (p.height - horizon) * (0.04f + k * 0.075f)
            if (y > p.height) break
            val w = p.width * (0.18f - k * 0.008f) * (0.6f + 0.4f * wave(t, 1.3f + k * 0.2f, k * 0.17f))
            val al = 0.18f + 0.22f * wave(t, 2f + k * 0.3f, k * 0.31f)
            p.line(cx - w / 2, y, cx + w / 2, y, 2f * p.density, a(0xFFE6F7FF, al))
        }
    }

    private fun rain(p: CvSkinPen, parts: CvSkinParts, t: Float) {
        val n = parts.drops.size / 3
        val dr = parts.drops
        val slant = 0.18f
        val d = p.density
        for (i in 0 until n) {
            val len = (14f + dr[i * 3 + 2] * 22f) * d
            val v = p.height * (0.9f + dr[i * 3 + 2] * 0.6f)
            val y = ((dr[i * 3 + 1] * p.height + t * v) % (p.height + len)) - len
            val x = dr[i * 3] * (p.width + p.height * slant) - y * slant
            p.line(x, y, x - len * slant, y + len, 1.2f * d, a(0xFFBFE9FF, 0.16f + dr[i * 3 + 2] * 0.14f))
        }
    }

    /** Неон: неровное мерцание розового и голубого по краям, изредка — далёкая вспышка. */
    private fun neon(p: CvSkinPen, t: Float) {
        val flick = if (sin(t * 23f) > 0.93f) 0.4f else 1f
        val al = (0.06f + 0.04f * wave(t, 1.7f, 0.2f)) * flick
        p.hGradient(intArrayOf(a(0xFFFF2E63, al), 0, 0, a(0xFF00E5FF, al)))
        val k = t % 17f
        if (k < 0.12f || (k > 0.22f && k < 0.3f)) p.rect(0f, 0f, p.width, p.height, a(0xFFFFFFFF, 0.10f))
    }

    private fun petals(p: CvSkinPen, parts: CvSkinParts, t: Float) {
        val n = parts.petals.size / 4
        val pe = parts.petals
        val d = p.density
        for (i in 0 until n) {
            val v = (22f + pe[i * 4 + 1] * 26f) * d
            val s = (4f + pe[i * 4 + 2] * 4f) * d
            val y = ((pe[i * 4 + 3] * p.height + t * v) % (p.height + s * 4)) - s * 2
            val x = pe[i * 4] * p.width + sin(t * 0.9f + i) * 24f * d
            val c = if (i % 3 == 0) 0xFFFFD45E else if (i % 3 == 1) 0xFFFF7BB0 else 0xFFFF3E7F
            p.oval(x - s, y - s * 0.55f, s * 2, s * 1.1f, a(c, 0.85f), t * 60f * (if (i % 2 == 0) 1f else -1f) + i * 40f, x, y)
        }
    }

    /** Цифровой дождь: колонки знаков, яркая голова и гаснущий хвост (тёмная тема — как главная тёмная кабинета). */
    private fun digitalRain(p: CvSkinPen, parts: CvSkinParts, t: Float) {
        val d = p.density
        val step = 18f * d
        val cols = min(parts.columns.size / 3, (p.width / step).toInt() + 1)
        val size = 13f * d
        val trail = 14
        val co = parts.columns
        for (c in 0 until cols) {
            val v = (40f + co[c * 3] * 70f) * d
            val span = p.height + trail * step
            val head = (co[c * 3 + 1] * span + t * v) % span
            val x = c * step + step * 0.2f
            for (k in 0 until trail) {
                val y = head - k * step
                if (y < -step || y > p.height + step) continue
                val gi = ((co[c * 3 + 2] * 997).toInt() + k * 7 + floor(t * 3f + c).toInt()) % parts.glyphs.size
                val al = if (k == 0) 0.55f else 0.22f * (1f - k / trail.toFloat())
                val argb = if (k == 0) at(0xFFC8FFBE, al) else at(0xFF2CAF08, al)
                p.glyph(parts.glyphs, gi, x, y, size, argb)
            }
        }
    }

    /** «Классика RPG»: поднимающиеся зелёные огоньки и широкая светящаяся волна — поток света старых RPG. */
    private fun lifestream(p: CvSkinPen, parts: CvSkinParts, t: Float) {
        val h = p.height
        val w = p.width
        for (layer in 0 until 2) {
            val y0 = h * (0.62f + layer * 0.12f)
            var n = 0
            parts.bandX[n] = 0f; parts.bandY[n] = y0; n++
            var x = 0f
            while (x <= w && n < parts.bandX.size) {
                parts.bandX[n] = x
                parts.bandY[n] = y0 + sin(x / w * 3f * PI.toFloat() + t * (0.25f + layer * 0.12f)) * h * 0.05f
                n++
                x += w / 24f
            }
            p.band(parts.bandX, parts.bandY, n, y0 - h * 0.05f, h, a(0xFF7CFFCB, 0.10f - layer * 0.03f), a(0xFF0E8F8F, 0.02f))
        }
        val n = parts.motes.size / 4
        val m = parts.motes
        val d = p.density
        for (i in 0 until n) {
            val v = (10f + m[i * 4 + 1] * 22f) * d
            val r = (1.2f + m[i * 4 + 2] * 2.6f) * d
            val y = h - ((m[i * 4 + 3] * h + t * v) % (h * 0.8f))
            val x = m[i * 4] * w + sin(t * 0.6f + i * 1.7f) * 18f * d
            val al = 0.25f + 0.5f * wave(t, 1.1f + m[i * 4 + 2], m[i * 4])
            val c = if (i % 4 == 0) 0xFF9DFFEA else 0xFF7CFFCB
            p.glow(x, y, r * 4f, a(c, al))
            p.circle(x, y, r * 0.6f, a(c, min(1f, al + 0.2f)))
        }
    }
}
