package uk.zjd.cloudpass.home

import android.content.ClipboardManager
import android.content.Context
import android.text.InputType
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.kunzisoft.keepass.R
import com.kunzisoft.keepass.model.EntryInfo
import com.kunzisoft.keepass.otp.OtpElement
import com.kunzisoft.keepass.otp.OtpEntryFields
import com.kunzisoft.keepass.otp.OtpType
import com.kunzisoft.keepass.otp.TokenCalculator
import com.kunzisoft.keepass.timeout.timeoutCopyToClipboard
import uk.zjd.cloudpass.otp.Tokens
import java.security.SecureRandom
import java.util.Locale

/** Добавление «как в менеджере Google»: пароль — четыре поля, токен — QR, картинка, ключ, перенос из Authenticator. */
object TokenFlow {

    private fun HomeActivity.box(vararg v: View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(8), dp(20), 0)
        v.forEach { addView(it) }
    }

    private fun HomeActivity.input(hint: String, type: Int = InputType.TYPE_CLASS_TEXT, toggle: Boolean = false): Pair<TextInputLayout, TextInputEditText> {
        val l = TextInputLayout(this, null, com.google.android.material.R.attr.textInputStyle).apply {
            this.hint = hint
            if (toggle) endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) }
        }
        val e = TextInputEditText(l.context).apply { inputType = type; isSingleLine = type != (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE) }
        l.addView(e)
        return l to e
    }

    /** Постоянная подсказка в окне добавления (мелкий текст, не всплывает и не исчезает). */
    private fun HomeActivity.tip(text: String, top: Int = 6) = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        alpha = 0.85f
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(top) }
    }

    // ── пароль ──

    fun passwordDialog(a: HomeActivity) = with(a) {
        val site = input(getString(R.string.cp_add_site), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        val login = input(getString(R.string.cp_login_field), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        val pass = input(getString(R.string.password), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, toggle = true)
        val gen = MaterialButton(this, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
            text = getString(R.string.cp_generate); isAllCaps = false
            setOnClickListener { pass.second.setText(generate(20)) }
        }
        val note = input(getString(R.string.cp_add_note), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE)
        site.first.tag = "cp_add_site"; login.first.tag = "cp_add_login"; pass.first.tag = "cp_add_password"
        val dlg = AlertDialog.Builder(this).setTitle(R.string.cp_add_password)
            .setView(android.widget.ScrollView(this).apply {
                addView(box(tip(getString(R.string.cp_add_pw_hint), 0), site.first, login.first, pass.first, gen,
                    tip(getString(R.string.cp_add_pw_gen_hint), 0), note.first, tip(getString(R.string.cp_add_pw_do), 10)))
            })
            .setPositiveButton(R.string.cp_save, null)
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val s = site.second.text?.toString()?.trim().orEmpty()
            val u = login.second.text?.toString()?.trim().orEmpty()
            val p = pass.second.text?.toString().orEmpty()
            if (s.isEmpty() && u.isEmpty()) { site.first.error = getString(R.string.cp_add_need_site); return@setOnClickListener }
            val info = EntryInfo().apply {
                val looksUrl = s.contains('.') && !s.contains(' ')
                title = if (looksUrl) hostOf(s) else s.ifEmpty { u }
                url = if (looksUrl) (if (s.startsWith("http://") || s.startsWith("https://")) s else "https://$s") else ""
                username = u
                password = p.toCharArray()
                notes = note.second.text?.toString().orEmpty()
            }
            HomeOpsRunnable.add(this, listOf(info))
            dlg.dismiss()
        }
    }

    private fun hostOf(s: String) = s.substringAfter("://", s).substringBefore('/').substringBefore('?').removePrefix("www.")

    fun generate(len: Int): String {
        val sets = listOf("abcdefghijkmnopqrstuvwxyz", "ABCDEFGHJKLMNPQRSTUVWXYZ", "23456789", "!@#\$%^&*-_=+?")
        val all = sets.joinToString("")
        val r = SecureRandom()
        while (true) {
            val s = String(CharArray(len) { all[r.nextInt(all.length)] })
            if (sets.all { set -> s.any { it in set } }) return s
        }
    }

    // ── токен ──

    /** «Добавить токен»: способы, у каждого — когда он нужен (подсказка на самом окне, не исчезает). */
    fun tokenSheet(a: HomeActivity) = with(a) {
        val items = listOf(
            Triple(getString(R.string.cp_token_scan), getString(R.string.cp_token_scan_text)) { scan() },
            Triple(getString(R.string.cp_token_manual), getString(R.string.cp_token_manual_text)) { manualDialog(this) },
            Triple(getString(R.string.cp_token_paste), getString(R.string.cp_token_paste_text)) { pasteLink(this) },
            Triple(getString(R.string.cp_import_ga), getString(R.string.cp_import_ga_text)) { scan(migration = true) },
        )
        var dlg: AlertDialog? = null
        val col = box(tip(getString(R.string.cp_tok_how), 0))
        val tv = TypedValue().also { theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true) }
        for ((title, text, act) in items) {
            col.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(4), dp(10), dp(4), dp(10))
                setBackgroundResource(tv.resourceId)
                isClickable = true
                addView(TextView(context).apply { this.text = title; setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f); setTypeface(typeface, android.graphics.Typeface.BOLD) })
                addView(TextView(context).apply { this.text = text; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); alpha = 0.8f })
                setOnClickListener { dlg?.dismiss(); act() }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        dlg = AlertDialog.Builder(this).setTitle(R.string.cp_add_token)
            .setView(android.widget.ScrollView(this).apply { addView(col) })
            .setNegativeButton(android.R.string.cancel, null).show()
        Unit
    }

    private fun pasteLink(a: HomeActivity) {
        val cm = a.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(a)?.toString().orEmpty()
        if (text.isBlank()) { a.toast(a.getString(R.string.cp_token_clipboard_empty)); return }
        onScanned(a, text)
    }

    fun manualDialog(a: HomeActivity) = with(a) {
        val issuer = input(getString(R.string.cp_token_issuer))
        val account = input(getString(R.string.cp_token_account), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        val key = input(getString(R.string.cp_token_key), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        val more = CheckBox(this).apply { text = getString(R.string.cp_token_more) }
        val hotp = CheckBox(this).apply { text = getString(R.string.cp_token_hotp) }
        val algo = Spinner(this).apply { adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, listOf("SHA1", "SHA256", "SHA512")) }
        val digits = input(getString(R.string.cp_token_digits), InputType.TYPE_CLASS_NUMBER).also { it.second.setText("6") }
        val period = input(getString(R.string.cp_token_period), InputType.TYPE_CLASS_NUMBER).also { it.second.setText("30") }
        val extra = box(hotp, TextView(this).apply { text = getString(R.string.cp_token_algorithm); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f) },
            algo, digits.first, period.first).apply { setPadding(0, 0, 0, 0); visibility = View.GONE }
        more.setOnCheckedChangeListener { _, on -> extra.visibility = if (on) View.VISIBLE else View.GONE }
        val dlg = AlertDialog.Builder(this).setTitle(R.string.cp_token_manual)
            .setView(android.widget.ScrollView(this).apply { addView(box(tip(getString(R.string.cp_token_manual_hint), 0), issuer.first, account.first, key.first, more, extra)) })
            .setPositiveButton(R.string.cp_save, null)
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val e = Tokens.manual(
                issuer = issuer.second.text?.toString().orEmpty(),
                account = account.second.text?.toString().orEmpty(),
                secret = key.second.text?.toString().orEmpty(),
                hotp = more.isChecked && hotp.isChecked,
                algorithm = if (more.isChecked) TokenCalculator.HashAlgorithm.values()[algo.selectedItemPosition] else TokenCalculator.OTP_DEFAULT_ALGORITHM,
                digits = if (more.isChecked) digits.second.text.toString().toIntOrNull() ?: 6 else 6,
                period = if (more.isChecked) period.second.text.toString().toIntOrNull() ?: 30 else 30,
            )
            if (e == null) { key.first.error = getString(R.string.cp_token_bad_key); return@setOnClickListener }
            if (issuer.second.text.isNullOrBlank() && account.second.text.isNullOrBlank()) {
                issuer.first.error = getString(R.string.cp_add_need_site); return@setOnClickListener
            }
            dlg.dismiss()
            addTokens(this, listOf(e))
        }
    }

    /** Текст из QR, ссылки или буфера: один код — добавить (или к записи с тем же сервисом), перенос — все разом. */
    fun onScanned(a: HomeActivity, text: String, external: Boolean = false) {
        val p = Tokens.parse(text)
        if (p.elements.isEmpty()) { a.toast(a.getString(R.string.cp_token_not_otp)); return }
        if (p.elements.size == 1) {
            if (!external) { addTokens(a, p.elements); return }
            // пришло из другого приложения или со страницы — без согласия ничего не добавляем
            val e = p.elements[0]
            AlertDialog.Builder(a).setTitle(R.string.cp_add_token)
                .setMessage(a.getString(R.string.cp_token_add_one, Tokens.titleOf(e) +
                    (if (e.isNamePopulated() && e.name != Tokens.titleOf(e)) " (${e.name})" else "")))
                .setPositiveButton(R.string.cp_add) { _, _ -> addTokens(a, p.elements) }
                .setNegativeButton(android.R.string.cancel, null).show()
            return
        }
        AlertDialog.Builder(a).setTitle(R.string.cp_import_ga)
            .setMessage(a.getString(R.string.cp_token_many, p.elements.size) +
                (if (p.skipped > 0) "\n" + a.getString(R.string.cp_token_skipped, p.skipped) else ""))
            .setPositiveButton(R.string.cp_add) { _, _ -> addTokens(a, p.elements) }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun addTokens(a: HomeActivity, list: List<OtpElement>) {
        val db = a.db() ?: return
        if (list.size == 1) {
            val e = list[0]
            val issuer = e.issuer.takeIf { e.isIssuerPopulated() }?.lowercase(Locale.ROOT).orEmpty()
            // у этого сервиса уже есть пароль без кода — предложить положить код к нему
            val match = if (issuer.length < 2) null else HomeData.collect(db).firstOrNull {
                it.otp == null && it.hasPassword && (it.title.lowercase(Locale.ROOT).contains(issuer) || it.url.lowercase(Locale.ROOT).contains(issuer))
            }
            if (match != null) {
                AlertDialog.Builder(a).setMessage(a.getString(R.string.cp_token_attach, match.title, match.user))
                    .setPositiveButton(R.string.cp_token_attach_yes) { _, _ -> attach(a, match, e) }
                    .setNegativeButton(R.string.cp_token_attach_no) { _, _ -> addNew(a, list) }
                    .show()
                return
            }
        }
        addNew(a, list)
    }

    private fun addNew(a: HomeActivity, list: List<OtpElement>) {
        a.pendingToast = a.resources.getQuantityString(R.plurals.cp_tokens_added, list.size, list.size)
        HomeOpsRunnable.add(a, list.map { Tokens.newEntry(it) })
        a.showTokens()
    }

    private fun attach(a: HomeActivity, item: HomeItem, e: OtpElement) {
        val db = a.db() ?: return
        val info = db.getEntryInfoById(item.nodeId, raw = true) ?: return
        Tokens.attach(info, e)
        a.updateEntry(info)
        a.showTokens()
    }

    /** HOTP: показать следующий код (счётчик в записи +1) и скопировать его. */
    fun nextHotp(a: HomeActivity, item: HomeItem) {
        val db = a.db() ?: return
        val info = db.getEntryInfoById(item.nodeId, raw = true) ?: return
        val field = info.customFields.firstOrNull { it.name == Tokens.OTP_FIELD } ?: run {
            a.toast(a.getString(R.string.cp_hotp_edit)); return
        }
        val e = OtpEntryFields.parseOTPUri(field.protectedValue.toString()) ?: return
        if (e.type != OtpType.HOTP) return
        val code = String(e.token)
        try { e.counter = e.counter + 1 } catch (_: NumberFormatException) { return }
        Tokens.attach(info, e)
        a.updateEntry(info)
        a.timeoutCopyToClipboard(a.getString(R.string.cp_code), code, sensitive = true)
        android.widget.Toast.makeText(a, a.getString(R.string.cp_hotp_code, code), android.widget.Toast.LENGTH_LONG).show()
    }
}
