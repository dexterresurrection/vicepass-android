package uk.zjd.cloudpass

import android.app.Activity
import android.graphics.Paint
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.google.android.material.color.MaterialColors
import com.google.android.material.textfield.TextInputLayout
import com.kunzisoft.keepass.R

/**
 * Экран мастер-пароля KeePassDX (MainCredentialActivity) для хранилища простого режима (CloudVault): владелец 15.12.2026 —
 * «юзера автоматически переносит на экран с vault.kdbx и он не понимает что ему вообще делать». Здесь: вместо имени файла —
 * «Хранилище паролей», без файла-ключа, аппаратного ключа и переключателей, поле «Мастер-пароль», кнопка «Открыть» и
 * постоянные подсказки прямо в окне ввода (что ввести, что нажать, почему хранилище закрылось, «Забыли мастер-пароль?»).
 * Механика KeePassDX (загрузка, отпечаток, блокировка) не меняется. Свой файл KeePass («Для опытных») — прежний экран.
 */
object SimpleUnlock {
    private fun dp(a: Activity, v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), a.resources.displayMetrics).toInt()

    /** [found] — хранилище только что нашлось в аккаунте (первый вход на этом устройстве). */
    fun apply(a: Activity, found: Boolean) {
        val skin = Skins.shown(a)
        a.findViewById<TextView>(R.id.filename)?.text = a.getString(R.string.cp_unlock_vault)
        a.findViewById<View>(R.id.container_key_file)?.visibility = View.GONE
        a.findViewById<View>(R.id.container_hardware_key)?.visibility = View.GONE
        // переключатель «пароль» включается сам при вводе — человеку он не нужен
        a.findViewById<View>(R.id.password_checkbox)?.visibility = View.GONE
        a.findViewById<View>(R.id.password_input_container)?.let { c ->
            c.layoutParams = c.layoutParams.apply { width = ViewGroup.LayoutParams.MATCH_PARENT }
        }
        a.findViewById<TextInputLayout>(R.id.password_input_layout)?.hint = a.getString(R.string.cp_master_hint)
        a.findViewById<TextView>(R.id.password_text_view)?.hint = null
        a.findViewById<Button>(R.id.activity_password_open_button)?.text = a.getString(R.string.cp_open)
        val box = a.findViewById<LinearLayout>(R.id.unlock_container) ?: return
        if (box.findViewWithTag<View>(TAG_TOP) != null) return
        val lp = { top: Int -> LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(a, top) } }
        val top = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            tag = TAG_TOP
            setPadding(dp(a, 4), dp(a, 6), dp(a, 4), dp(a, 4))
            addView(Hints.text(a, skin, a.getString(R.string.cp_unlock_title), 18f, bold = true), lp(0))
            addView(Hints.text(a, skin, a.getString(if (found) R.string.cp_unlock_found else R.string.cp_unlock_what), 14f), lp(4))
        }
        box.addView(top, 0)
        val bottom = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(a, 4), dp(a, 2), dp(a, 4), 0)
            addView(Hints.text(a, skin, a.getString(R.string.cp_unlock_do), 14f), lp(6))
            addView(Hints.text(a, skin, a.getString(R.string.cp_unlock_auto), 13f, dim = true), lp(6))
            addView(Hints.text(a, skin, a.getString(R.string.cp_unlock_forgot), 15f, bold = true).apply {
                paintFlags = paintFlags or Paint.UNDERLINE_TEXT_FLAG
                setTextColor(skin?.accent?.toInt() ?: MaterialColors.getColor(this, com.google.android.material.R.attr.colorPrimary))
                setPadding(0, dp(a, 8), 0, dp(a, 6))
                isClickable = true
                isFocusable = true
                setOnClickListener { forgot(a) }
            }, lp(4))
        }
        // сразу под полем пароля (строки файла-ключа и аппаратного ключа скрыты)
        val pwRow = a.findViewById<View>(R.id.password_input_container)
        box.addView(bottom, (box.indexOfChild(pwRow) + 1).coerceIn(1, box.childCount))
    }

    private fun forgot(a: Activity) {
        AlertDialog.Builder(a).setTitle(R.string.cp_unlock_forgot)
            .setMessage(R.string.cp_unlock_forgot_text)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    private const val TAG_TOP = "cp_unlock_hint"
}
