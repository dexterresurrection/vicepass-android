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
import uk.zjd.cloudpass.CabinetAccount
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
    /** Какой экран показан (переживает поворот): первый экран, «Где хранить?», «Где ваше хранилище?», мастер-пароль. */
    private var screen = SCREEN_WELCOME
    /** «Перенести пароли из другого менеджера»: шаг 1 — создать хранилище, шаг 2 — экран переноса сам после открытия. */
    private var importFlow = false
    private var createNote: String? = null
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
        val root = FrameLayout(this)
        root.addView(frame, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        bg = Skins.under(this, root, animate = true)
        setContentView(root)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(frame) { v, insets ->
            val i = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                androidx.core.view.WindowInsetsCompat.Type.displayCutout() or androidx.core.view.WindowInsetsCompat.Type.ime())
            v.setPadding(i.left, i.top, i.right, i.bottom)
            androidx.core.view.WindowInsetsCompat.CONSUMED
        }
        savedInstanceState?.let {
            screen = it.getString(STATE_SCREEN) ?: SCREEN_WELCOME
            importFlow = it.getBoolean(STATE_IMPORT, false)
            createNote = it.getString(STATE_NOTE)
        }
        showLoader(null)
        // база может быть уже открыта (вернулись в программу) — служба скажет это в onDatabaseRetrieved
        main.postDelayed({ route() }, if (savedInstanceState != null) 0L else 600L)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_SCREEN, screen)
        outState.putBoolean(STATE_IMPORT, importFlow)
        createNote?.let { outState.putString(STATE_NOTE, it) }
    }

    /** Системная «Назад» на вложенных экранах — на шаг назад, а не выход из программы. */
    override fun onDatabaseBackPressed() {
        if (!creating && screen != SCREEN_WELCOME && !routed) { back(); return }
        super.onDatabaseBackPressed()
    }

    private fun back() {
        when (screen) {
            SCREEN_CREATE -> if (createNote != null) showWelcome() else showWhere(importFlow) // «Только на этом телефоне» — к выбору места
            else -> showWelcome()
        }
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
        when (screen) { // после поворота — тот же экран
            SCREEN_WHERE -> showWhere(importFlow)
            SCREEN_HAVE -> showHave()
            SCREEN_CREATE -> showCreate(createNote)
            SCREEN_VICE_SOON -> { Cabinet.init(this); if (Cabinet.loggedIn) showViceSoon() else showWelcome() }
            else -> showWelcome()
        }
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

    /** Вложенные экраны (где хранить, где хранилище, мастер-пароль): значок и имя строкой — чтобы кнопки помещались без прокрутки. */
    private fun LinearLayout.logoSmall() {
        val brand = Brand.get(this@StartActivity)
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(ImageView(context).apply { setImageResource(if (brand.vice) R.mipmap.ic_launcher_vice else R.mipmap.ic_launcher) },
                LinearLayout.LayoutParams(dp(40), dp(40)))
            addView(TextView(context).apply {
                text = brand.name
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f); setTypeface(typeface, Typeface.BOLD)
                setPadding(dp(10), 0, 0, 0)
                skin?.let { setTextColor(it.text.toInt()) }
            })
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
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

    /** Подсказка экрана — окно темы или мягкая карточка, не исчезает. */
    private fun LinearLayout.hint(title: String?, vararg lines: String, tag: String? = null) =
        uk.zjd.cloudpass.Hints.box(context, skin, title, lines.toList(), tag).also {
            addView(it, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) })
        }

    private fun LinearLayout.option(icon: String, title: String, text: String, primary: Boolean = false, tag: String? = null, click: () -> Unit) {
        addView(uk.zjd.cloudpass.Hints.option(context, skin, icon, title, text, primary, tag, click))
    }

    private fun LinearLayout.heading(text: String) = label(text, 22f, 1f).apply { setTypeface(null, Typeface.BOLD); setPadding(0, dp(6), 0, 0) }

    /**
     * Первый экран (владелец 15.12.2026: «юзер попав в приложение должен видеть юзер френдли экран где он четко понимает
     * куда и для чего тыкнуть»): четыре крупных действия, у каждого — для чего оно; подсказка сверху не исчезает.
     */
    private fun showWelcome(error: String? = null) {
        val brand = Brand.get(this)
        screen = SCREEN_WELCOME
        importFlow = false
        createNote = null
        HomeData.setImportAfterOpen(this, false)
        page {
            logo()
            label(getString(R.string.cp_start_subtitle))
            // сеть подвела после входа — сказать прямо здесь; «Войти» повторит поиск без нового кода
            error?.let { label("⚠ $it", 14f, 1f).setTextColor(0xFFFF8A80.toInt()) }
            hint(null, getString(R.string.cp_w_hint), tag = "cp_hint_welcome")
            option("🔐", getString(R.string.cp_w_new), getString(R.string.cp_w_new_text), primary = true, tag = "cp_start_new") { showWhere(false) }
            option("📲", getString(R.string.cp_w_have), getString(R.string.cp_w_have_text, brand.name), tag = "cp_start_have") { showHave() }
            option("⇄", getString(R.string.cp_w_import), getString(R.string.cp_w_import_text), tag = "cp_start_import") { showWhere(true) }
            option("☁", getString(R.string.cp_w_login_any), getString(R.string.cp_w_login_choice), tag = "cp_start_login") { login() }
            addView(View(context), LinearLayout.LayoutParams(1, dp(12)))
            button("⚙  " + getString(R.string.cp_start_advanced), textual) {
                FileDatabaseSelectActivity.launch(this@StartActivity)
            }
        }
    }

    /** «Где хранить пароли?» — после «Создать хранилище» и «Перенести пароли» ([forImport]: шаг 1 из 2). */
    private fun showWhere(forImport: Boolean) {
        val brand = Brand.get(this)
        screen = SCREEN_WHERE
        importFlow = forImport
        createNote = null
        page {
            logoSmall()
            heading(getString(R.string.cp_where_title))
            if (forImport) hint(null, getString(R.string.cp_where_step1), getString(R.string.cp_where_hint), tag = "cp_hint_where")
            else hint(null, getString(R.string.cp_where_hint), tag = "cp_hint_where")
            option("☁", getString(R.string.cp_where_account, accounts()), getString(R.string.cp_where_account_text), primary = true, tag = "cp_where_account") {
                markImport(); login()
            }
            option("📱", getString(R.string.cp_where_local), getString(R.string.cp_where_local_text), tag = "cp_where_local") {
                markImport()
                Remotes.set(this@StartActivity, Remotes.OURS, null)
                showCreate(null)
            }
            option("🗂", getString(R.string.cp_where_cloud), getString(R.string.cp_where_cloud_text, accounts()), tag = "cp_where_cloud") {
                markImport()
                cloudSetup.launch(Intent(this@StartActivity, CloudSetupActivity::class.java))
            }
            button(getString(R.string.cp_back), textual) { showWelcome() }
        }
    }

    /** «Где ваше хранилище?» — после «У меня уже есть хранилище». */
    private fun showHave() {
        val brand = Brand.get(this)
        screen = SCREEN_HAVE
        importFlow = false
        createNote = null
        HomeData.setImportAfterOpen(this, false)
        page {
            logoSmall()
            heading(getString(R.string.cp_have_title))
            hint(null, getString(R.string.cp_have_hint), tag = "cp_hint_have")
            option("☁", getString(R.string.cp_have_account, accounts()), getString(R.string.cp_have_account_text), primary = true, tag = "cp_have_account") { login() }
            option("🗂", getString(R.string.cp_have_cloud), getString(R.string.cp_have_cloud_text), tag = "cp_have_cloud") {
                cloudSetup.launch(Intent(this@StartActivity, CloudSetupActivity::class.java))
            }
            option("📄", getString(R.string.cp_have_file), getString(R.string.cp_have_file_text), tag = "cp_have_file") {
                FileDatabaseSelectActivity.launch(this@StartActivity)
            }
            hint(null, getString(R.string.cp_have_phone_note, accounts()), tag = "cp_hint_have_phone")
            button(getString(R.string.cp_back), textual) { showWelcome() }
        }
    }

    /** «Vice VPN или Cloud VPN» — своя линия первой (аккаунт выбирают в окне входа). */
    private fun accounts(): String {
        val vice = Brand.get(this).vice
        val (a, b) = if (vice) CabinetAccount.VICE to CabinetAccount.CLOUD else CabinetAccount.CLOUD to CabinetAccount.VICE
        return getString(R.string.cp_acc_or, a.title, b.title)
    }

    /**
     * Вошли Vice-аккаунтом, а у Vice-бота Pass пока выключен (403 на pass-token): честная надпись и два пути — войти
     * Cloud-аккаунтом или работать без входа (VICE-ACCOUNTS.md п.5: не ошибка).
     */
    private fun showViceSoon() {
        screen = SCREEN_VICE_SOON
        page {
            logoSmall()
            heading(getString(R.string.cp_vice_soon_title))
            hint(null, getString(R.string.cp_vice_soon), tag = "cp_hint_vice_soon")
            option("☁", getString(R.string.cp_vice_soon_cloud), getString(R.string.cp_vice_soon_cloud_text), primary = true, tag = "cp_vice_soon_cloud") {
                Cabinet.logout()
                Cabinet.choose(CabinetAccount.CLOUD)
                login()
            }
            option("📱", getString(R.string.cp_vice_soon_local), getString(R.string.cp_vice_soon_local_text), tag = "cp_vice_soon_local") {
                Cabinet.logout()
                Remotes.set(this@StartActivity, Remotes.OURS, null)
                showCreate(null)
            }
            button(getString(R.string.cp_back), textual) { Cabinet.logout(); showWelcome() }
        }
    }

    /** Шаг 2 переноса откроется сам на главном экране, когда хранилище будет готово (HomeActivity). */
    private fun markImport() = HomeData.setImportAfterOpen(this, importFlow)

    private fun showCreate(note: String?) {
        screen = SCREEN_CREATE
        createNote = note
        page(still = true) {
            logoSmall()
            label(getString(R.string.cp_create_title), 20f, 1f).setTypeface(null, Typeface.BOLD)
            note?.let { label(it, 14f, 0.9f) }
            hint(null, getString(R.string.cp_create_what), getString(R.string.cp_create_keep), tag = "cp_hint_create")
            label(getString(R.string.cp_master_rules), 13f, 0.75f)
            val pw = passwordField(getString(R.string.cp_master_hint))
            val pw2 = passwordField(getString(R.string.cp_master_repeat))
            addView(pw.first)
            addView(pw2.first)
            label(getString(R.string.cp_create_do), 14f, 0.95f).tag = "cp_hint_create_do"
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
            }.also { createBtn ->
                createBtn.tag = "cp_create"
                // «Готово» на клавиатуре во втором поле = «Создать хранилище» (кнопка может быть под клавиатурой)
                pw2.second.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_DONE
                pw2.second.setOnEditorActionListener { _, id, ev ->
                    if (id == android.view.inputmethod.EditorInfo.IME_ACTION_DONE ||
                        (ev?.keyCode == android.view.KeyEvent.KEYCODE_ENTER && ev.action == android.view.KeyEvent.ACTION_DOWN)) {
                        createBtn.performClick(); true
                    } else false
                }
            }
            button(getString(R.string.cp_back), textual) { back() }
        }
    }

    private fun where(): String = when {
        !Remotes.configured(this) -> getString(R.string.cp_where_phone)
        Remotes.kind(this) == Remotes.OURS -> getString(R.string.cp_cloud_ours, Cabinet.account.title)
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
                        CloudVault.Opening.READY -> unlock(found = true) // хранилище пришло из облака — «пароль с другого устройства»
                        CloudVault.Opening.OFFLINE -> unlock()
                        CloudVault.Opening.NO_VAULT -> showCreate(getString(R.string.cp_start_new_vault))
                        CloudVault.Opening.LOGIN -> showWelcome()
                    }
                }.onFailure { e ->
                    if (Cabinet.viceOff(e) && !CloudVault.file(app).exists()) { showViceSoon(); return@onFailure }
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

    /** Экран мастер-пароля простыми словами (MainCredentialActivity, простой режим); [found] — хранилище нашлось в облаке. */
    private fun unlock(found: Boolean = false) {
        routed = true
        try {
            MainCredentialActivity.launchSimple(this, CloudVault.uri(this), found)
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
        // клавиатура больше не нужна: дальше — «Создаю хранилище…» и главный экран
        currentFocus?.let { (getSystemService(INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager)?.hideSoftInputFromWindow(it.windowToken, 0) }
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
        private const val SCREEN_WELCOME = "welcome"
        private const val SCREEN_WHERE = "where"
        private const val SCREEN_HAVE = "have"
        private const val SCREEN_CREATE = "create"
        private const val SCREEN_VICE_SOON = "vice_soon"
        private const val STATE_SCREEN = "cp_screen"
        private const val STATE_IMPORT = "cp_import"
        private const val STATE_NOTE = "cp_note"

        fun launch(context: Context) {
            context.startActivity(Intent(context, StartActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
        }
    }
}
