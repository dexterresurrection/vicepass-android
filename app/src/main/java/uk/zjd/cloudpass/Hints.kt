package uk.zjd.cloudpass

import android.app.Activity
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.constraintlayout.widget.ConstraintLayout
import com.google.android.material.card.MaterialCardView
import com.kunzisoft.keepass.activities.MainCredentialActivity
import com.kunzisoft.keepass.database.ContextualDatabase
import com.google.android.material.color.MaterialColors
import uk.zjd.cvdesign.CvSkin
import uk.zjd.cvdesign.CvSkinWindow

/**
 * Постоянные подсказки на экранах (владелец 15.12.2026: «на самом экране должны быть подсказки что нажать и для чего и
 * они не должны исчезать»). Это обычный текст в разметке экрана — не всплывающие окна, не тосты, не одноразовое
 * «обучение» KeePassDX и без крестика: строится заново при каждом показе экрана (поворот, возврат, перезапуск).
 * В теме оформления ([Skins]) — окно темы (стекло, рамка) и цвета её текста, в классическом виде — мягкая карточка.
 */
object Hints {
    private fun dp(ctx: Context, v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), ctx.resources.displayMetrics).toInt()

    private fun mp(ctx: Context, top: Int = 0) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        .apply { topMargin = dp(ctx, top) }

    /** Мягкая подложка подсказки в классическом виде: цвет акцента KeePassDX, едва заметно. */
    private fun soft(ctx: Context, anchor: View): GradientDrawable {
        val primary = MaterialColors.getColor(anchor, com.google.android.material.R.attr.colorPrimary)
        return GradientDrawable().apply {
            cornerRadius = dp(ctx, 14).toFloat()
            setColor(Skins.alpha(primary, 0.10f))
            setStroke(dp(ctx, 1).coerceAtLeast(1), Skins.alpha(primary, 0.35f))
        }
    }

    /** Открыто хранилище простого режима (CloudVault), а не свой файл KeePass из «Для опытных». */
    fun simpleOpen(ctx: Context): Boolean = runCatching {
        val db = ContextualDatabase.getInstance()
        db.loaded && CloudVault.isCloud(ctx, db.fileUri)
    }.getOrDefault(false)

    /**
     * Одноразовые всплывающие «подсказки обучения» KeePassDX (TapTargetView: показались раз и пропали) — не для
     * хранилища простого режима: там подсказки постоянные, на самих экранах (Education.checkAndPerformedEducation).
     */
    @JvmStatic
    fun noTutorials(a: Activity): Boolean = (a is MainCredentialActivity && a.simpleVault) || simpleOpen(a)

    /**
     * Постоянная подсказка над содержимым экрана KeePassDX (запись, правка записи): блок встаёт в ConstraintLayout над
     * [contentId] и забирает его верхнюю привязку. Только для хранилища простого режима.
     */
    fun aboveContent(a: Activity, contentId: Int, text: String) {
        if (!simpleOpen(a)) return
        val content = a.findViewById<View>(contentId) ?: return
        val parent = content.parent as? ConstraintLayout ?: return
        val lp = content.layoutParams as? ConstraintLayout.LayoutParams ?: return
        if (parent.findViewWithTag<View>("cp_hint_entry") != null) return
        val b = box(a, Skins.shown(a), null, listOf(text), "cp_hint_entry").apply { id = View.generateViewId() }
        val blp = ConstraintLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topToTop = lp.topToTop
            topToBottom = lp.topToBottom
            startToStart = ConstraintLayout.LayoutParams.PARENT_ID
            endToEnd = ConstraintLayout.LayoutParams.PARENT_ID
            matchConstraintDefaultWidth = lp.matchConstraintDefaultWidth
            matchConstraintPercentWidth = lp.matchConstraintPercentWidth
            setMargins(dp(a, 12), dp(a, 10), dp(a, 12), dp(a, 2))
        }
        parent.addView(b, blp)
        lp.topToTop = ConstraintLayout.LayoutParams.UNSET
        lp.topToBottom = b.id
        content.layoutParams = lp
    }

    fun text(ctx: Context, skin: CvSkin?, s: CharSequence, sp: Float = 14f, bold: Boolean = false, dim: Boolean = false) = TextView(ctx).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        if (skin != null) setTextColor((if (dim) skin.dim else skin.text).toInt()) else if (dim) alpha = 0.8f
        setLineSpacing(0f, 1.1f)
    }

    /**
     * Блок подсказки: [title] (жирный, может быть null) и строки [lines]. [tag] — для автотестов. Окно темы или мягкая
     * карточка; ширина — во всю строку.
     */
    fun box(ctx: Context, skin: CvSkin?, title: CharSequence?, lines: List<CharSequence>, tag: String? = null): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(ctx, 14), dp(ctx, 10), dp(ctx, 14), dp(ctx, 12))
            this.tag = tag
            title?.let { addView(text(ctx, skin, it, 16f, bold = true), mp(ctx)) }
            lines.forEachIndexed { i, l -> addView(text(ctx, skin, l), mp(ctx, if (i == 0 && title == null) 0 else 4)) }
            background = if (skin != null) CvSkinWindow.drawable(ctx, skin, 16f) else soft(ctx, this)
        }

    /**
     * Крупное действие с пояснением (первый экран, «Где хранить пароли?»): значок, название и строка «для чего».
     * Нажимается вся карточка. [primary] — главное действие экрана: название цветом акцента и стрелка.
     */
    fun option(ctx: Context, skin: CvSkin?, icon: String, title: CharSequence, text: CharSequence, primary: Boolean = false,
               tag: String? = null, click: () -> Unit): View {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(ctx, 14), dp(ctx, 14), dp(ctx, 10), dp(ctx, 14))
            addView(TextView(ctx).apply { this.text = icon; setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f); setPadding(0, 0, dp(ctx, 12), 0) })
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(text(ctx, skin, title, 17f, bold = true).also { t ->
                    if (primary) t.setTextColor(skin?.accent?.toInt() ?: MaterialColors.getColor(t, com.google.android.material.R.attr.colorPrimary))
                })
                addView(text(ctx, skin, text, 14f, dim = true), mp(ctx, 3))
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(text(ctx, skin, "›", 26f, dim = !primary).apply { setPadding(dp(ctx, 8), 0, 0, 0) })
        }
        val card: View = if (skin != null) row.apply {
            background = CvSkinWindow.pressable(ctx, skin, 18f)
            isClickable = true
            isFocusable = true
        } else MaterialCardView(ctx).apply {
            radius = dp(ctx, 16).toFloat()
            cardElevation = 0f
            strokeWidth = dp(ctx, if (primary) 2 else 1)
            strokeColor = MaterialColors.getColor(this, if (primary) com.google.android.material.R.attr.colorPrimary
                else com.google.android.material.R.attr.colorOutline)
            isClickable = true
            isFocusable = true
            addView(row)
        }
        card.tag = tag
        card.contentDescription = "$title. $text"
        card.setOnClickListener { click() }
        card.layoutParams = mp(ctx, 10)
        return card
    }
}
