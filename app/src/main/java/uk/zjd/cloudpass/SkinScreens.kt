package uk.zjd.cloudpass

import android.app.Activity
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.appbar.CollapsingToolbarLayout
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.card.MaterialCardView
import com.kunzisoft.keepass.R
import uk.zjd.cvdesign.CvSkin
import uk.zjd.cvdesign.CvSkinWindow

/**
 * Экраны KeePassDX из XML-разметки в теме оформления ([Skins]): фон темы под экраном, свои непрозрачные подложки
 * сняты, карточки и панели — окна темы. Классический вид (свой стиль KeePassDX) — без изменений.
 */
object SkinScreens {
    private fun dp(a: Activity, v: Int) = (v * a.resources.displayMetrics.density).toInt()

    /** Фон под всем экраном: первым слоем в android.R.id.content, разметка экрана — прозрачная. */
    private fun base(a: Activity, animate: Boolean): Pair<CvSkin, ViewGroup>? {
        val s = Skins.shown(a) ?: return null
        val content = a.findViewById<ViewGroup>(android.R.id.content) ?: return null
        val root = content.getChildAt(0) as? ViewGroup ?: return null
        Skins.under(a, content, animate)
        root.background = null
        (root.getChildAt(0) as? ViewGroup)?.background = null // ConstraintLayout с ?android:windowBackground
        return s to root
    }

    /** Шапка на небе: без подложки и тени, текст и значки — цвет темы. */
    private fun clearBar(a: Activity, s: CvSkin) {
        val text = Skins.onSky(s)
        a.findViewById<AppBarLayout>(R.id.app_bar)?.apply {
            background = null
            isLiftOnScroll = false
            elevation = 0f
            statusBarForeground = null
        }
        a.findViewById<CollapsingToolbarLayout>(R.id.toolbar_layout)?.apply {
            contentScrim = null
            statusBarScrim = null
        }
        a.findViewById<MaterialToolbar>(R.id.toolbar)?.apply {
            setBackgroundColor(Color.TRANSPARENT)
            setTitleTextColor(text)
            navigationIcon?.mutate()?.setTint(text)
            overflowIcon?.mutate()?.setTint(text)
        }
    }

    /** Панель внизу экрана — окно темы с отступами. */
    private fun glassPanel(a: Activity, s: CvSkin, panel: View?) {
        panel ?: return
        panel.background = CvSkinWindow.drawable(a, s)
        val m = dp(a, 10)
        (panel.layoutParams as? ViewGroup.MarginLayoutParams)?.let {
            it.setMargins(m, m / 2, m, m)
            panel.layoutParams = it
        }
    }

    /**
     * Мастер-пароль (activity_main_credential): небо и сцена БЕЗ движения за полем ввода (как снег — не над вводом
     * пароля), карточка ввода и низ с кнопкой «Открыть» — окна темы.
     */
    fun credential(a: Activity) {
        val (s, _) = base(a, animate = false) ?: return
        a.findViewById<View>(R.id.activity_password_coordinator_layout)?.background = null
        clearBar(a, s)
        a.findViewById<TextView>(R.id.filename)?.setTextColor(Skins.onSky(s))
        // полоса colorSurface за верхом карточки
        (a.findViewById<ViewGroup>(R.id.scroll_container)?.getChildAt(0) as? ViewGroup)?.getChildAt(0)?.visibility = View.INVISIBLE
        a.findViewById<View>(R.id.activity_password_credentials)?.let { cred ->
            (cred.parent as? MaterialCardView)?.apply {
                setCardBackgroundColor(Color.TRANSPARENT)
                cardElevation = 0f
                strokeWidth = 0
                radius = dp(a, 16).toFloat()
            }
            cred.background = CvSkinWindow.drawable(a, s)
        }
        val footer = a.findViewById<LinearLayout>(R.id.activity_password_footer)
        glassPanel(a, s, footer?.getChildAt(footer.childCount - 1))
    }

    /** Список баз KeePassDX («Для опытных»): фон темы с движением, строки без полосы-подложки, низ — окно темы. */
    fun fileSelect(a: Activity) {
        val (s, _) = base(a, animate = true) ?: return
        a.findViewById<View>(R.id.activity_file_selection_coordinator_layout)?.background = null
        clearBar(a, s)
        a.findViewById<RecyclerView>(R.id.file_list)?.addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
            override fun onChildViewAttachedToWindow(view: View) { view.background = null }
            override fun onChildViewDetachedFromWindow(view: View) {}
        })
        a.findViewById<View>(R.id.file_selection_buttons_container)?.background = null
        glassPanel(a, s, a.findViewById(R.id.cp_bottom_panel))
    }
}
