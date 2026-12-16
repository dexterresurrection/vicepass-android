package uk.zjd.cloudpass.home

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.kunzisoft.keepass.R
import com.kunzisoft.keepass.activities.stylish.StylishActivity

/**
 * «Перенести из другого менеджера»: у каждого источника — где в нём нажать «Экспорт», что переносится и кнопка
 * (файл, QR или прямой перенос). Где экспорта нет — так и написано. Сам импорт делает HomeActivity (там открыта база):
 * экран возвращает выбранное действие.
 */
class ImportActivity : StylishActivity() {

    enum class Act { FILE, QR, DIRECT, NONE }

    /** Источник: название, где нажать «Экспорт», что переносится, что делать. */
    class Source(val id: String, val name: Int, val hint: Int, val what: Int, val act: Act)

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
    /** Тема оформления: небо под экраном, карточки — окна темы; null — классический вид. */
    private var skin: uk.zjd.cvdesign.CvSkin? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.cp_imp_title)
        skin = uk.zjd.cloudpass.Skins.shown(this)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(12), dp(14), dp(24)) }
        col.addView(text(getString(R.string.cp_imp_title), 22f, bold = true).apply { setPadding(dp(4), dp(8), dp(4), dp(8)) })
        // постоянная подсказка: как перенести (и «шаг 2 из 2», если пришли с первого экрана)
        val steps = listOfNotNull(
            if (intent.getBooleanExtra(EXTRA_STEP2, false)) getString(R.string.cp_imp_step2) else null,
            getString(R.string.cp_imp_steps),
        )
        col.addView(uk.zjd.cloudpass.Hints.box(this, skin, null, steps, "cp_hint_import"),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) })
        col.addView(text(getString(R.string.cp_imp_intro), 14f).apply { setPadding(dp(4), 0, dp(4), 0) })
        for ((head, list) in GROUPS) {
            col.addView(text(getString(head), 18f, bold = true).apply { setPadding(dp(4), dp(18), dp(4), dp(6)) })
            for (s in list) col.addView(card(s))
        }
        col.addView(text(getString(R.string.cp_imp_cm_note), 13f).apply { setPadding(dp(4), dp(16), dp(4), 0); alpha = 0.8f })
        col.addView(text(getString(R.string.cp_imp_delete_note), 13f).apply { setPadding(dp(4), dp(8), dp(4), 0); alpha = 0.8f })
        val scroll = ScrollView(this).apply { addView(col); tag = "cp_import_list" }
        // экран открывается сверху — с подсказкой «Как перенести»: без сенсорного режима (клавиатура, пульт) фокус первой
        // кнопки прокручивал вниз (нашёл эмулятор); фокус — на самом списке, прокрутка — к началу, когда окно получит фокус
        col.isFocusable = true
        col.isFocusableInTouchMode = true
        col.descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
        topCol = col
        topScroll = scroll
        setContentView(uk.zjd.cloudpass.Skins.wrap(this, scroll))
        col.requestFocus()
        scroll.post { scroll.scrollTo(0, 0) }
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val i = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(i.left, i.top, i.right, i.bottom)
            WindowInsetsCompat.CONSUMED
        }
    }

    private var topCol: android.view.View? = null
    private var topScroll: ScrollView? = null
    private var toppedOnce = false

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus || toppedOnce) return
        toppedOnce = true
        topScroll?.post { topCol?.requestFocus(); topScroll?.scrollTo(0, 0) }
    }

    private fun text(s: String, sp: Float, bold: Boolean = false) = TextView(this).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setTextIsSelectable(false)
        skin?.let { setTextColor(it.text.toInt()) }
    }

    private fun card(s: Source): MaterialCardView {
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(10))
            addView(text(getString(s.name), 16f, bold = true))
            addView(text(getString(s.hint), 14f).apply { setPadding(0, dp(4), 0, 0) })
            addView(text(getString(s.what), 13f).apply { setPadding(0, dp(4), 0, 0); alpha = 0.75f })
            val row = LinearLayout(this@ImportActivity).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(6), 0, 0) }
            when (s.act) {
                Act.FILE -> row.addView(button(getString(R.string.cp_imp_choose_file), s))
                Act.QR -> row.addView(button(getString(R.string.cp_imp_scan_qr), s))
                Act.DIRECT -> row.addView(button(getString(R.string.cp_imp_direct_go), s).apply {
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) isEnabled = false
                })
                Act.NONE -> row.addView(text(getString(R.string.cp_imp_no_export), 13f, bold = true))
            }
            addView(row)
            if (s.act == Act.DIRECT && Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
                addView(text(getString(R.string.cp_imp_direct_old_android), 13f).apply { setPadding(0, dp(4), 0, 0) })
        }
        skin?.let { sk -> inner.background = uk.zjd.cvdesign.CvSkinWindow.drawable(this, sk) }
        return MaterialCardView(this).apply {
            if (skin != null) { setCardBackgroundColor(android.graphics.Color.TRANSPARENT); cardElevation = 0f; strokeWidth = 0; radius = dp(16).toFloat() }
            addView(inner)
            tag = "cp_imp_" + s.id
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(10) }
        }
    }

    private fun button(label: String, s: Source) = MaterialButton(this).apply {
        text = label
        isAllCaps = false
        tag = "cp_imp_go_" + s.id
        setOnClickListener {
            setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_ACT, s.act.name).putExtra(EXTRA_SOURCE, s.id))
            finish()
        }
    }

    companion object {
        const val EXTRA_ACT = "cp_imp_act"
        const val EXTRA_SOURCE = "cp_imp_source"
        /** Пришли с первого экрана («Перенести пароли из другого менеджера»): хранилище только что создано. */
        const val EXTRA_STEP2 = "cp_imp_step2"

        val GROUPS: List<Pair<Int, List<Source>>> = listOf(
            R.string.cp_imp_group_direct to listOf(
                Source("direct", R.string.cp_imp_direct, R.string.cp_imp_direct_hint, R.string.cp_imp_direct_what, Act.DIRECT),
            ),
            R.string.cp_imp_group_passwords to listOf(
                Source("google", R.string.cp_imp_google, R.string.cp_imp_google_hint, R.string.cp_imp_google_what, Act.FILE),
                Source("apple", R.string.cp_imp_apple, R.string.cp_imp_apple_hint, R.string.cp_imp_apple_what, Act.FILE),
                Source("edge", R.string.cp_imp_edge, R.string.cp_imp_edge_hint, R.string.cp_imp_edge_what, Act.FILE),
                Source("firefox", R.string.cp_imp_firefox, R.string.cp_imp_firefox_hint, R.string.cp_imp_csv_what, Act.FILE),
                Source("yandex", R.string.cp_imp_yandex, R.string.cp_imp_yandex_hint, R.string.cp_imp_csv_what, Act.FILE),
                Source("chromium", R.string.cp_imp_chromium, R.string.cp_imp_chromium_hint, R.string.cp_imp_csv_what, Act.FILE),
                Source("bitwarden", R.string.cp_imp_bitwarden, R.string.cp_imp_bitwarden_hint, R.string.cp_imp_bitwarden_what, Act.FILE),
                Source("1password", R.string.cp_imp_1password, R.string.cp_imp_1password_hint, R.string.cp_imp_1password_what, Act.FILE),
                Source("lastpass", R.string.cp_imp_lastpass, R.string.cp_imp_lastpass_hint, R.string.cp_imp_lastpass_what, Act.FILE),
                Source("proton", R.string.cp_imp_proton, R.string.cp_imp_proton_hint, R.string.cp_imp_proton_what, Act.FILE),
                Source("dashlane", R.string.cp_imp_dashlane, R.string.cp_imp_dashlane_hint, R.string.cp_imp_dashlane_what, Act.FILE),
                Source("keepass", R.string.cp_imp_keepass, R.string.cp_imp_keepass_hint, R.string.cp_imp_keepass_what, Act.FILE),
                Source("kaspersky", R.string.cp_imp_kaspersky, R.string.cp_imp_kaspersky_hint, R.string.cp_imp_kaspersky_what, Act.FILE),
                Source("other", R.string.cp_imp_other, R.string.cp_imp_other_hint, R.string.cp_imp_other_what, Act.FILE),
                Source("samsung", R.string.cp_imp_samsung, R.string.cp_imp_samsung_hint, R.string.cp_imp_manual_what, Act.NONE),
            ),
            R.string.cp_imp_group_codes to listOf(
                Source("ga", R.string.cp_imp_ga, R.string.cp_imp_ga_hint, R.string.cp_imp_ga_what, Act.QR),
                Source("msauth", R.string.cp_imp_msauth, R.string.cp_imp_msauth_hint, R.string.cp_imp_codes_manual_what, Act.NONE),
                Source("aegis", R.string.cp_imp_aegis, R.string.cp_imp_aegis_hint, R.string.cp_imp_aegis_what, Act.FILE),
                Source("2fas", R.string.cp_imp_2fas, R.string.cp_imp_2fas_hint, R.string.cp_imp_codes_all_what, Act.FILE),
                Source("lpauth", R.string.cp_imp_lpauth, R.string.cp_imp_lpauth_hint, R.string.cp_imp_codes_all_what, Act.FILE),
                Source("bwauth", R.string.cp_imp_bwauth, R.string.cp_imp_bwauth_hint, R.string.cp_imp_codes_all_what, Act.FILE),
                Source("otpauth", R.string.cp_imp_otpauth, R.string.cp_imp_otpauth_hint, R.string.cp_imp_codes_all_what, Act.FILE),
                Source("authy", R.string.cp_imp_authy, R.string.cp_imp_authy_hint, R.string.cp_imp_codes_manual_what, Act.NONE),
            ),
        )
    }
}
