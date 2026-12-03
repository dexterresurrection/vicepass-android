// Праздник «Новый год и Рождество» (cv-xmas): выбор, хост и модули, новогодние пункты списка тем, набор значков.
// Без android.* и Compose — общее для View, Compose и Desktop. Те же правила, что в web/cv-xmas.js, web/cv-theme.js и XMAS.md.
//
// Праздник — это новогодние ТЕМЫ в общем списке тем (CvThemeChoice): «Новогодняя ночь», «Новогодний день»,
// «Vice: новогодняя ночь», «Vice: новогодний день». Внутри — базовая тема (CvTheme) + праздник вкл (CvSeason.mode = ON).
// Дат нет: что человек выбрал, то и стоит; новый человек — OFF; сохранённое раньше "auto" читается как OFF.
// Отдельно fx — анимации (снег, мигание гирлянды, салют); их ещё глушат система (анимации выключены, энергосбережение) —
// это проверяет CvXmasViews/CvXmas, здесь только выбор человека.
// Программа хранит выбор сама (рядом с темой):
//   CvSeason.load(mode = prefs.getString("cv_season", "off"), fx = prefs.getBoolean("cv_season_fx", true))
//   CvSeason.onChange { prefs.edit().putString("cv_season", CvSeason.mode.id).putBoolean("cv_season_fx", CvSeason.fx).apply() }
// Выбор из списка тем: CvThemeChoice.pick(choice, theme, allowed) { сохранить и применить тему } — ставит и праздник.
// Значок программы: CvSeason.iconSet(theme) / CvSeason.onIconChange(...); ярлык запуска на Android — view/CvLauncherIcon.kt.
// Хост и модули (как у тем, CvThemes.kt): модуль этого процесса просто читает CvSeason.active(); экран, который открыло
// другое наше приложение, — CvSeason.follow(intent.getStringExtra(CvSeason.EXTRA)); WebView — ?cv_season= в адресе
// (CvSeason.withSeason) и при смене evaluateJavascript(CvSeason.js()).
package uk.zjd.cvdesign

import java.util.Calendar
import java.util.concurrent.CopyOnWriteArrayList

enum class CvSeasonMode(val id: String, val ru: String, val en: String) {
    ON("on", "Вкл", "On"), OFF("off", "Выкл", "Off");

    fun title(russian: Boolean) = if (russian) ru else en

    companion object {
        /** "on" (и "xmas") — ON; прежнее "auto" (режим по датам, его больше нет), null и всё прочее — OFF. */
        fun byId(id: String?): CvSeasonMode = if (id == "on" || id == "xmas") ON else OFF

        /** Устарело: режима «Авто» больше нет — праздник выбирают как тему. Оставлено, чтобы старый код собирался. */
        @Deprecated("Режима «Авто» больше нет: праздник — новогодние темы на выбор", ReplaceWith("CvSeasonMode.OFF"))
        val AUTO: CvSeasonMode get() = OFF
    }
}

object CvSeason {
    /** Intent-extra и параметр адреса: "xmas" | "none". */
    const val EXTRA = "cv_season"
    const val PARAM = "cv_season"

    @Volatile
    var mode: CvSeasonMode = CvSeasonMode.OFF
        private set
    @Volatile
    var fx: Boolean = true
        private set
    /** Система просит меньше движения (Android: анимации выключены, энергосбережение). Ставит CvXmasViews.install
     *  или программа сама: CvSeason.systemStill = { CvXmasViews.systemStill(context) }. */
    @Volatile
    var systemStill: () -> Boolean = { false }
    /** Слабое устройство: снега меньше, кадров реже. */
    @Volatile
    var lowEnd: Boolean = false

    /** Можно ли сейчас анимировать снег и огоньки. */
    fun animate(): Boolean = fx && !systemStill()

    /** Праздник хоста (модуль в чужой программе); null — свой выбор. */
    @Volatile
    private var host: Boolean? = null
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    /** Устарело: праздник больше не включается по датам — всегда false. */
    @Deprecated("Праздник — новогодние темы на выбор, дат нет", ReplaceWith("false"))
    fun inSeasonNow(): Boolean = false

    /** Праздник сейчас на экране (свой выбор или, в модуле, хоста). */
    fun active(): Boolean = host ?: (mode == CvSeasonMode.ON)

    /** Праздник выбрал сам человек в этой программе (без учёта хоста) — для значка программы. */
    fun chosen(): Boolean = mode == CvSeasonMode.ON

    fun hosted(): Boolean = host != null

    /** Набор значков для темы программы [theme]: линия темы × выбранный праздник. */
    fun iconSet(theme: CvTheme): CvIconSet = CvIconSet.of(theme, chosen())

    /** Значок по теме: [fn] сразу и потом при каждой смене набора. Тема читается из [theme] при смене праздника
     *  (CvSeason) и темы хоста (CvHostTheme.set); сменили тему иначе — CvSeason.fire(). Тема и праздник, сменённые
     *  одним выбором (CvThemeChoice.pick, CvSeason.batch), дают один вызов — с итоговым набором. Вернёт отписку. */
    fun onIconChange(theme: () -> CvTheme, fn: (CvIconSet) -> Unit): () -> Unit {
        var last: CvIconSet? = null
        val now: () -> Unit = {
            val s = iconSet(theme())
            if (s != last) {
                last = s
                fn(s)
            }
        }
        val check: () -> Unit = { if (batchDepth == 0) now() }
        now()
        iconChecks += now
        val a = onChange(check)
        val b = CvHostTheme.onChange(check)
        return { a(); b(); iconChecks -= now }
    }

    private val iconChecks = CopyOnWriteArrayList<() -> Unit>()
    @Volatile
    private var batchDepth = 0

    /** Несколько смен разом (тема + праздник): подписчики onIconChange узнают итог один раз, после [block]. */
    fun <T> batch(block: () -> T): T {
        batchDepth++
        try {
            return block()
        } finally {
            if (--batchDepth == 0) for (c in iconChecks) c()
        }
    }

    /** Сохранённый выбор при старте программы (без уведомлений). null и прежнее "auto" — OFF. */
    fun load(mode: String?, fx: Boolean = true) {
        this.mode = CvSeasonMode.byId(mode)
        this.fx = fx
    }

    /** Выбор человека. В модуле праздник задаёт хост — тогда ничего не делает. */
    fun set(m: CvSeasonMode) {
        if (host != null || m == mode) return
        mode = m
        fire()
    }

    fun setFx(on: Boolean) {
        if (fx == on) return
        fx = on
        fire()
    }

    /** Модуль: праздник как у хоста ("xmas" | "none" | true | false); null — снова свой. */
    fun follow(v: Any?) {
        val t = when (v) {
            "xmas", true -> true
            "none", false -> false
            else -> null
        }
        if (t == host) return
        host = t
        fire()
    }

    fun hostValue(): String = if (active()) "xmas" else "none"

    fun withSeason(url: String): String {
        val h = url.indexOf('#')
        val hash = if (h < 0) "" else url.substring(h)
        var base = if (h < 0) url else url.substring(0, h)
        base = base.replace(Regex("([?&])$PARAM=[^&]*&?"), "$1").trimEnd('?', '&')
        return base + (if ('?' in base) "&" else "?") + PARAM + "=" + hostValue() + hash
    }

    /** Строка для WebView.evaluateJavascript при смене праздника в хосте. */
    fun js(): String = "window.CvSeason&&CvSeason.follow('${hostValue()}')"

    /** Подписка; возвращает отписку. Вызывается в потоке, где сменили выбор (обычно главный). */
    fun onChange(l: () -> Unit): () -> Unit {
        listeners += l
        return { listeners -= l }
    }

    fun fire() {
        for (l in listeners) l()
    }

    fun title(russian: Boolean) = if (russian) "Новогодняя тема" else "New Year theme"
    fun fxTitle(russian: Boolean) = if (russian) "Снег и огоньки" else "Snow and lights"

    /** «Вкл» / «Выкл» — для строки настроек. */
    fun label(russian: Boolean): String = mode.title(russian)

    /** Поздравление: текст по дате (сам праздник даты не включают). */
    fun greeting(russian: Boolean, c: Calendar = Calendar.getInstance()): String {
        val m = c.get(Calendar.MONTH) + 1
        val d = c.get(Calendar.DAY_OF_MONTH)
        return when {
            m == 1 && d <= 2 -> if (russian) "С Новым годом! Пусть всё задуманное сбудется ✨" else "Happy New Year! ✨"
            m == 1 && d in 6..8 -> if (russian) "С Рождеством! Тепла и уюта вашему дому 🎄" else "Merry Christmas! 🎄"
            m == 12 && d in 24..26 -> if (russian) "С Рождеством! 🎄" else "Merry Christmas! 🎄"
            m == 12 && d == 31 -> if (russian) "Сегодня Новый год! Хорошего праздника 🎆" else "New Year’s Eve! 🎆"
            else -> if (russian) "Праздничная тема включена: снег, огни и подарки 🎁" else "Holiday theme is on: snow, lights and gifts 🎁"
        }
    }

    /** Мс до полуночи 1 января, если она в ближайшие сутки; иначе null (салют в полночь). */
    fun msToNewYear(now: Calendar = Calendar.getInstance()): Long? {
        if (now.get(Calendar.MONTH) != Calendar.DECEMBER || now.get(Calendar.DAY_OF_MONTH) != 31) return null
        val ny = Calendar.getInstance().apply {
            clear()
            set(now.get(Calendar.YEAR) + 1, Calendar.JANUARY, 1, 0, 0, 0)
        }
        return (ny.timeInMillis - now.timeInMillis).takeIf { it in 0..86_400_000 }
    }
}

/**
 * Пункт списка тем: пять обычных + четыре новогодних (базовая тема + праздник). id — те же, что в web/cv-theme.js.
 * «Новогодняя ночь» — над тёмной и над «Классикой RPG» (вид «Зимняя ночь» тот же): из «Классики» остаётся «Классика».
 */
enum class CvThemeChoice(val id: String, val ru: String, val en: String, val theme: CvTheme, val xmas: Boolean, val dot: LongArray) {
    DARK("dark", "Тёмная", "Dark", CvTheme.DARK, false, longArrayOf(0xFF0E1320, 0xFF2F8CFF)),
    FF7("ff7", "Классика RPG", "Classic RPG", CvTheme.FF7, false, longArrayOf(0xFF4266C8, 0xFF101F6E)),
    VICE_NIGHT("vice-night", "Vice ночь", "Vice night", CvTheme.VICE_NIGHT, false, longArrayOf(0xFFFF2BD6, 0xFF7A1FD6, 0xFF00E5FF)),
    VICE_DAY("vice-day", "Vice день", "Vice day", CvTheme.VICE_DAY, false, longArrayOf(0xFF18C4FF, 0xFFFFF3E2, 0xFFFF6F61)),
    LIGHT("light", "Светлая", "Light", CvTheme.LIGHT, false, longArrayOf(0xFFFFFFFF, 0xFFC9D4E6)),
    XMAS_NIGHT("xmas-night", "Новогодняя ночь", "New Year night", CvTheme.DARK, true, longArrayOf(0xFF050A1C, 0xFF12305A, 0xFFD02840, 0xFFF4C552)),
    XMAS_DAY("xmas-day", "Новогодний день", "New Year day", CvTheme.LIGHT, true, longArrayOf(0xFFCFE3FF, 0xFFFFFFFF, 0xFFC21F38, 0xFF16704A)),
    VICE_XMAS_NIGHT("vice-xmas-night", "Vice: новогодняя ночь", "Vice: New Year night", CvTheme.VICE_NIGHT, true, longArrayOf(0xFF1A0B4A, 0xFFFF2E63, 0xFF18E08A, 0xFFFFC83D)),
    VICE_XMAS_DAY("vice-xmas-day", "Vice: новогодний день", "Vice: New Year day", CvTheme.VICE_DAY, true, longArrayOf(0xFF0FB4FF, 0xFFFFF3E2, 0xFFD01E3A, 0xFF0C7F45));

    fun title(russian: Boolean) = if (russian) ru else en

    /** Базовые темы, над которыми этот пункт. */
    val bases: List<CvTheme> get() = if (this == XMAS_NIGHT) listOf(CvTheme.DARK, CvTheme.FF7) else listOf(theme)

    /** Базовая тема при выборе этого пункта: нынешняя, если подходит, иначе первая разрешённая; null — программа её не знает. */
    fun baseFor(current: CvTheme?, allowed: List<CvTheme> = CvTheme.ORDER): CvTheme? =
        if (current != null && current in bases && current in allowed) current else bases.firstOrNull { it in allowed }

    companion object {
        val ORDER: List<CvThemeChoice> = values().toList()

        fun byId(id: String?): CvThemeChoice? = ORDER.firstOrNull { it.id == id }

        /** Пункт для темы и праздника. */
        fun of(theme: CvTheme, xmas: Boolean): CvThemeChoice = when (theme) {
            CvTheme.DARK -> if (xmas) XMAS_NIGHT else DARK
            CvTheme.FF7 -> if (xmas) XMAS_NIGHT else FF7
            CvTheme.VICE_NIGHT -> if (xmas) VICE_XMAS_NIGHT else VICE_NIGHT
            CvTheme.VICE_DAY -> if (xmas) VICE_XMAS_DAY else VICE_DAY
            CvTheme.LIGHT -> if (xmas) XMAS_DAY else LIGHT
        }

        /** Пункт сейчас: тема программы + праздник на экране. */
        fun current(theme: CvTheme): CvThemeChoice = of(theme, CvSeason.active())

        /** Пункты списка: разрешённые обычные, за ними новогодние (xmas = false — без них). */
        fun list(allowed: List<CvTheme> = CvTheme.ORDER, xmas: Boolean = true): List<CvThemeChoice> =
            ORDER.filter { if (it.xmas) xmas && it.baseFor(null, allowed) != null else it.theme in allowed }

        /** Следующий пункт по кругу (кнопка темы). */
        fun next(cur: CvThemeChoice, list: List<CvThemeChoice>): CvThemeChoice =
            if (list.isEmpty()) cur else list[(list.indexOf(cur) + 1) % list.size]

        /**
         * Выбор человека: новогодний пункт — праздник ON и его базовая тема, обычный — праздник OFF и эта тема.
         * [onTheme] — сохранить и применить тему (как прежний onPick); вызывается, только если тема сменилась.
         */
        fun pick(c: CvThemeChoice, current: CvTheme, allowed: List<CvTheme> = CvTheme.ORDER, onTheme: (CvTheme) -> Unit) {
            val base = if (c.xmas) c.baseFor(current, allowed) ?: return else c.theme
            CvSeason.batch {
                CvSeason.set(if (c.xmas) CvSeasonMode.ON else CvSeasonMode.OFF)
                if (base != current) onTheme(base)
            }
        }
    }
}

/**
 * Набор значков программы: линия темы (vice-night / vice-day — Vice, остальные — Cloud) × праздник.
 * key — тот же, что в вебе (CvSeason.onIconChange) и в Go (cvicon.Key): "cloud", "cloud-xmas", "vice", "vice-xmas".
 */
enum class CvIconSet(val key: String, val vice: Boolean, val festive: Boolean) {
    CLOUD("cloud", false, false), CLOUD_XMAS("cloud-xmas", false, true), VICE("vice", true, false), VICE_XMAS("vice-xmas", true, true);

    val line: String get() = if (vice) "vice" else "cloud"

    companion object {
        fun of(vice: Boolean, festive: Boolean): CvIconSet = when {
            vice && festive -> VICE_XMAS
            vice -> VICE
            festive -> CLOUD_XMAS
            else -> CLOUD
        }

        /** line: "vice" | "cloud". */
        fun of(line: String, festive: Boolean): CvIconSet = of(line == "vice", festive)

        fun of(theme: CvTheme, festive: Boolean): CvIconSet = of(theme.vice, festive)

        fun byKey(key: String?): CvIconSet? = values().firstOrNull { it.key == key }

        /** Из имеющихся у программы наборов — нужный, а если его нет — ближайший: та же линия без праздника,
         *  другая линия с тем же праздником, другая обычная. */
        fun <T> pick(have: Map<String, T>, want: CvIconSet): T? {
            val other = if (want.vice) "cloud" else "vice"
            for (k in listOf(want.key, want.line, other + (if (want.festive) "-xmas" else ""), other, "cloud")) have[k]?.let { return it }
            return have.values.firstOrNull()
        }
    }
}
