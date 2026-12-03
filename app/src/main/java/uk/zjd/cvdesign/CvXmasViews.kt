// Праздник «Новый год и Рождество» для Android View: снег, гирлянда, салют, фон-сцена, строка настроек.
// Праздник — новогодние темы в списке тем (CvThemeChoice, CvThemeButton); правила — common/CvSeason.kt и XMAS.md.
// Подключение в Application.onCreate():
//
//   CvSeason.load(prefs.getString("cv_season", "off"), prefs.getBoolean("cv_season_fx", true))   // прежнее "auto" — OFF
//   CvSeason.onChange { prefs.edit().putString("cv_season", CvSeason.mode.id).putBoolean("cv_season_fx", CvSeason.fx).apply() }
//   CvXmasViews.install(this, look = { activity -> CvLook.of(текущая тема) })
//
// В праздник каждому экрану поверх содержимого добавляется прозрачный слой: гирлянда вверху (или под anchor —
// панелью экрана), снег; касания проходят насквозь (слой их только замечает). Снег затихает через 40 с без касаний,
// не рисуется, когда экран не виден, при выключенных в системе анимациях и в режиме энергосбережения; на слабых
// устройствах (isLowRamDevice) снежинок меньше и кадров 20. Загрузчики набора в праздник — сани с оленями (SLEIGH).
package uk.zjd.cvdesign

import android.animation.ValueAnimator
import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import java.util.Calendar
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

object CvXmasViews {
    /** Тег слоя праздника на экране. */
    const val OVERLAY_TAG = "cv-xmas-overlay"
    private const val PREFS = "cv_season"

    class Options(
        /** Гирлянда; anchor — вид, из-под нижнего края которого она свисает (панель, шапка); null — верх экрана. */
        val garland: Boolean = true,
        val anchor: ((Activity) -> View?)? = null,
        val snow: Boolean = true,
        /** Экраны без праздника (плеер, звонок, ввод пароля): true — слой не ставится. */
        val skip: (Activity) -> Boolean = { false },
        /** Поздравление раз в день (Toast) и салют в полночь 1 января. */
        val greet: Boolean = true,
    )

    /** Вид праздника по виду темы: Vice ночь/день, «Классика RPG» и тёмная → зимняя ночь, светлая → снежное утро. */
    fun lookOf(ctx: Context, look: CvLook): String = when (look) {
        CvLook.VICE_NIGHT -> "vice-night"
        CvLook.VICE_DAY -> "vice-day"
        CvLook.FF7 -> "cloud-night"
        CvLook.PLAIN -> if (plainNight?.invoke(ctx) ?: ((ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES)) "cloud-night" else "cloud-day"
    }

    /** Cloud Pass (правка копии набора): тёмная ли обычная тема — у KeePassDX своя настройка яркости, не ночной режим
     *  системы; null — по системе, как в наборе. */
    @Volatile
    var plainNight: ((Context) -> Boolean)? = null

    fun palette(id: String): CvXmasPalette = when (id) {
        "cloud-day" -> CvXmasPalette.CloudDay
        "vice-night" -> CvXmasPalette.ViceNight
        "vice-day" -> CvXmasPalette.ViceDay
        else -> CvXmasPalette.CloudNight
    }

    /** Система просит меньше движения: анимации выключены или энергосбережение. */
    fun systemStill(ctx: Context): Boolean {
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager
        if (pm?.isPowerSaveMode == true) return true
        if (Build.VERSION.SDK_INT >= 26) return !ValueAnimator.areAnimatorsEnabled()
        return Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }

    private val live = LinkedHashSet<Activity>()
    private var opts = Options()
    private var lookFn: (Activity) -> CvLook = { CvLook.PLAIN }
    private val main = Handler(Looper.getMainLooper())

    /** Слой праздника на всех экранах программы (см. начало файла). */
    fun install(app: Application, look: (Activity) -> CvLook, options: Options = Options()) {
        opts = options
        lookFn = look
        CvSeason.systemStill = { systemStill(app) }
        CvSeason.lowEnd = (app.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.isLowRamDevice == true
        CvSeason.onChange { main.post { live.forEach { refresh(it) } } }
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) { live += a; refresh(a); if (opts.greet && CvSeason.active() && !CvSeason.hosted()) greetOnce(a) }
            override fun onActivityPaused(a: Activity) { overlayOf(a)?.pause() }
            override fun onActivityDestroyed(a: Activity) { live -= a }
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
        })
    }

    private fun overlayOf(a: Activity): CvXmasOverlay? =
        a.findViewById<ViewGroup>(android.R.id.content)?.findViewWithTag<View>(OVERLAY_TAG) as? CvXmasOverlay

    /** Поставить, обновить или убрать слой на экране (после смены темы или праздника). */
    fun refresh(a: Activity) {
        val content = a.findViewById<ViewGroup>(android.R.id.content) ?: return
        val cur = overlayOf(a)
        if (!CvSeason.active() || opts.skip(a)) {
            cur?.let { content.removeView(it) }
            return
        }
        val pal = palette(lookOf(a, lookFn(a)))
        val ov = cur ?: CvXmasOverlay(a).also { content.addView(it, FrameLayout.LayoutParams(-1, -1)) }
        ov.setup(pal, opts.garland, opts.snow, opts.anchor?.invoke(a))
        ov.bringToFront()
        ov.resume()
        if (opts.greet) scheduleMidnight(a)
    }

    /** Разбудить снег (например, после смены экрана внутри одной Activity). */
    fun wake(a: Activity) { overlayOf(a)?.touch() }

    /** Салют на ~3,5 с поверх экрана (успешная оплата, покупка). В «меньше движения» ничего не делает. */
    fun fireworks(a: Activity, durationMs: Long = 3600, bursts: Int = 0) {
        if (!CvSeason.animate()) return
        val content = a.findViewById<ViewGroup>(android.R.id.content) ?: return
        val v = CvFireworksView(a, palette(lookOf(a, lookFn(a))), durationMs, if (bursts > 0) bursts else if (CvSeason.lowEnd) 4 else 7) { content.removeView(it) }
        content.addView(v, FrameLayout.LayoutParams(-1, -1))
    }

    /** Поздравление — раз в день, в главной программе (не в модуле). */
    fun greetOnce(a: Activity) {
        val sp = a.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val today = Calendar.getInstance().let { "${it.get(Calendar.YEAR)}-${it.get(Calendar.DAY_OF_YEAR)}" }
        if (sp.getString("greet", null) == today) return
        sp.edit().putString("greet", today).apply()
        main.postDelayed({ if (CvSeason.active() && !a.isFinishing) Toast.makeText(a, CvSeason.greeting(CvThemeButton.russian(a)), Toast.LENGTH_LONG).show() }, 1800)
    }

    private var midnightSet = false
    private fun scheduleMidnight(a: Activity) {
        if (midnightSet) return
        val ms = CvSeason.msToNewYear() ?: return
        midnightSet = true
        main.postDelayed({
            midnightSet = false
            val top = live.lastOrNull() ?: return@postDelayed
            if (!CvSeason.active()) return@postDelayed
            fireworks(top, 6000, 12)
            Toast.makeText(top, CvSeason.greeting(CvThemeButton.russian(top), Calendar.getInstance().apply { add(Calendar.SECOND, 1) }), Toast.LENGTH_LONG).show()
        }, ms)
    }

    /** Фон окна: небо вида + сцена снизу (картинки res/drawable-nodpi/cv_xmas_scene_*.webp из набора). null — нет картинки. */
    fun background(ctx: Context, lookId: String): Drawable? {
        val pal = palette(lookId)
        val sky = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(pal.bgTop.toInt(), pal.bgMid.toInt(), pal.bgBottom.toInt()))
        val id = ctx.resources.getIdentifier("cv_xmas_scene_" + lookId.replace('-', '_'), "drawable", ctx.packageName)
        if (id == 0) return sky
        @Suppress("DEPRECATION")
        val scene = (ctx.resources.getDrawable(id) as? BitmapDrawable)?.apply { gravity = Gravity.BOTTOM or Gravity.FILL_HORIZONTAL } ?: return sky
        return LayerDrawable(arrayOf(sky, scene))
    }

    /** Строка настроек: «🎄 Новогодняя тема: Вкл · Выкл» и «Снег и огоньки». В модуле — только показывает.
     *  Для прежних экранов настроек; новые показывают новогодние пункты в своём списке тем (CvThemeChoice.list). */
    fun row(ctx: Context): View {
        val ru = CvThemeButton.russian(ctx)
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val title = TextView(ctx).apply { text = "🎄 " + CvSeason.title(ru); textSize = 16f; setTypeface(typeface, android.graphics.Typeface.BOLD) }
        val group = RadioGroup(ctx).apply { orientation = RadioGroup.HORIZONTAL }
        val buttons = CvSeasonMode.values().map { m ->
            RadioButton(ctx).apply { id = View.generateViewId(); text = m.title(ru); tag = m }.also { group.addView(it) }
        }
        val fx = CheckBox(ctx).apply { text = CvSeason.fxTitle(ru) }
        fun sync() {
            buttons.forEach { it.isChecked = it.tag == CvSeason.mode; it.isEnabled = !CvSeason.hosted() }
            fx.isChecked = CvSeason.fx
            fx.visibility = if (CvSeason.active()) View.VISIBLE else View.GONE
            group.contentDescription = CvSeason.title(ru) + ": " + CvSeason.label(ru)
        }
        sync()
        group.setOnCheckedChangeListener { g, id -> (g.findViewById<View>(id)?.tag as? CvSeasonMode)?.let { CvSeason.set(it); sync() } }
        fx.setOnCheckedChangeListener { _, on -> CvSeason.setFx(on); sync() }
        box.addView(title); box.addView(group); box.addView(fx)
        var off: (() -> Unit)? = null
        box.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { off = CvSeason.onChange { box.post { sync() } } }
            override fun onViewDetachedFromWindow(v: View) { off?.invoke(); off = null }
        })
        return box
    }
}

/** Прозрачный слой экрана: гирлянда + снег. Касания не перехватывает — только замечает (снег просыпается). */
class CvXmasOverlay(ctx: Context) : FrameLayout(ctx) {
    private val garland = CvGarlandView(ctx)
    private val snow = CvSnowView(ctx)
    private var anchor: View? = null
    private val anchorListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> placeGarland() }
    private var insetTop = 0

    init {
        tag = CvXmasViews.OVERLAY_TAG
        isClickable = false
        isFocusable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(snow, LayoutParams(-1, -1))
        addView(garland, LayoutParams(-1, (30 * resources.displayMetrics.density).toInt(), Gravity.TOP))
        setOnApplyWindowInsetsListener { _, insets ->
            @Suppress("DEPRECATION")
            insetTop = insets.systemWindowInsetTop
            placeGarland()
            insets
        }
    }

    fun setup(pal: CvXmasPalette, withGarland: Boolean, withSnow: Boolean, anchorView: View?) {
        garland.palette = pal
        garland.visibility = if (withGarland) View.VISIBLE else View.GONE
        snow.visibility = if (withSnow) View.VISIBLE else View.GONE
        if (anchor !== anchorView) {
            anchor?.removeOnLayoutChangeListener(anchorListener)
            anchor = anchorView
            anchorView?.addOnLayoutChangeListener(anchorListener)
        }
        placeGarland()
    }

    private val loc = IntArray(2)
    private val me = IntArray(2)
    private fun placeGarland() {
        val a = anchor
        if (a != null && a.isShown) {
            a.getLocationInWindow(loc)
            getLocationInWindow(me)
            garland.translationY = (loc[1] + a.height - me[1]).toFloat()
        } else garland.translationY = insetTop.toFloat()
    }

    fun touch() = snow.wake()
    fun pause() = snow.pause()
    fun resume() { snow.wake(); garland.invalidate() }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN) snow.wake()
        return false                                     // касание идёт дальше, к содержимому экрана
    }

    override fun onDetachedFromWindow() {
        anchor?.removeOnLayoutChangeListener(anchorListener)
        super.onDetachedFromWindow()
    }
}

/** Снег: снежинки-кружки и звёздочки, 30 кадров (на слабых 20), затихает через 40 с без касаний. */
class CvSnowView(ctx: Context) : View(ctx) {
    private class Flake(var x: Float, var y: Float, val r: Float, val v: Float, val sw: Float, var ph: Float, val w: Float, val a: Int, val star: Boolean)

    private val dp = resources.displayMetrics.density
    private val flakes = ArrayList<Flake>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private var last = 0L
    private var lastAct = SystemClock.uptimeMillis()
    private var quiet = false
    private var running = false
    private var alphaK = 1f

    init {
        isClickable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun flake(any: Boolean): Flake {
        val star = Random.nextFloat() > 0.82f
        val r = (if (star) 4f + Random.nextFloat() * 2f else 1.2f + Random.nextFloat() * 2f) * dp
        return Flake(Random.nextFloat() * width, if (any) Random.nextFloat() * height else -10 * dp, r,
            (18 + r / dp * 7 + Random.nextFloat() * 14) * dp, (8 + Random.nextFloat() * 22) * dp, Random.nextFloat() * 6.28f,
            0.4f + Random.nextFloat() * 0.9f, (140 + Random.nextInt(115)), star)
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        val area = w / dp * (h / dp)
        val want = (area / (if (CvSeason.lowEnd) 26000f else 15000f)).toInt().coerceIn(16, if (CvSeason.lowEnd) 40 else 90)
        flakes.clear()
        repeat(want) { flakes += flake(true) }
    }

    fun wake() {
        lastAct = SystemClock.uptimeMillis()
        if (quiet) { quiet = false; alphaK = 1f }
        if (!running && isShown && CvSeason.animate()) { running = true; last = 0; postInvalidateOnAnimation() }
    }

    fun pause() { running = false }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) wake() else pause()
    }

    override fun onDraw(c: Canvas) {
        if (!CvSeason.animate()) { running = false; return }
        if (!running) return
        val now = SystemClock.uptimeMillis()
        val fps = if (CvSeason.lowEnd) 20 else 30
        if (last != 0L && now - last < 1000 / fps - 2) { postInvalidateOnAnimation(); return }
        val dt = if (last == 0L) 0.033f else min(0.1f, (now - last) / 1000f)
        last = now
        if (!quiet && now - lastAct > 40_000) quiet = true
        if (quiet) {
            alphaK -= dt / 1.2f
            if (alphaK <= 0f) { alphaK = 0f; running = false; return }
        }
        for (i in flakes.indices) {
            val f = flakes[i]
            f.y += f.v * dt
            f.ph += f.w * dt
            if (f.y > height + 10 * dp) { flakes[i] = flake(false); continue }
            val x = f.x + sin(f.ph) * f.sw
            val a = (f.a * alphaK).toInt()
            if (f.star) {
                line.alpha = a
                line.strokeWidth = f.r * 0.22f
                for (k in 0 until 3) {
                    val an = k * PI / 3
                    val dx = (cos(an) * f.r).toFloat()
                    val dy = (sin(an) * f.r).toFloat()
                    c.drawLine(x - dx, f.y - dy, x + dx, f.y + dy, line)
                }
            } else {
                paint.alpha = a
                c.drawCircle(x, f.y, f.r, paint)
            }
        }
        postInvalidateOnAnimation()
    }
}

/** Гирлянда: провод фестонами, лампочки цветов вида; две группы мигают попеременно (2 перерисовки в секунду). */
class CvGarlandView(ctx: Context) : View(ctx) {
    var palette: CvXmasPalette = CvXmasPalette.CloudNight
        set(v) { field = v; invalidate() }
    private val dp = resources.displayMetrics.density
    private val wire = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val bulb = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private var phase = 0
    private val tick = object : Runnable {
        override fun run() {
            phase = 1 - phase
            invalidate()
            if (isAttachedToWindow && CvSeason.animate()) postDelayed(this, 1300)
        }
    }

    init { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); removeCallbacks(tick); if (CvSeason.animate()) postDelayed(tick, 1300) }
    override fun onDetachedFromWindow() { removeCallbacks(tick); super.onDetachedFromWindow() }

    override fun onDraw(c: Canvas) {
        val tile = 150 * dp
        val k = dp
        val cols = palette.bulbs
        val still = !CvSeason.animate()
        wire.color = if (palette.dark) palette.wire.toInt() else 0xFF2E4A3A.toInt()
        wire.strokeWidth = 1.6f * k
        path.reset()
        var x0 = 0f
        while (x0 < width) {
            path.moveTo(x0, 3 * k)
            path.quadTo(x0 + tile / 2, 19 * k, x0 + tile, 3 * k)
            x0 += tile
        }
        c.drawPath(path, wire)
        x0 = 0f
        var n = 0
        while (x0 < width) {
            for (i in 0 until 5) {
                val bx = x0 + (15 + i * 30) * k
                val t = (bx - x0) / tile
                val by = (3 + 8 * sin(PI * t)).toFloat() * k + k
                val on = still || (n + i) % 2 == phase
                val col = cols[i].toInt()
                if (on) {
                    glow.shader = RadialGradient(bx, by + 9 * k, 11 * k, intArrayOf(col and 0x00FFFFFF or 0xB0000000.toInt(), col and 0x00FFFFFF), null, Shader.TileMode.CLAMP)
                    c.drawCircle(bx, by + 9 * k, 11 * k, glow)
                }
                bulb.color = 0xFF2A2A33.toInt()
                c.drawRect(bx - 2.4f * k, by - k, bx + 2.4f * k, by + 3 * k, bulb)
                bulb.color = col
                bulb.alpha = if (on) 255 else 140
                c.drawOval(bx - 3.4f * k, by + 2.5f * k, bx + 3.4f * k, by + 13.5f * k, bulb)
                if (on) {
                    bulb.color = 0xD9FFFFFF.toInt()
                    c.drawOval(bx - 2.1f * k, by + 5 * k, bx - 0.4f * k, by + 9.4f * k, bulb)
                }
            }
            x0 += tile
            n++
        }
    }
}

/** Салют: несколько вспышек частицами в цветах гирлянды, потом удаляется сам. */
class CvFireworksView(
    ctx: Context, private val pal: CvXmasPalette, private val durationMs: Long, private val bursts: Int, private val onEnd: (View) -> Unit,
) : View(ctx) {
    private class P(var x: Float, var y: Float, var vx: Float, var vy: Float, var life: Float, val c: Int)

    private val parts = ArrayList<P>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dp = resources.displayMetrics.density
    private var t0 = 0L
    private var last = 0L
    private var fired = 0

    init {
        isClickable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun burst() {
        val x = width * (0.15f + Random.nextFloat() * 0.7f)
        val y = height * (0.12f + Random.nextFloat() * 0.35f)
        val c = pal.bulbs[Random.nextInt(5)].toInt()
        val n = if (CvSeason.lowEnd) 26 else 44
        for (j in 0 until n) {
            val a = j * 2 * PI / n
            val s = (120 + Random.nextFloat() * 140) * dp
            parts += P(x, y, (cos(a) * s).toFloat(), (sin(a) * s).toFloat(), 1f, c)
        }
    }

    override fun onDraw(c: Canvas) {
        val now = SystemClock.uptimeMillis()
        if (t0 == 0L) t0 = now
        val el = now - t0
        val dt = if (last == 0L) 0.016f else min(0.05f, (now - last) / 1000f)
        last = now
        while (fired < bursts && el > fired * (durationMs * 0.6f / bursts)) { burst(); fired++ }
        val it = parts.iterator()
        while (it.hasNext()) {
            val p = it.next()
            p.vy += 160 * dp * dt; p.vx *= 0.985f; p.vy *= 0.985f
            p.x += p.vx * dt; p.y += p.vy * dt; p.life -= dt * 0.75f
            if (p.life <= 0f) { it.remove(); continue }
            paint.color = p.c
            paint.alpha = (min(1f, p.life * 1.4f) * 255).toInt()
            c.drawCircle(p.x, p.y, 2.2f * dp, paint)
        }
        if (el < durationMs || parts.isNotEmpty()) postInvalidateOnAnimation() else post { onEnd(this) }
    }
}
