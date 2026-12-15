package uk.zjd.cloudpass.home

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.kunzisoft.keepass.R
import com.kunzisoft.keepass.activities.FileDatabaseSelectActivity
import com.kunzisoft.keepass.activities.MainCredentialActivity
import com.kunzisoft.keepass.activities.legacy.DatabaseModeActivity
import com.kunzisoft.keepass.database.ContextualDatabase
import com.kunzisoft.keepass.database.MainCredential
import com.kunzisoft.keepass.services.DatabaseTaskNotificationService
import com.kunzisoft.keepass.tasks.ActionRunnable
import uk.zjd.cloudpass.Brand
import uk.zjd.cloudpass.Cabinet
import uk.zjd.cloudpass.CloudSetupActivity
import uk.zjd.cloudpass.CloudVault
import uk.zjd.cloudpass.LoginFlow
import uk.zjd.cloudpass.Skins
import uk.zjd.cloudpass.remote.Remotes
import uk.zjd.cvdesign.CvSkin
import uk.zjd.cvdesign.CvSkinBackgroundView
import uk.zjd.cvdesign.CvSkinWindow
import java.util.concurrent.Executors

/**
 * Первый экран (значок программы). Хранилище уже есть — синхронизация и сразу мастер-пароль, без списка файлов.
 * Нет — «Войти в аккаунт» (есть хранилище в облаке → скачать и открыть; нет → придумать мастер-пароль, хранилище
 * создаётся само в папке программы и сразу уходит в облако), «Без аккаунта», «Другое облако», «Для опытных»
 * (прежний экран KeePassDX: свой файл, файл-ключ, аппаратный ключ). docs/SIMPLE-MODE.md.
 */
class StartActivity : DatabaseModeActivity() {
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var routed = false
    private var creating = false
    private lateinit var frame: FrameLayout
    /** Тема оформления (Skins): фон темы под экраном, содержимое — в окне темы; null — классический вид. */
    private var skin: CvSkin? = null
    private var bg: CvSkinBackgroundView? = null

    private val cloudSetup = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == RESULT_OK) {
            if (Remotes.configured(this)) prepareAfterChoice() else showCreate(null)
        }
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        PendingToken.take(intent)
        frame = FrameLayout(this)
        skin = Skins.shown(this)
        val screen = FrameLayout(this)
        screen.addView(frame, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        bg = Skins.under(this, screen, animate = true)
        setContentView(screen)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(frame) { v, insets ->
            val i = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                androidx.core.view.WindowInsetsCompat.Type.displayCutout() or androidx.core.view.WindowInsetsCompat.Type.ime())
            v.setPadding(i.left, i.top, i.right, i.bottom)
            androidx.core.view.WindowInsetsCompat.CONSUMED
        }
        showLoader(null)
        // база может быть уже открыта (вернулись в программу) — служба скажет это в onDatabaseRetrieved
        main.postDelayed({ route() }, 600)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        PendingToken.take(intent)
    }

    override fun onDatabaseRetrieved(database: ContextualDatabase) {
        super.onDatabaseRetrieved(database)
        if (database.loaded && !routed) goHome()
    }

    override fun onDatabaseActionFinished(database: ContextualDatabase, actionTask: String, result: ActionRunnable.Result) {
        super.onDatabaseActionFinished(database, actionTask, result)
        if (actionTask != DatabaseTaskNotificationService.ACTION_DATABASE_CREATE_TASK) return
        creating = false
        if (result.isSuccess) {
            goHome()
        } else {
            toast(result.message ?: getString(R.string.error_create_database_file))
            showCreate(null)
        }
    }

    /**
     * База открыта: на главный экран через экран мастер-пароля KeePassDX (он сам перейдёт дальше). Тогда под главным
     * всегда лежит мастер-пароль, и «Закрыть хранилище» возвращает к нему, как в KeePassDX.
     */
    private fun goHome() {
        routed = true
        val uri = (mDatabase ?: ContextualDatabase.getInstance()).fileUri
        if (CloudVault.isCloud(this, uri)) {
            try { MainCredentialActivity.launch(this, CloudVault.uri(this), null, null) } catch (_: Exception) { HomeActivity.launch(this) }
        } else HomeActivity.launch(this)
        finish()
    }

    /** База уже открыта в этом процессе (служба могла ещё не ответить): никакой синхронизации файла под открытой базой. */
    private fun vaultOpen() = mDatabase?.loaded == true || ContextualDatabase.getInstance().loaded || CloudVault.open

    private fun route() {
        if (routed || isFinishing) return
        if (vaultOpen()) { goHome(); return }
        if (CloudVault.file(this).exists()) { openVault(); return }
        showWelcome()
    }

    // ── экраны ──

    /** [still] — экран с вводом мастер-пароля: небо и сцена темы без движения за полями. */
    private fun page(still: Boolean = false, build: LinearLayout.() -> Unit) {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(28), dp(24), dp(24))
            build()
        }
        frame.removeAllViews()
        val s = skin
        bg?.animate = !still
        // в теме оформления — окно темы поверх неба (сцена внизу видна под окном и по бокам)
        val content: View = if (s == null) col else LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
            col.background = CvSkinWindow.drawable(context, s, 20f)
            col.setPadding(dp(20), dp(18), dp(20), dp(18))
            addView(col, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        frame.addView(ScrollView(this).apply { isFillViewport = true; addView(content) },
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun LinearLayout.logo() {
        val brand = Brand.get(this@StartActivity)
        addView(ImageView(context).apply {
            setImageResource(if (brand.vice) R.mipmap.ic_launcher_vice else R.mipmap.ic_launcher)
            layoutParams = LinearLayout.LayoutParams(dp(88), dp(88)).apply { topMargin = dp(12) }
        })
        addView(TextView(context).apply {
            text = brand.name
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f); setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            textAlignment = View.TEXT_ALIGNMENT_CENTER // тема KeePassDX задаёт viewStart
            setPadding(0, dp(10), 0, 0)
            skin?.let { setTextColor(it.text.toInt()) }
        })
    }

    private fun LinearLayout.label(text: String, size: Float = 15f, alpha: Float = 0.85f) = TextView(context).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        this.alpha = alpha
        skin?.let { setTextColor(it.text.toInt()) }
        gravity = Gravity.CENTER
        textAlignment = View.TEXT_ALIGNMENT_CENTER
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
    }.also { addView(it) }

    private fun LinearLayout.button(text: String, style: Int, click: () -> Unit) = MaterialButton(context, null, style).apply {
        this.text = text
        isAllCaps = false
        setOnClickListener { click() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
    }.also { addView(it) }

    private val primary = com.google.android.material.R.attr.materialButtonStyle
    private val outlined = com.google.android.material.R.attr.materialButtonOutlinedStyle
    private val textual = com.google.android.material.R.attr.borderlessButtonStyle

    private fun showLoader(text: String?) {
        page {
            logo()
            addView(ProgressBar(context).apply {
                layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply { topMargin = dp(32) }
            })
            if (text != null) label(text)
        }
    }

    private fun showWelcome(error: String? = null) {
        val brand = Brand.get(this)
        page {
            logo()
            label(getString(R.string.cp_start_subtitle))
            // сеть подвела после входа — сказать прямо здесь; «Войти» повторит поиск без нового кода
            error?.let { label("⚠ $it", 14f, 1f).setTextColor(0xFFFF8A80.toInt()) }
            addView(View(context), LinearLayout.LayoutParams(1, dp(24)))
            button(getString(R.string.cp_start_login, brand.serviceName), primary) { login() }.tag = "cp_start_login"
            label(getString(R.string.cp_start_login_text), 13f, 0.7f)
            button(getString(R.string.cp_start_local), outlined) {
                Remotes.set(this@StartActivity, Remotes.OURS, null)
                showCreate(null)
            }
            button(getString(R.string.cp_start_other_cloud), outlined) {
                cloudSetup.launch(Intent(this@StartActivity, CloudSetupActivity::class.java))
            }
            addView(View(context), LinearLayout.LayoutParams(1, dp(16)))
            button("⚙  " + getString(R.string.cp_start_advanced), textual) {
                FileDatabaseSelectActivity.launch(this@StartActivity)
            }
        }
    }

    private fun showCreate(note: String?) {
        page(still = true) {
            logo()
            label(getString(R.string.cp_create_title), 20f, 1f).setTypeface(null, Typeface.BOLD)
            note?.let { label(it, 14f, 0.9f) }
            label(getString(R.string.cp_master_rules), 13f, 0.75f)
            val pw = passwordField(getString(R.string.cp_master_hint))
            val pw2 = passwordField(getString(R.string.cp_master_repeat))
            addView(pw.first)
            addView(pw2.first)
            label(getString(R.string.cp_create_where, where()), 12f, 0.7f)
            button(getString(R.string.cp_create_button), primary) {
                val a = pw.second.text?.toString().orEmpty()
                val b = pw2.second.text?.toString().orEmpty()
                pw.first.error = null; pw2.first.error = null
                when {
                    a.length < MIN_MASTER -> pw.first.error = getString(R.string.cp_master_short, MIN_MASTER)
                    a != b -> pw2.first.error = getString(R.string.error_pass_match)
                    else -> create(a.toCharArray())
                }
            }.tag = "cp_create"
            button(getString(R.string.cp_back), textual) { showWelcome() }
        }
    }

    private fun where(): String = when {
        !Remotes.configured(this) -> getString(R.string.cp_where_phone)
        Remotes.kind(this) == Remotes.OURS -> getString(R.string.cp_cloud_ours, Brand.get(this).serviceName)
        else -> Remotes.label(this)
    }

    private fun LinearLayout.passwordField(hint: String): Pair<TextInputLayout, TextInputEditText> {
        val box = TextInputLayout(context, null, com.google.android.material.R.attr.textInputStyle).apply {
            this.hint = hint
            endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
        }
        val edit = TextInputEditText(box.context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            isSingleLine = true
        }
        box.addView(edit)
        return box to edit
    }

    // ── действия ──

    private fun login() {
        Cabinet.init(this)
        if (Cabinet.loggedIn) { // вход уже есть (например, сеть подвела при поиске хранилища) — без нового кода
            Remotes.set(this, Remotes.OURS, null)
            prepareAfterChoice()
            return
        }
        LoginFlow.start(this) { ok ->
            if (ok) {
                Remotes.set(this, Remotes.OURS, null)
                prepareAfterChoice()
            }
        }
    }

    /** Облако выбрано: есть там хранилище — скачать и спросить мастер-пароль; нет — придумать мастер-пароль. */
    private fun prepareAfterChoice() {
        showLoader(getString(R.string.cp_start_searching))
        val app = applicationContext
        io.execute {
            val r = runCatching { CloudVault.prepareOpen(app) }
            main.post {
                if (isFinishing) return@post
                r.onSuccess { state ->
                    when (state) {
                        CloudVault.Opening.READY, CloudVault.Opening.OFFLINE -> unlock()
                        CloudVault.Opening.NO_VAULT -> showCreate(getString(R.string.cp_start_new_vault))
                        CloudVault.Opening.LOGIN -> showWelcome()
                    }
                }.onFailure { e ->
                    val msg = e.message ?: getString(R.string.cp_sync_error)
                    toast(msg)
                    if (CloudVault.file(app).exists()) unlock() else showWelcome(msg)
                }
            }
        }
    }

    /** Хранилище на телефоне есть: сначала подтянуть облако (чтобы не открыть старую копию), потом мастер-пароль. */
    private fun openVault() {
        Cabinet.init(this)
        if (vaultOpen()) { goHome(); return }
        if (!Remotes.configured(this)) { unlock(); return }
        showLoader(getString(R.string.cp_syncing))
        val app = applicationContext
        io.execute {
            val r = runCatching { CloudVault.prepareOpen(app) }
            main.post {
                if (isFinishing) return@post
                r.exceptionOrNull()?.let { toast(it.message ?: getString(R.string.cp_sync_error)) }
                if (CloudVault.file(app).exists()) unlock() else showWelcome()
            }
        }
    }

    private fun unlock() {
        routed = true
        try {
            MainCredentialActivity.launch(this, CloudVault.uri(this), null, null)
            finish()
        } catch (e: Exception) {
            routed = false
            toast(e.message ?: getString(R.string.error_load_database))
            showWelcome()
        }
    }

    private fun create(password: CharArray) {
        if (creating) return
        creating = true
        CloudVault.dir(this)
        showLoader(getString(R.string.cp_creating))
        try {
            mDatabaseViewModel.createDatabase(CloudVault.uri(this), MainCredential(password))
            // служба не запустилась (например, закрыли окно разрешения уведомлений) — не крутить загрузчик вечно
            main.postDelayed({
                if (creating && !routed && !isFinishing && mDatabase?.loaded != true) {
                    creating = false
                    showCreate(getString(R.string.error_create_database_file))
                }
            }, 60_000)
        } catch (e: Exception) {
            creating = false
            toast(e.message ?: getString(R.string.error_create_database_file))
            showCreate(null)
        }
    }

    companion object {
        const val MIN_MASTER = 8

        fun launch(context: Context) {
            context.startActivity(Intent(context, StartActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
        }
    }
}
