package uk.zjd.cloudpass.home

import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.kunzisoft.keepass.R
import com.kunzisoft.keepass.database.MainCredential
import com.kunzisoft.keepass.database.ContextualDatabase
import com.kunzisoft.keepass.database.DatabaseTaskProvider.Companion.startDatabaseService
import com.kunzisoft.keepass.database.element.Database
import com.kunzisoft.keepass.database.element.Entry
import com.kunzisoft.keepass.database.element.Group
import com.kunzisoft.keepass.database.element.node.NodeHandler
import com.kunzisoft.keepass.otp.OtpElement
import com.kunzisoft.keepass.services.DatabaseTaskNotificationService
import com.kunzisoft.keepass.timeout.timeoutCopyToClipboard
import uk.zjd.cloudpass.importer.ImportException
import uk.zjd.cloudpass.importer.ImportFormat
import uk.zjd.cloudpass.importer.ImportHolder
import uk.zjd.cloudpass.importer.ImportItem
import uk.zjd.cloudpass.importer.ImportNeedsPassword
import uk.zjd.cloudpass.importer.ImportWrongPassword
import uk.zjd.cloudpass.importer.Importer
import uk.zjd.cloudpass.otp.Tokens
import java.util.concurrent.Executors

/**
 * Перенос в обе стороны (docs/SIMPLE-MODE.md, «Google, Apple и другие»): у Google Password Manager и Связки ключей iCloud
 * нет открытого API, поэтому — файлы CSV в их форматах; Google Authenticator — QR переноса.
 */
object Transfer {
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    /** Файл, из которого шёл последний импорт: после успеха предложить его удалить (в нём всё открытым текстом). */
    @Volatile var lastImportFile: Uri? = null

    /**
     * Файл экспорта другого менеджера → в открытую базу (группа «Импорт <дата>»). Разбор здесь, в памяти: если файл с паролем
     * (Aegis, 2FAS) — спросить пароль; показать, сколько чего нашлось; записи — службе базы через ImportHolder.
     * Содержимое файла не пишется ни в журнал, ни в сообщения.
     */
    fun import(a: HomeActivity, uri: Uri) {
        val name = try {
            a.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Exception) { null } ?: uri.lastPathSegment.orEmpty()
        io.execute {
            val data = try {
                a.contentResolver.openInputStream(uri)?.use { s ->
                    val b = s.readBytes()
                    if (b.size > 64 * 1024 * 1024) null else b
                }
            } catch (_: Exception) { null }
            main.post {
                if (data == null) a.toast(a.getString(R.string.cp_imp_cant_read)) else importBytes(a, name, data, uri, picked = true)
            }
        }
    }

    /** Байты файла экспорта (выбран здесь или пришёл «Поделиться»). [picked] — файл выбран здесь, к нему есть доступ надолго. */
    fun importBytes(a: HomeActivity, name: String, data: ByteArray, uri: Uri?, picked: Boolean) {
        when {
            Importer.detect(name, data) != ImportFormat.KEEPASS -> parseThenAsk(a, name, data, uri, null)
            picked && uri != null -> mergeKdbx(a, uri)
            else -> a.toast(a.getString(R.string.cp_imp_kdbx_pick))
        }
    }

    private fun parseThenAsk(a: HomeActivity, name: String, data: ByteArray, uri: Uri?, password: CharArray?) {
        io.execute {
            val r: Any = try { Importer.parse(name, data, password) } catch (e: ImportException) { e } catch (_: Exception) {
                ImportException(a.getString(R.string.cp_imp_bad_file))
            }
            main.post {
                if (a.isFinishing) return@post
                @Suppress("UNCHECKED_CAST")
                when (r) {
                    is ImportNeedsPassword -> askFilePassword(a, false) { pw -> parseThenAsk(a, name, data, uri, pw) }
                    is ImportWrongPassword -> askFilePassword(a, true) { pw -> parseThenAsk(a, name, data, uri, pw) }
                    is ImportException -> AlertDialog.Builder(a).setTitle(R.string.cp_imp_failed).setMessage(r.message)
                        .setPositiveButton(android.R.string.ok, null).show()
                    is List<*> -> confirm(a, r as List<ImportItem>, uri)
                }
            }
        }
    }

    private fun askFilePassword(a: HomeActivity, wrong: Boolean, go: (CharArray) -> Unit) {
        val box = TextInputLayout(a).apply {
            hint = a.getString(R.string.cp_imp_file_password)
            endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
            if (wrong) error = a.getString(R.string.cp_imp_wrong_password)
            setPadding(a.dp(20), a.dp(8), a.dp(20), 0)
        }
        val edit = TextInputEditText(box.context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            tag = "cp_imp_password"
        }
        box.addView(edit)
        AlertDialog.Builder(a).setTitle(R.string.cp_imp_file_locked).setView(box)
            .setPositiveButton(R.string.cp_imp_open) { _, _ ->
                val t = edit.text ?: return@setPositiveButton
                val pw = CharArray(t.length) { t[it] }
                t.clear()
                go(pw)
            }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    /** «Нашлось: N паролей, M кодов…» → в базу. */
    private fun confirm(a: HomeActivity, items: List<ImportItem>, uri: Uri?) {
        if (items.isEmpty()) { a.toast(a.getString(R.string.cp_imp_empty)); return }
        val s = Importer.summarize(items)
        val lines = mutableListOf(a.resources.getQuantityString(R.plurals.cp_imp_found_entries, s.total, s.total))
        if (s.passwords > 0) lines += a.resources.getQuantityString(R.plurals.cp_imp_found_passwords, s.passwords, s.passwords)
        if (s.codes > 0) lines += a.resources.getQuantityString(R.plurals.cp_imp_found_codes, s.codes, s.codes)
        if (s.passkeys > 0) lines += a.resources.getQuantityString(R.plurals.cp_imp_found_passkeys, s.passkeys, s.passkeys)
        if (s.notesOnly > 0) lines += a.resources.getQuantityString(R.plurals.cp_imp_found_notes, s.notesOnly, s.notesOnly)
        AlertDialog.Builder(a).setTitle(R.string.cp_imp_confirm_title)
            .setMessage(lines.joinToString("\n") + "\n\n" + a.getString(R.string.cp_imp_confirm_where))
            .setPositiveButton(R.string.cp_imp_confirm_go) { _, _ ->
                if (a.db()?.isReadOnly == true) { a.toast(a.getString(R.string.error_save_read_only)); return@setPositiveButton }
                ImportHolder.put(items)
                lastImportFile = uri
                a.applicationContext.startDatabaseService(Bundle().apply {
                    putParcelable(DatabaseTaskNotificationService.DATABASE_URI_KEY, ImportHolder.MARK)
                    putString(DatabaseTaskNotificationService.IMPORT_FILE_NAME_KEY, "")
                    putBoolean(DatabaseTaskNotificationService.SAVE_DATABASE_KEY, true) // сохранить и сразу отправить в облако
                }, DatabaseTaskNotificationService.ACTION_DATABASE_IMPORT_TASK)
            }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    /** После успешного импорта из файла: «Удалить файл экспорта?» — пароли в нём открытым текстом. */
    fun afterImport(a: HomeActivity, ok: Boolean, message: String?) {
        ImportHolder.clear()
        val uri = lastImportFile
        lastImportFile = null
        if (!ok) {
            AlertDialog.Builder(a).setTitle(R.string.cp_imp_failed).setMessage(message ?: a.getString(R.string.cp_imp_bad_file))
                .setPositiveButton(android.R.string.ok, null).show()
            return
        }
        if (uri == null) { a.toast(a.getString(R.string.cp_imported)); return }
        AlertDialog.Builder(a).setTitle(R.string.cp_imported).setMessage(R.string.cp_imp_delete_ask)
            .setPositiveButton(R.string.cp_imp_delete_yes) { _, _ ->
                val gone = try { android.provider.DocumentsContract.deleteDocument(a.contentResolver, uri) } catch (_: Exception) { false }
                a.toast(a.getString(if (gone) R.string.cp_imp_deleted else R.string.cp_imp_delete_manual))
            }
            .setNegativeButton(R.string.cp_imp_delete_no, null).show()
    }

    /** Файл KeePass (.kdbx): спросить его пароль и объединить с открытой базой (штатное «Объединить» KeePassDX). */
    /** «Объединить» запущено отсюда — о его конце сказать человеку (облачные слияния идут тем же действием молча). */
    @Volatile var mergeFromFile = false

    private fun mergeKdbx(a: HomeActivity, uri: Uri) {
        askFilePassword(a, false) { pw ->
            mergeFromFile = true
            a.applicationContext.startDatabaseService(Bundle().apply {
                putBoolean(DatabaseTaskNotificationService.SAVE_DATABASE_KEY, true)
                putParcelable(DatabaseTaskNotificationService.DATABASE_URI_KEY, uri)
                putParcelable(DatabaseTaskNotificationService.MAIN_CREDENTIAL_KEY, MainCredential(pw))
            }, DatabaseTaskNotificationService.ACTION_DATABASE_MERGE_TASK)
        }
    }

    /**
     * Прямой перенос без файла (FIDO Credential Exchange): Android 14+ и сервисы Google Play 26.21+ показывают менеджеры,
     * которые умеют отдавать данные (Google Менеджер паролей, Bitwarden, 1Password, Dashlane…). Ответ — JSON в формате CXF.
     */
    fun direct(a: HomeActivity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            AlertDialog.Builder(a).setTitle(R.string.cp_imp_direct).setMessage(R.string.cp_imp_direct_old_android)
                .setPositiveButton(android.R.string.ok, null).show()
            return
        }
        DirectImport.start(a, onJson = { json -> parseThenAsk(a, "transfer.json", json.toByteArray(), null, null) }) { kind ->
            if (kind == DirectImport.Fail.CANCELLED) return@start
            AlertDialog.Builder(a).setTitle(R.string.cp_imp_direct).setMessage(a.getString(when (kind) {
                DirectImport.Fail.NO_SOURCE -> R.string.cp_imp_direct_none
                DirectImport.Fail.NO_PLAY -> R.string.cp_imp_direct_no_play
                else -> R.string.cp_imp_direct_failed
            })).setPositiveButton(android.R.string.ok, null).show()
        }
    }

    fun confirmCsv(a: HomeActivity, go: () -> Unit) {
        AlertDialog.Builder(a).setTitle(R.string.cp_export_title).setMessage(R.string.cp_export_warning)
            .setPositiveButton(R.string.cp_export_go) { _, _ -> go() }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private class Row(val title: String, val url: String, val user: String, val password: String, val notes: String, val otp: String)

    private fun rows(db: Database): List<Row> {
        val out = mutableListOf<Row>()
        val root = db.rootGroup ?: return out
        val bin = db.recycleBin
        val templates = db.templatesGroup
        root.doForEachChild(object : NodeHandler<Entry>() {
            override fun operate(node: Entry): Boolean {
                val otp = try { node.getOtpElement()?.takeIf { it.secret != null }?.let { Tokens.uri(it) } } catch (_: Exception) { null }
                out += Row(node.title, node.url, node.username, String(node.password), node.notes, otp.orEmpty())
                return true
            }
        }, object : NodeHandler<Group>() {
            override fun operate(node: Group): Boolean = node != bin && node != templates
        }, false)
        return out
    }

    private fun csv(vararg v: String) = v.joinToString(",") { "\"" + it.replace("\"", "\"\"") + "\"" }

    /** google: name,url,username,password,note (passwords.google.com → Импорт); иначе Apple «Пароли»: Title,URL,Username,Password,Notes,OTPAuth. */
    fun exportCsv(a: HomeActivity, db: ContextualDatabase, uri: Uri, google: Boolean) {
        val list = rows(db)
        val app = a.applicationContext
        io.execute {
            val err = try {
                val sb = StringBuilder()
                if (google) {
                    sb.append("name,url,username,password,note\n")
                    list.forEach { sb.append(csv(it.title, it.url, it.user, it.password, it.notes)).append('\n') }
                } else {
                    sb.append("Title,URL,Username,Password,Notes,OTPAuth\n")
                    list.forEach { sb.append(csv(it.title, it.url, it.user, it.password, it.notes, it.otp)).append('\n') }
                }
                app.contentResolver.openOutputStream(uri, "wt")?.use { it.write(sb.toString().toByteArray(Charsets.UTF_8)) }
                    ?: throw java.io.IOException("файл не открылся")
                null
            } catch (e: Exception) { e.message ?: "ошибка" }
            main.post { a.toast(err ?: a.getString(R.string.cp_exported, list.size)) }
        }
    }

    // ── QR ──

    fun qr(text: String, size: Int): Bitmap {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 2))
        val px = IntArray(size * size)
        for (y in 0 until size) for (x in 0 until size) px[y * size + x] = if (m[x, y]) Color.BLACK else Color.WHITE
        return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
    }

    private fun showQrs(a: HomeActivity, title: String, note: String, texts: List<String>) {
        val size = minOf(a.resources.displayMetrics.widthPixels - a.dp(80), a.dp(320))
        val col = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL; setPadding(a.dp(16), a.dp(8), a.dp(16), a.dp(8)) }
        col.addView(TextView(a).apply { text = note; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f) })
        texts.forEachIndexed { i, t ->
            if (texts.size > 1) col.addView(TextView(a).apply {
                text = a.getString(R.string.cp_qr_n_of, i + 1, texts.size); gravity = Gravity.CENTER
                setPadding(0, a.dp(12), 0, a.dp(4))
            })
            col.addView(ImageView(a).apply {
                setImageBitmap(qr(t, size))
                setBackgroundColor(Color.WHITE)
                layoutParams = LinearLayout.LayoutParams(size, size).apply { topMargin = a.dp(6) }
            })
        }
        val dlg = AlertDialog.Builder(a).setTitle(title)
            .setView(ScrollView(a).apply { addView(col, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT) })
            .setPositiveButton(R.string.cp_done, null).create()
        dlg.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE) // в QR — секреты: без снимков экрана
        dlg.show()
    }

    private fun tokens(db: Database): List<OtpElement> {
        val out = mutableListOf<OtpElement>()
        val root = db.rootGroup ?: return out
        val bin = db.recycleBin
        root.doForEachChild(object : NodeHandler<Entry>() {
            override fun operate(node: Entry): Boolean {
                try { node.getOtpElement()?.takeIf { it.secret != null }?.let { out += it } } catch (_: Exception) {}
                return true
            }
        }, object : NodeHandler<Group>() {
            override fun operate(node: Group): Boolean = node != bin
        }, false)
        return out
    }

    fun exportToAuthenticator(a: HomeActivity, db: ContextualDatabase) {
        val uris = Tokens.migrationUris(tokens(db))
        if (uris.isEmpty()) { a.toast(a.getString(R.string.cp_empty_tokens)); return }
        AlertDialog.Builder(a).setTitle(R.string.cp_export_ga).setMessage(R.string.cp_export_ga_warning)
            .setPositiveButton(R.string.cp_show) { _, _ -> showQrs(a, a.getString(R.string.cp_export_ga), a.getString(R.string.cp_export_ga_how), uris) }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    fun showTokenQr(a: HomeActivity, db: ContextualDatabase, item: HomeItem) {
        val e = db.getEntryById(item.nodeId)?.getOtpElement() ?: return
        AlertDialog.Builder(a).setMessage(R.string.cp_export_ga_warning)
            .setPositiveButton(R.string.cp_show) { _, _ -> showQrs(a, item.title, a.getString(R.string.cp_token_qr_how), listOf(Tokens.uri(e))) }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    // ── генератор ──

    fun generatorDialog(a: HomeActivity) {
        val out = TextView(a).apply {
            typeface = android.graphics.Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTextIsSelectable(true)
            setPadding(a.dp(20), a.dp(16), a.dp(20), a.dp(8))
            text = TokenFlow.generate(20)
        }
        val dlg = AlertDialog.Builder(a).setTitle(R.string.cp_generator).setView(out)
            .setPositiveButton(R.string.cp_copy, null)
            .setNeutralButton(R.string.cp_generate_again, null)
            .setNegativeButton(android.R.string.cancel, null).show()
        dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { out.text = TokenFlow.generate(20) }
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            a.timeoutCopyToClipboard(a.getString(R.string.password), out.text, sensitive = true)
            a.toast(a.getString(R.string.cp_copied, a.getString(R.string.password)))
            dlg.dismiss()
        }
    }
}
