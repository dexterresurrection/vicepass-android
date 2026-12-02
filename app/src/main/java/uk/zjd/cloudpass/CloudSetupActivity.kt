package uk.zjd.cloudpass

import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.kunzisoft.keepass.R
import com.kunzisoft.keepass.activities.stylish.StylishActivity
import org.json.JSONObject
import uk.zjd.cloudpass.remote.GitHub
import uk.zjd.cloudpass.remote.Remotes
import uk.zjd.cloudpass.remote.WebDav
import java.util.concurrent.Executors

/**
 * «Где хранить пароли»: наше облако (вход аккаунтом), Яндекс Диск, Nextcloud/WebDAV, GitHub, Google Диск и другие
 * через файл (поставщик документов Android), или только на телефоне. Файл всегда зашифрован мастер-паролем.
 * Готово — RESULT_OK (первый экран продолжает: есть хранилище в облаке — откроет, нет — предложит создать).
 */
class CloudSetupActivity : StylishActivity() {
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    private val createDoc = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        uri?.let { pickedDocument(it) }
    }
    private val openDoc = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { pickedDocument(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val brand = Brand.get(this)
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(12), dp(16), dp(24)) }
        col.addView(TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); text = getString(R.string.cp_cloud_intro); alpha = 0.85f
        })
        col.addView(option("☁️", getString(R.string.cp_cloud_ours, brand.serviceName), getString(R.string.cp_cloud_ours_text)) { chooseOurs() })
        col.addView(option("🟡", getString(R.string.cp_cloud_yandex), getString(R.string.cp_cloud_yandex_text)) { webdavDialog(true) })
        col.addView(option("📁", getString(R.string.cp_cloud_google), getString(R.string.cp_cloud_google_text)) { safDialog() })
        col.addView(option("🐙", "GitHub", getString(R.string.cp_cloud_github_text)) { githubDialog() })
        col.addView(option("🌐", getString(R.string.cp_cloud_webdav), getString(R.string.cp_cloud_webdav_text)) { webdavDialog(false) })
        col.addView(option("📱", getString(R.string.cp_cloud_local), getString(R.string.cp_cloud_local_text)) { chooseLocal() })
        col.addView(TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); text = getString(R.string.cp_cloud_note); alpha = 0.75f
            setPadding(0, dp(14), 0, 0)
        })
        val bar = com.google.android.material.appbar.MaterialToolbar(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(bar, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            addView(ScrollView(this@CloudSetupActivity).apply { addView(col) },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        setContentView(root)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val i = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                androidx.core.view.WindowInsetsCompat.Type.displayCutout() or androidx.core.view.WindowInsetsCompat.Type.ime())
            v.setPadding(i.left, i.top, i.right, i.bottom)
            androidx.core.view.WindowInsetsCompat.CONSUMED
        }
        setSupportActionBar(bar)
        title = getString(R.string.cp_cloud_title)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
    }

    override fun onSupportNavigateUp(): Boolean { finish(); return true }

    private fun option(icon: String, title: String, text: String, click: () -> Unit) = MaterialCardView(this).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
        radius = dp(14).toFloat()
        isClickable = true
        setOnClickListener { click() }
        addView(LinearLayout(this@CloudSetupActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            addView(TextView(context).apply { this.text = icon; setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f); setPadding(0, 0, dp(12), 0) })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(context).apply { this.text = title; setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f); setTypeface(typeface, Typeface.BOLD) })
                addView(TextView(context).apply { this.text = text; setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); alpha = 0.8f })
            })
        })
    }

    private fun done() {
        setResult(RESULT_OK)
        // хранилище уже есть на телефоне — сразу отправить или слить с тем, что лежит в выбранном облаке
        if (CloudVault.file(this).exists()) CloudVault.syncNow(this) { }
        finish()
    }

    private fun busy(text: String): AlertDialog = AlertDialog.Builder(this).setMessage(text).setCancelable(false).show()

    /** Проверить и сохранить в фоне; ошибка — сообщение, окно настроек остаётся. */
    private fun connect(job: () -> Unit) {
        val dlg = busy(getString(R.string.cp_cloud_checking))
        io.execute {
            val err = try { job(); null } catch (e: Exception) { e.message ?: getString(R.string.cp_sync_error) }
            main.post {
                if (isFinishing || isDestroyed) return@post
                try { dlg.dismiss() } catch (_: Exception) {}
                if (err == null) { toast(getString(R.string.cp_cloud_connected)); done() } else toast(err)
            }
        }
    }

    // ── наше облако / только телефон ──

    private fun chooseOurs() {
        Cabinet.init(this)
        // настройки другого облака сбрасываем только после успешного входа (отмена входа ничего не ломает)
        if (Cabinet.loggedIn) { Remotes.set(this, Remotes.OURS, null); done(); return }
        LoginFlow.start(this) { ok -> if (ok) { Remotes.set(this, Remotes.OURS, null); done() } }
    }

    private fun chooseLocal() {
        Cabinet.init(this)
        val apply = { Remotes.set(this, Remotes.OURS, null); setResult(RESULT_OK); finish() }
        if (!Cabinet.loggedIn) { apply(); return }
        AlertDialog.Builder(this).setMessage(R.string.cp_logout_confirm)
            .setPositiveButton(R.string.cp_logout) { _, _ -> Cabinet.logout(); apply() }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    // ── WebDAV / Яндекс Диск ──

    private fun field(hint: String, password: Boolean = false, value: String = "") = EditText(this).apply {
        this.hint = hint
        setText(value)
        inputType = if (password) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        isSingleLine = true
    }

    private fun form(vararg views: android.view.View) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(8), dp(20), 0)
        views.forEach { addView(it) }
    }

    private fun linkButton(text: String, url: String) = MaterialButton(this, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
        this.text = text
        isAllCaps = false
        setOnClickListener { LoginFlow.open(this@CloudSetupActivity, url) }
    }

    private fun webdavDialog(yandex: Boolean) {
        val old = Remotes.config(this).takeIf { Remotes.kind(this) == Remotes.WEBDAV }
        val url = field(getString(R.string.cp_cloud_url), value = if (yandex) Remotes.YANDEX else old?.optString("url").orEmpty())
        val user = field(getString(if (yandex) R.string.cp_cloud_yandex_login else R.string.cp_cloud_login), value = old?.optString("user").orEmpty())
        val pass = field(getString(if (yandex) R.string.cp_cloud_app_password else R.string.cp_cloud_password), password = true)
        val hint = TextView(this).apply {
            text = getString(if (yandex) R.string.cp_cloud_yandex_hint else R.string.cp_cloud_webdav_hint, Remotes.FILE_NAME)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); alpha = 0.8f
        }
        val views = mutableListOf<android.view.View>(hint)
        if (yandex) views += linkButton(getString(R.string.cp_cloud_yandex_link), "https://id.yandex.ru/security/app-passwords")
        else views += url
        views += user
        views += pass
        AlertDialog.Builder(this).setTitle(if (yandex) getString(R.string.cp_cloud_yandex) else getString(R.string.cp_cloud_webdav))
            .setView(form(*views.toTypedArray()))
            .setPositiveButton(R.string.cp_cloud_connect) { _, _ ->
                val u = url.text.toString().trim()
                val l = user.text.toString().trim()
                val p = pass.text.toString()
                if (!u.startsWith("https://") && !u.startsWith("http://")) { toast(getString(R.string.cp_cloud_bad_url)); return@setPositiveButton }
                connect {
                    WebDav.check(u, l, p)
                    Remotes.set(this, Remotes.WEBDAV, JSONObject().put("url", u).put("user", l).put("pass", p))
                }
            }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    // ── GitHub ──

    private fun githubDialog() {
        val token = field(getString(R.string.cp_cloud_github_token), password = true)
        val hint = TextView(this).apply {
            text = getString(R.string.cp_cloud_github_hint, Remotes.GITHUB_REPO)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); alpha = 0.8f
        }
        AlertDialog.Builder(this).setTitle("GitHub")
            .setView(form(hint, linkButton(getString(R.string.cp_cloud_github_create), Remotes.GITHUB_TOKEN_URL), token))
            .setPositiveButton(R.string.cp_cloud_connect) { _, _ ->
                val t = token.text.toString().trim()
                if (t.isEmpty()) return@setPositiveButton
                connect { Remotes.set(this, Remotes.GITHUB, GitHub.connect(t)) }
            }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    // ── Google Диск и другие через поставщика документов ──

    private fun safDialog() {
        AlertDialog.Builder(this).setTitle(R.string.cp_cloud_google)
            .setMessage(getString(R.string.cp_cloud_google_how, Remotes.FILE_NAME))
            .setPositiveButton(R.string.cp_cloud_file_new) { _, _ -> runCatching { createDoc.launch(Remotes.FILE_NAME) } }
            .setNeutralButton(R.string.cp_cloud_file_existing) { _, _ -> runCatching { openDoc.launch(arrayOf("*/*")) } }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun pickedDocument(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        } catch (_: SecurityException) {
            toast(getString(R.string.cp_cloud_no_persist)); return
        }
        val name = try {
            contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Exception) { null } ?: Remotes.FILE_NAME
        val provider = uri.authority.orEmpty().let {
            when {
                it.contains("google.android.apps.docs") -> "Google Диск"
                it.contains("yandex") -> "Яндекс Диск"
                it.contains("dropbox") -> "Dropbox"
                it.contains("skydrive") || it.contains("onedrive") -> "OneDrive"
                else -> ""
            }
        }
        connect {
            Remotes.set(this, Remotes.SAF, JSONObject().put("uri", uri.toString())
                .put("name", if (provider.isEmpty()) name else "$provider · $name"))
        }
    }
}
