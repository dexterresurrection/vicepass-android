// 12 тем оформления на Android (View): фон темы, окно-«стекло», оверлей экранов, лист «Оформление», картинки сцен.
// Формулы движения — CvSkinSky (common/CvSkins.kt), здесь «перо» android.graphics.Canvas. Ресурсы: res/values/cv_skins.xml,
// res/raw/cv_skins_keep.xml, res/drawable-nodpi/cv_skin_scene_*.webp и cv_xmas_scene_*.webp (копировать вместе).
//
//   val bg = CvSkinBackgroundView(ctx).apply { skin = current }        // под содержимым экрана (MATCH_PARENT)
//   card.background = CvSkinWindow.drawable(ctx, skin)                // окно в стиле темы
//   CvSkinActivities.install(app, { current })                        // после CvFf7Views.installLooks: оверлей и небо окна
//   CvSkinPicker.show(activity, current) { picked -> сохранить тему, праздник и id; activity.recreate() }
package uk.zjd.cvdesign

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.util.AttributeSet
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.WeakHashMap

/** Картинки сцен и «Убрать анимацию». */
object CvSkinRes {
    // полная картинка 1600×900 в памяти — 5,7 МБ; держим последние, миниатюры (sample 4) — по 0,36 МБ
    private val cache = object : LruCache<String, Bitmap>(14 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    /** Картинка сцены темы (null — у темы её нет или ресурса нет в программе). [sample] — уменьшение (миниатюры: 4). */
    fun scene(ctx: Context, skin: CvSkin, sample: Int = 1): Bitmap? {
        val sc = skin.scene ?: return null
        val key = sc.res + "@" + sample
        cache.get(key)?.let { return it }
        val id = ctx.resources.getIdentifier(sc.res, "drawable", ctx.packageName)
        if (id == 0) return null
        val o = BitmapFactory.Options().apply { inSampleSize = sample }
        val b = runCatching { BitmapFactory.decodeResource(ctx.resources, id, o) }.getOrNull() ?: return null
        cache.put(key, b)
        return b
    }

    /** «Убрать анимацию» в системе — движения нет. */
    fun still(ctx: Context): Boolean =
        runCatching { Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }.getOrDefault(false)

    /** Оверлей темы (res/values/cv_skins.xml), 0 — нет своего. */
    fun overlay(ctx: Context, skin: CvSkin): Int =
        skin.overlay?.let { ctx.resources.getIdentifier(it, "style", ctx.packageName) } ?: 0
}

/** «Перо» android.graphics.Canvas для CvSkinSky. */
class CvSkinCanvasPen(private val density0: Float) : CvSkinPen {
    var canvas: Canvas? = null
    private var w = 0f
    private var h = 0f
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.MONOSPACE }
    private val path = Path()
    private val oval = RectF()

    fun begin(c: Canvas, width: Float, height: Float): CvSkinCanvasPen { canvas = c; w = width; h = height; return this }

    override val width: Float get() = w
    override val height: Float get() = h
    override val density: Float get() = density0

    private fun solid(argb: Int): Paint = fill.apply { shader = null; color = argb }

    override fun rect(left: Float, top: Float, right: Float, bottom: Float, argb: Int) { canvas?.drawRect(left, top, right, bottom, solid(argb)) }

    override fun skyRect(bottom: Float, gradientEnd: Float, colors: IntArray) {
        fill.shader = LinearGradient(0f, 0f, 0f, gradientEnd, colors, null, Shader.TileMode.CLAMP)
        canvas?.drawRect(0f, 0f, w, bottom, fill)
        fill.shader = null
    }

    override fun hGradient(colors: IntArray) {
        fill.shader = LinearGradient(0f, 0f, w, 0f, colors, null, Shader.TileMode.CLAMP)
        canvas?.drawRect(0f, 0f, w, h, fill)
        fill.shader = null
    }

    override fun circle(cx: Float, cy: Float, r: Float, argb: Int) { canvas?.drawCircle(cx, cy, r, solid(argb)) }

    override fun glow(cx: Float, cy: Float, r: Float, argb: Int) {
        if (r <= 0f) return
        fill.shader = RadialGradient(cx, cy, r, intArrayOf(argb, 0), null, Shader.TileMode.CLAMP)
        canvas?.drawCircle(cx, cy, r, fill)
        fill.shader = null
    }

    override fun line(x1: Float, y1: Float, x2: Float, y2: Float, width: Float, argb: Int) {
        stroke.shader = null
        stroke.color = argb
        stroke.strokeWidth = width
        canvas?.drawLine(x1, y1, x2, y2, stroke)
    }

    override fun fadeLine(x1: Float, y1: Float, x2: Float, y2: Float, width: Float, from: Int, to: Int) {
        stroke.shader = LinearGradient(x1, y1, x2, y2, from, to, Shader.TileMode.CLAMP)
        stroke.strokeWidth = width
        canvas?.drawLine(x1, y1, x2, y2, stroke)
        stroke.shader = null
    }

    override fun oval(left: Float, top: Float, w: Float, h: Float, argb: Int, degrees: Float, px: Float, py: Float) {
        val c = canvas ?: return
        oval.set(left, top, left + w, top + h)
        if (degrees == 0f) { c.drawOval(oval, solid(argb)); return }
        c.save()
        c.rotate(degrees, px, py)
        c.drawOval(oval, solid(argb))
        c.restore()
    }

    override fun wing(x0: Float, y0: Float, c1x: Float, c1y: Float, x1: Float, y1: Float, c2x: Float, c2y: Float, x2: Float, y2: Float, width: Float, argb: Int) {
        path.reset()
        path.moveTo(x0, y0)
        path.quadTo(c1x, c1y, x1, y1)
        path.quadTo(c2x, c2y, x2, y2)
        stroke.shader = null
        stroke.color = argb
        stroke.strokeWidth = width
        canvas?.drawPath(path, stroke)
    }

    override fun band(xs: FloatArray, ys: FloatArray, n: Int, gTop: Float, gBottom: Float, top: Int, bottom: Int) {
        path.reset()
        path.moveTo(xs[0], ys[0])
        for (i in 1 until n) path.lineTo(xs[i], ys[i])
        path.lineTo(w, h)
        path.lineTo(0f, h)
        path.close()
        fill.shader = LinearGradient(0f, gTop, 0f, gBottom, top, bottom, Shader.TileMode.CLAMP)
        canvas?.drawPath(path, fill)
        fill.shader = null
    }

    override fun glyph(chars: CharArray, index: Int, x: Float, baseline: Float, sizePx: Float, argb: Int) {
        text.textSize = sizePx
        text.color = argb
        canvas?.drawText(chars, index, 1, x, baseline, text)
    }
}

/**
 * Фон темы (View): небо, движение, картинка-сцена — как CvSkinBackground в Compose. Класть под содержимое экрана
 * (MATCH_PARENT). Движение ≤ ~25 кадров/с, только пока виден; при «Убрать анимацию» и [animate] = false — без движения.
 */
class CvSkinBackgroundView @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) : View(ctx, attrs) {
    private val pen = CvSkinCanvasPen(resources.displayMetrics.density)
    private val src = Rect()
    private val dst = Rect()
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private var parts: CvSkinParts? = null
    private var scene: Bitmap? = null
    private var start = SystemClock.uptimeMillis()
    private val still = CvSkinRes.still(ctx)

    /** Тема фона; смена — сразу перерисовка. */
    var skin: CvSkin? = null
        set(v) {
            if (field == v) return
            field = v
            parts = v?.let { CvSkinParts(it) }
            scene = v?.let { CvSkinRes.scene(context, it, sample) }
            start = SystemClock.uptimeMillis()
            invalidate()
        }

    /** Уменьшение картинки (миниатюра — 4). Ставить до [skin]. */
    var sample: Int = 1

    /** false — фон без движения (миниатюра, экономия). */
    var animate: Boolean = true
        set(v) { field = v; invalidate() }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun moving(s: CvSkin) = animate && !still && CvSkinSky.moving(s)

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val s = skin ?: return
        val p = parts ?: return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val img = scene
        val g = CvSkinSky.geom(s, img?.width ?: 0, img?.height ?: 0, w, h)
        val t = if (moving(s)) (SystemClock.uptimeMillis() - start) / 1000f else 0f
        val pen = pen.begin(canvas, w, h)
        CvSkinSky.sky(pen, s, g)
        CvSkinSky.back(pen, s, p, t, g)
        if (img != null && g.h > 0f) {
            val sx = g.srcX(img.width, w)
            src.set(sx, 0, sx + g.srcW(img.width, w).toInt(), img.height)
            dst.set(0, g.top.toInt(), w.toInt() + 1, g.top.toInt() + g.h.toInt() + 1)
            canvas.drawBitmap(img, src, dst, bmpPaint)
        }
        if (CvSkinSky.hasFront(s)) CvSkinSky.front(pen, s, p, t, g)
        pen.canvas = null
        if (moving(s) && isShown) postInvalidateDelayed(40)
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) invalidate()
    }
}

/** Окно темы: стекло и рамка-градиент; в «Классике RPG» — синее окно со стальной рамкой. */
object CvSkinWindow {
    fun drawable(ctx: Context, skin: CvSkin, radiusDp: Float = 16f): Drawable {
        val d = ctx.resources.displayMetrics.density
        val r = radiusDp * d
        val b = (if (skin == CvSkin.RPG) 2.5f else 1.6f) * d
        val edge = GradientDrawable(GradientDrawable.Orientation.TL_BR, skin.border.map { it.toInt() }.toIntArray()).apply { cornerRadius = r }
        val glass = if (skin == CvSkin.RPG)
            GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xF04266C8.toInt(), 0xF0101F6E.toInt())).apply { cornerRadius = r - b }
        else GradientDrawable().apply { cornerRadius = r - b; setColor(skin.glass.toInt()) }
        return LayerDrawable(arrayOf<Drawable>(edge, glass)).apply { setLayerInset(1, b.toInt(), b.toInt(), b.toInt(), b.toInt()) }
    }

    /** Окно с откликом на нажатие (строка списка). */
    fun pressable(ctx: Context, skin: CvSkin, radiusDp: Float = 16f): Drawable =
        RippleDrawable(ColorStateList.valueOf(((skin.accent and 0x00FFFFFFL) or 0x40000000L).toInt()), drawable(ctx, skin, radiusDp), null)

    /** Небо темы как фон окна Activity (без картинки и движения). */
    fun sky(skin: CvSkin): Drawable = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, skin.sky.map { it.toInt() }.toIntArray())
}

/** Оверлей темы на каждый экран программы и небо окна (после оверлея базовой темы — CvFf7Views.installLooks). */
object CvSkinActivities {
    /**
     * [current] — тема сейчас; [plain] — экраны, которым небо окна и цвета полос не ставить (кабинет в WebView,
     * прозрачные окна — и так пропускаются). Цвета полос: сверху — верх неба, снизу ночью — стекло, днём — песок.
     */
    fun install(app: Application, current: () -> CvSkin, plain: (Activity) -> Boolean = { false }) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            private val done = WeakHashMap<Activity, CvSkin>()
            private fun apply(a: Activity) {
                if (done.containsKey(a)) return
                val s = current()
                done[a] = s
                val style = CvSkinRes.overlay(a, s)
                if (style == 0) return
                a.theme.applyStyle(style, true)
                val ta = a.theme.obtainStyledAttributes(intArrayOf(android.R.attr.windowIsTranslucent))
                val translucent = ta.getBoolean(0, false)
                ta.recycle()
                if (translucent || plain(a)) return
                val top = s.sky.first().toInt()
                val bottom = if (s.dark) (s.glass or 0xFF000000L).toInt() else 0xFFFFF4E2.toInt()
                a.window.setBackgroundDrawable(CvSkinWindow.sky(s))
                @Suppress("DEPRECATION")
                run {
                    a.window.statusBarColor = top
                    a.window.navigationBarColor = bottom
                }
            }
            override fun onActivityPreCreated(activity: Activity, savedInstanceState: Bundle?) = apply(activity)
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = apply(activity)
            override fun onActivityDestroyed(activity: Activity) { done.remove(activity) }
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
        })
    }
}

/**
 * Лист «Оформление» на View — как CvSkinSheet в Compose и CvSkins.picker() в вебе: группы «Vice» и «Классические»,
 * живые карточки (фон темы без движения), ✓ у текущей. Лист поверх экрана; «назад» и нажатие мимо — закрыть.
 */
object CvSkinPicker {
    fun show(activity: Activity, current: CvSkin, list: List<CvSkin> = CvSkin.ORDER, russian: Boolean = true, onPick: (CvSkin) -> Unit): () -> Unit {
        val root = activity.findViewById<ViewGroup>(android.R.id.content) ?: return {}
        val d = activity.resources.displayMetrics.density
        fun dp(v: Float) = (v * d).toInt()
        val dim = FrameLayout(activity).apply {
            setBackgroundColor(0x99000000.toInt())
            isClickable = true
            isFocusableInTouchMode = true
        }
        var cb: Any? = null
        var close: () -> Unit = {}
        close = {
            if (Build.VERSION.SDK_INT >= 33) (cb as? android.window.OnBackInvokedCallback)?.let { activity.onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
            (dim.parent as? ViewGroup)?.removeView(dim)
        }
        dim.setOnClickListener { close() }
        dim.setOnKeyListener { _, code, ev -> if (code == KeyEvent.KEYCODE_BACK && ev.action == KeyEvent.ACTION_UP) { close(); true } else code == KeyEvent.KEYCODE_BACK }
        if (Build.VERSION.SDK_INT >= 33) {
            val c = android.window.OnBackInvokedCallback { close() }
            activity.onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_OVERLAY, c)
            cb = c
        }
        // подписи листа: на тёмном небе — белые, на светлом — цвет текста темы
        val fg = if (current.dark) 0xFFFFFFFF.toInt() else current.text.toInt()
        val r = dp(22f).toFloat()
        val radii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        val inner = floatArrayOf(r - 1.5f * d, r - 1.5f * d, r - 1.5f * d, r - 1.5f * d, 0f, 0f, 0f, 0f)
        val sheetBg = LayerDrawable(arrayOf<Drawable>(
            GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, current.border.map { it.toInt() }.toIntArray()).apply { cornerRadii = radii },
            GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(current.sky.first().toInt(), current.sky[current.sky.size / 2].toInt())).apply { cornerRadii = inner },
        )).apply { val b = (1.5f * d).toInt(); setLayerInset(1, b, b, b, b) }
        val scroll = ScrollView(activity).apply {
            background = sheetBg
            isClickable = true
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) { outline.setRoundRect(0, 0, view.width, view.height + dp(22f), r) }
            }
        }
        val col = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14f), dp(12f), dp(14f), dp(12f) + navInset(activity))
        }
        col.addView(View(activity).apply {
            background = GradientDrawable().apply { cornerRadius = dp(2f).toFloat(); setColor((fg and 0xFFFFFF) or 0x66000000) }
        }, LinearLayout.LayoutParams(dp(42f), dp(4f)).apply { gravity = Gravity.CENTER_HORIZONTAL; bottomMargin = dp(10f) })
        col.addView(TextView(activity).apply {
            text = if (russian) "Оформление" else "Appearance"
            setTextColor(fg); setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f); typeface = Typeface.DEFAULT_BOLD
        })
        fun group(title: String, hint: String, items: List<CvSkin>) {
            if (items.isEmpty()) return
            col.addView(TextView(activity).apply {
                text = title.uppercase(); setTextColor(fg); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.DEFAULT_BOLD; letterSpacing = 0.15f
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(14f) })
            col.addView(TextView(activity).apply { text = hint; setTextColor((fg and 0xFFFFFF) or 0xB3000000.toInt()); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f) },
                LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8f) })
            for (row in items.chunked(2)) {
                val line = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
                row.forEachIndexed { i, s ->
                    line.addView(card(activity, s, s == current, russian) { close(); onPick(s) },
                        LinearLayout.LayoutParams(0, dp(150f), 1f).apply { if (i == 1) leftMargin = dp(10f) })
                }
                if (row.size == 1) line.addView(View(activity), LinearLayout.LayoutParams(0, dp(150f), 1f).apply { leftMargin = dp(10f) })
                col.addView(line, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10f) })
            }
        }
        group("Vice", if (russian) "Майами 80-х: неон, закаты, океан" else "Miami in the 80s: neon, sunsets, ocean", list.filter { it.viceGroup })
        group(if (russian) "Классические" else "Classic", if (russian) "Линия Cloud: значок и имена — Cloud" else "Cloud line: Cloud icon and names", list.filter { !it.viceGroup })
        // в новогодней теме — «Снег и огоньки» (анимации праздника); лист не закрывается
        if (current.xmas && !CvSeason.hosted()) {
            val fxRow = TextView(activity).apply {
                setTextColor(fg); setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); typeface = Typeface.DEFAULT_BOLD
                setPadding(dp(14f), dp(12f), dp(14f), dp(12f))
                background = GradientDrawable().apply { cornerRadius = dp(14f).toFloat(); setStroke(dp(1f).coerceAtLeast(1), (fg and 0xFFFFFF) or 0x80000000.toInt()) }
                isClickable = true
                isFocusable = true
            }
            fun fxUpd() {
                fxRow.text = "❄ " + CvSeason.fxTitle(russian) + if (CvSeason.fx) "   ✓" else ""
                fxRow.isSelected = CvSeason.fx
            }
            fxRow.setOnClickListener { CvSeason.setFx(!CvSeason.fx); fxUpd() }
            fxUpd()
            col.addView(fxRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4f); bottomMargin = dp(6f) })
        }
        scroll.addView(col)
        dim.addView(scroll, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { topMargin = dp(48f) })
        root.addView(dim, FrameLayout.LayoutParams(-1, -1))
        dim.requestFocus()
        return close
    }

    private fun navInset(a: Activity): Int {
        if (Build.VERSION.SDK_INT < 23) return 0
        val ins = a.window.decorView.rootWindowInsets ?: return 0
        @Suppress("DEPRECATION")
        return if (Build.VERSION.SDK_INT >= 30) ins.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom else ins.systemWindowInsetBottom
    }

    /** Карточка темы: фон без движения, подпись внизу; выбранная — толстая рамка темы и ✓. */
    fun card(ctx: Context, s: CvSkin, on: Boolean, russian: Boolean, click: () -> Unit): View {
        val d = ctx.resources.displayMetrics.density
        val r = 14f * d
        val frame = FrameLayout(ctx).apply {
            isClickable = true
            isFocusable = true
            contentDescription = s.title(russian)
            isSelected = on
            setOnClickListener { click() }
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) { outline.setRoundRect(0, 0, view.width, view.height, r) }
            }
            foreground = if (on) ring(ctx, s, r) else GradientDrawable().apply { cornerRadius = r; setStroke(d.toInt().coerceAtLeast(1), 0x40FFFFFF) }
        }
        frame.addView(CvSkinBackgroundView(ctx).apply { sample = 4; animate = false; skin = s }, FrameLayout.LayoutParams(-1, -1))
        val label = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0, 0xB8000000.toInt()))
            setPadding((10 * d).toInt(), (8 * d).toInt(), (10 * d).toInt(), (8 * d).toInt())
        }
        label.addView(View(ctx).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(s.accent.toInt()) } },
            LinearLayout.LayoutParams((10 * d).toInt(), (10 * d).toInt()).apply { rightMargin = (6 * d).toInt() })
        label.addView(TextView(ctx).apply {
            text = s.title(russian); setTextColor(0xFFFFFFFF.toInt()); setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); typeface = Typeface.DEFAULT_BOLD
            maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (on) label.addView(TextView(ctx).apply { text = "✓"; setTextColor(s.accent2.toInt()); setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f); typeface = Typeface.DEFAULT_BOLD })
        frame.addView(label, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        return frame
    }

    /** Рамка выбранной карточки: градиент темы толщиной 3 dp (кольцо: внешний скруглённый прямоугольник минус внутренний). */
    private fun ring(ctx: Context, s: CvSkin, r: Float): Drawable = object : Drawable() {
        private val d = ctx.resources.displayMetrics.density
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f * d }
        private val rf = RectF()
        override fun draw(c: Canvas) {
            val b = bounds
            p.shader = LinearGradient(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(), s.border.map { it.toInt() }.toIntArray(), null, Shader.TileMode.CLAMP)
            val h = p.strokeWidth / 2
            rf.set(b.left + h, b.top + h, b.right - h, b.bottom - h)
            c.drawRoundRect(rf, r - h, r - h, p)
        }
        override fun setAlpha(alpha: Int) { p.alpha = alpha }
        override fun setColorFilter(cf: android.graphics.ColorFilter?) { p.colorFilter = cf }
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
    }
}
