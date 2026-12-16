package uk.zjd.cloudpass.home

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.format.DateUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SearchView
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.google.android.material.progressindicator.CircularProgressIndicator
import com.google.android.material.tabs.TabLayout
import com.kunzisoft.keepass.R
import com.kunzisoft.keepass.activities.EntryActivity
import com.kunzisoft.keepass.activities.EntryEditActivity
import com.kunzisoft.keepass.activities.GroupActivity
import com.kunzisoft.keepass.activities.legacy.DatabaseLockActivity
import com.kunzisoft.keepass.database.ContextualDatabase
import com.kunzisoft.keepass.database.element.node.Nodes
import com.kunzisoft.keepass.otp.OtpType
import com.kunzisoft.keepass.services.DatabaseTaskNotificationService
import com.kunzisoft.keepass.settings.PreferencesUtil
import com.kunzisoft.keepass.settings.SettingsActivity
import com.kunzisoft.keepass.tasks.ActionRunnable
import com.kunzisoft.keepass.timeout.timeoutCopyToClipboard
import uk.zjd.cloudpass.Brand
import uk.zjd.cloudpass.CloudAccountActivity
import uk.zjd.cloudpass.CloudVault
import uk.zjd.cloudpass.Skins
import uk.zjd.cloudpass.Themes
import uk.zjd.cloudpass.otp.Tokens
import uk.zjd.cloudpass.remote.Remotes
import uk.zjd.cvdesign.CvSkin
import uk.zjd.cvdesign.CvSkinWindow
import java.util.Collections

/**
 * Главный экран простого режима (docs/SIMPLE-MODE.md): «Пароли» и «Токены», поиск, сортировка (вручную —
 * перетаскиванием за ручку ≡, по названию, недавние), «Добавить». Всё прежнее KeePassDX (группы, шаблоны, вложения,
 * настройки базы) — за шестерёнкой: «Расширенный режим», «Настройки».
 */
class HomeActivity : DatabaseLockActivity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var rootView: LinearLayout
    private lateinit var toolbar: MaterialToolbar
    private lateinit var tabs: TabLayout
    private lateinit var listView: RecyclerView
    /** Пустой список: подсказка «что здесь будет и что нажать» с кнопками (постоянная, в окне темы). */
    private lateinit var emptyView: android.widget.ScrollView
    private lateinit var emptyBox: FrameLayout
    private lateinit var syncLine: TextView
    private lateinit var hintBox: FrameLayout
    private lateinit var fab: ExtendedFloatingActionButton
    private lateinit var touch: ItemTouchHelper
    private val adapter = Adapter()
    private var tab = Tab.PASSWORDS
    private var query = ""
    private var all: List<HomeItem> = emptyList()
    private var shown: MutableList<HomeItem> = mutableListOf()
    private var dragged = false
    private var searchItem: MenuItem? = null
    private val syncListener: () -> Unit = { renderSync() }
    /** Тема оформления (Skins): фон темы под экраном, строки и карточки — её окна; null — классический вид KeePassDX. */
    private var skin: CvSkin? = null

    private val entryLauncher = EntryEditActivity.registerForEntryResult(this) { reload() }
    private val scanLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == RESULT_OK) {
            val text = r.data?.getStringExtra(QrScanActivity.EXTRA_TEXT)
            when {
                text != null -> TokenFlow.onScanned(this, text)
                r.data?.getBooleanExtra(QrScanActivity.EXTRA_MANUAL, false) == true -> TokenFlow.manualDialog(this)
            }
        }
    }
    private val importLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { Transfer.import(this, it) } }
    // «Перенести из другого менеджера»: экран источников возвращает, что делать (файл, QR, напрямую)
    private val importSources = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        when (r.data?.getStringExtra(ImportActivity.EXTRA_ACT)) {
            ImportActivity.Act.FILE.name -> runCatching { importLauncher.launch(arrayOf("*/*")) }
            ImportActivity.Act.QR.name -> scan(migration = true)
            ImportActivity.Act.DIRECT.name -> Transfer.direct(this)
        }
    }
    private val exportGoogle = registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        uri?.let { u -> mDatabase?.let { Transfer.exportCsv(this, it, u, google = true) } }
    }
    private val exportApple = registerForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        uri?.let { u -> mDatabase?.let { Transfer.exportCsv(this, it, u, google = false) } }
    }

    private val ticker = object : Runnable {
        override fun run() {
            // только видимые строки и только то, что изменилось: без перерисовки списка и без событий доступности
            if (tab == Tab.TOKENS && shown.isNotEmpty() && !dragged && ::listView.isInitialized) {
                for (i in 0 until listView.childCount) {
                    val h = listView.getChildViewHolder(listView.getChildAt(i)) as? Holder ?: continue
                    val pos = h.adapterPosition
                    if (pos in shown.indices) adapter.tick(h, shown[pos])
                }
            }
            main.postDelayed(this, 1000)
        }
    }

    fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
    fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
    fun db(): ContextualDatabase? = mDatabase

    // Только шапка: KeePassDX вешает свои обработчики касаний на все дочерние виды и затёр бы ручки ≡ перетаскивания.
    // Таймер блокировки сбрасывает любое касание — dispatchTouchEvent ниже.
    override fun viewToInvalidateTimeout(): View? = if (::toolbar.isInitialized) toolbar else null

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.actionMasked == MotionEvent.ACTION_DOWN && mDatabase?.loaded == true) resetAppTimeout()
        return super.dispatchTouchEvent(ev)
    }

    /** «Назад» на главном: закрыть поиск, иначе — как у KeePassDX в корне: заблокировать или свернуть программу. */
    override fun onDatabaseBackPressed() {
        if (searchItem?.isActionViewExpanded == true) { searchItem?.collapseActionView(); return }
        if (PreferencesUtil.isLockDatabaseWhenBackButtonOnRootClicked(this)) lockAndExit() else moveTaskToBack(true)
    }

    /** «Закрыть хранилище»: под главным экраном всегда экран мастер-пароля (StartActivity.goHome) — он и откроется. */
    private fun lockToUnlock() = lockAndExit()

    /** Сообщение после того, как служба базы подтвердит добавление (а не до). */
    var pendingToast: String? = null

    // ── вид ──

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        tab = HomeData.lastTab(this)
        skin = Skins.shown(this)
        toolbar = MaterialToolbar(this)
        syncLine = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f); alpha = 0.75f
            setPadding(dp(16), 0, dp(16), dp(4))
            setOnClickListener { startActivity(Intent(this@HomeActivity, CloudAccountActivity::class.java)) }
        }
        tabs = TabLayout(this).apply {
            addTab(newTab().setText(R.string.cp_tab_passwords).setTag(Tab.PASSWORDS))
            addTab(newTab().setText(R.string.cp_tab_tokens).setTag(Tab.TOKENS))
            getTabAt(if (tab == Tab.TOKENS) 1 else 0)?.select()
            addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
                override fun onTabSelected(t: TabLayout.Tab) { switchTab(t.tag as Tab) }
                override fun onTabUnselected(t: TabLayout.Tab) {}
                override fun onTabReselected(t: TabLayout.Tab) { listView.smoothScrollToPosition(0) }
            })
        }
        hintBox = FrameLayout(this)
        listView = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@HomeActivity)
            adapter = this@HomeActivity.adapter
            (itemAnimator as? androidx.recyclerview.widget.SimpleItemAnimator)?.supportsChangeAnimations = false
            clipToPadding = false
            setPadding(0, dp(4), 0, dp(96))
        }
        emptyBox = FrameLayout(this)
        emptyView = android.widget.ScrollView(this).apply {
            clipToPadding = false
            setPadding(dp(12), dp(10), dp(12), dp(96)) // снизу — место под кнопкой «Добавить»
            visibility = View.GONE
            addView(emptyBox)
        }
        fab = ExtendedFloatingActionButton(this).apply {
            setIconResource(R.drawable.ic_add_white_24dp)
            isAllCaps = false
            // подпись — сразу: при recreate() (смена темы) окно уже прикреплено, и кнопка без текста в момент
            // прикрепления навсегда сжимается до значка «+» (onAttachedToWindow у ExtendedFloatingActionButton)
            text = getString(if (tab == Tab.TOKENS) R.string.cp_add_token else R.string.cp_add_password)
            setOnClickListener { onAdd() }
        }
        val listFrame = FrameLayout(this).apply {
            addView(listView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(emptyView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(fab, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.END).apply { setMargins(dp(16), dp(16), dp(16), dp(20)) })
        }
        rootView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            if (skin == null) setBackgroundColor(MaterialColors.getColor(toolbar, android.R.attr.colorBackground))
            addView(toolbar, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            addView(syncLine, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            addView(tabs, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            addView(hintBox, LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            addView(listFrame, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        // фон темы (небо, движение, сцена) — под всем экраном, и под полосами системы
        setContentView(Skins.wrap(this, rootView))
        skin?.let { skinChrome(it) }
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(rootView) { v, insets ->
            val i = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            v.setPadding(i.left, i.top, i.right, i.bottom)
            androidx.core.view.WindowInsetsCompat.CONSUMED
        }
        setSupportActionBar(toolbar)
        title = Brand.get(this).name
        touch = ItemTouchHelper(DragCallback())
        touch.attachToRecyclerView(listView)
        renderTabChrome()
    }

    /**
     * Шапка, вкладки и строка синхронизации — прямо на небе темы (без своих подложек), текст — цвет темы; «Добавить» —
     * акцент темы; пустой список — в окне темы.
     */
    private fun skinChrome(s: CvSkin) {
        val text = Skins.onSky(s)
        toolbar.setBackgroundColor(Color.TRANSPARENT)
        toolbar.setTitleTextColor(text)
        syncLine.setTextColor(text)
        syncLine.alpha = 0.85f
        tabs.setBackgroundColor(Color.TRANSPARENT)
        tabs.setTabTextColors(Skins.alpha(text, 0.7f), text)
        tabs.setSelectedTabIndicatorColor(s.accent.toInt())
        tabs.tabRippleColor = android.content.res.ColorStateList.valueOf(Skins.alpha(s.accent.toInt(), 0.25f))
        fab.backgroundTintList = android.content.res.ColorStateList.valueOf(s.accent.toInt())
        fab.setTextColor(s.onAccent.toInt())
        fab.iconTint = android.content.res.ColorStateList.valueOf(s.onAccent.toInt())
    }

    /** Новогодняя тема (Holiday): гирлянда свисает из-под вкладок «Пароли / Токены». */
    fun xmasAnchor(): View? = if (::tabs.isInitialized) tabs else null

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        val search = menu.add(Menu.NONE, MENU_SEARCH, 0, R.string.cp_search).setIcon(R.drawable.ic_search_white_24dp)
        searchItem = search
        search.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS or MenuItem.SHOW_AS_ACTION_COLLAPSE_ACTION_VIEW)
        search.actionView = SearchView(this).apply {
            queryHint = getString(R.string.cp_search)
            setOnQueryTextListener(object : SearchView.OnQueryTextListener {
                override fun onQueryTextSubmit(q: String?): Boolean = true
                override fun onQueryTextChange(q: String?): Boolean { query = q.orEmpty(); render(); return true }
            })
        }
        menu.add(Menu.NONE, MENU_SORT, 1, R.string.cp_sort).setIcon(R.drawable.ic_sort_white_24dp)
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        menu.add(Menu.NONE, MENU_LOCK, 2, R.string.cp_lock).setIcon(R.drawable.ic_lock_white_24dp)
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
        menu.add(Menu.NONE, MENU_GEAR, 3, R.string.cp_gear).setIcon(R.drawable.ic_settings_white_24dp)
            .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        val sk = skin
        val tint = if (sk != null) Skins.onSky(sk) else MaterialColors.getColor(toolbar, com.google.android.material.R.attr.colorOnSurface)
        for (i in 0 until menu.size()) menu.getItem(i).icon?.mutate()?.setTint(tint)
        if (sk != null) toolbar.overflowIcon?.mutate()?.setTint(tint)
        Themes.addTo(this, menu, if (sk != null) tint else null)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            MENU_SORT -> sortDialog()
            MENU_LOCK -> lockToUnlock()
            MENU_GEAR -> gearDialog()
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    override fun onResume() {
        super.onResume()
        CloudVault.pullIfChanged(this, mDatabase?.fileUri)
        CloudVault.listeners.add(syncListener)
        renderSync()
        main.removeCallbacks(ticker)
        main.post(ticker)
        reload()
        // при возврате на экран служба базы может не прислать базу заново — забрать ожидающий код и здесь
        main.post { takePending() }
    }

    override fun onPause() {
        CloudVault.listeners.remove(syncListener)
        main.removeCallbacks(ticker)
        super.onPause()
    }

    override fun onDatabaseRetrieved(database: ContextualDatabase) {
        super.onDatabaseRetrieved(database)
        reload()
        takePending()
    }

    /** Шаг 2 «Перенести пароли из другого менеджера» с первого экрана: хранилище готово — сразу экран переноса. */
    private fun importAfterOpen() {
        if (mDatabase?.loaded != true || isFinishing || !HomeData.importAfterOpen(this)) return
        HomeData.setImportAfterOpen(this, false)
        runCatching { importSources.launch(Intent(this, ImportActivity::class.java).putExtra(ImportActivity.EXTRA_STEP2, true)) }
    }

    /** Ссылка otpauth:// или картинка «Поделиться» из другого приложения — только в открытую базу и с подтверждением. */
    private fun takePending() {
        if (mDatabase?.loaded != true || isFinishing) return
        importAfterOpen()
        // файл экспорта «Поделиться» / «Открыть с помощью» — тот же путь, что «Выбрать файл»: «Перенести?»
        PendingImport.consume()?.let { Transfer.importBytes(this, it.name, it.data, it.uri, picked = false) }
        val text = PendingToken.consume() ?: return
        android.util.Log.i(TAG, "pending token from outside")
        TokenFlow.onScanned(this, text, external = true)
    }

    override fun onDatabaseActionFinished(database: ContextualDatabase, actionTask: String, result: ActionRunnable.Result) {
        super.onDatabaseActionFinished(database, actionTask, result)
        if (actionTask == HomeOpsRunnable.ACTION) {
            if (!result.isSuccess) toast(result.message ?: getString(R.string.error_save_database))
            else pendingToast?.let { toast(it) }
            pendingToast = null
        }
        if (actionTask == DatabaseTaskNotificationService.ACTION_DATABASE_IMPORT_TASK) Transfer.afterImport(this, result.isSuccess, result.message)
        if (actionTask == DatabaseTaskNotificationService.ACTION_DATABASE_MERGE_TASK && Transfer.mergeFromFile) {
            Transfer.mergeFromFile = false
            toast(getString(if (result.isSuccess) R.string.cp_imp_merged else R.string.cp_imp_merge_failed))
        }
        reload()
    }

    // ── данные ──

    fun reload() {
        val db = mDatabase
        all = if (db != null && db.loaded) HomeData.collect(db) else emptyList()
        render()
    }

    private fun render() {
        if (!::listView.isInitialized) return
        val db = mDatabase
        val mode = HomeData.sortMode(this, tab)
        val order = if (db != null && db.loaded) HomeData.order(db)[tab].orEmpty() else emptyList()
        val inTab = all.filter { if (tab == Tab.TOKENS) it.otp != null else !it.tokenOnly }
        shown = HomeData.sorted(inTab.filter { HomeData.matches(it, query) }, mode, order).toMutableList()
        adapter.notifyDataSetChanged()
        emptyView.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
        renderGuide()
        renderHint()
    }

    /**
     * Пустой список — подсказка прямо на экране (владелец 15.12.2026: «на самом экране должны быть подсказки что нажать
     * и для чего и они не должны исчезать»): что здесь будет, что нажать, и кнопки. Строится при каждом показе.
     */
    private fun renderGuide() {
        if (!::emptyBox.isInitialized) return
        emptyBox.removeAllViews()
        if (shown.isNotEmpty() || mDatabase?.loaded != true) return
        val sk = skin
        val box = when {
            query.isNotBlank() -> uk.zjd.cloudpass.Hints.box(this, sk, null, listOf(getString(R.string.cp_tip_search)), "cp_guide_search")
            tab == Tab.TOKENS -> uk.zjd.cloudpass.Hints.box(this, sk, getString(R.string.cp_guide_tok_title),
                listOf(getString(R.string.cp_guide_tok_1), getString(R.string.cp_guide_tok_2)), "cp_guide_tokens")
            else -> uk.zjd.cloudpass.Hints.box(this, sk, getString(R.string.cp_guide_pass_title),
                listOf(getString(R.string.cp_guide_pass_1), getString(R.string.cp_guide_pass_2)), "cp_guide_passwords")
        }
        if (query.isBlank()) {
            fun btn(text: String, primary: Boolean, click: () -> Unit) = com.google.android.material.button.MaterialButton(this, null,
                if (primary) com.google.android.material.R.attr.materialButtonStyle else com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                this.text = text
                isAllCaps = false
                if (primary && sk != null) {
                    backgroundTintList = android.content.res.ColorStateList.valueOf(sk.accent.toInt())
                    setTextColor(sk.onAccent.toInt())
                }
                if (!primary && sk != null) setTextColor(sk.text.toInt())
                setOnClickListener { click() }
                box.addView(this, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
            }
            if (tab == Tab.TOKENS) {
                btn(getString(R.string.cp_add_token), true) { onAdd() }
                btn(getString(R.string.cp_import_ga), false) { scan(migration = true) }
            } else {
                btn(getString(R.string.cp_add_password), true) { onAdd() }
                btn(getString(R.string.cp_guide_import), false) { runCatching { importSources.launch(Intent(this, ImportActivity::class.java)) } }
            }
            box.addView(uk.zjd.cloudpass.Hints.text(this, sk, getString(R.string.cp_guide_more), 13f, dim = true),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        }
        emptyBox.addView(box, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private fun switchTab(t: Tab) {
        tab = t
        HomeData.setLastTab(this, t)
        renderTabChrome()
        render()
    }

    private fun renderTabChrome() {
        fab.text = getString(if (tab == Tab.TOKENS) R.string.cp_add_token else R.string.cp_add_password)
        if (!fab.isExtended) fab.extend()
    }

    private fun renderSync() {
        if (!::syncLine.isInitialized) return
        val err = CloudVault.lastError(this)
        val last = CloudVault.lastSync(this)
        syncLine.text = when {
            !Remotes.configured(this) -> getString(R.string.cp_sync_local_only)
            err.isNotEmpty() -> "⚠ $err"
            last > 0 && System.currentTimeMillis() - last < 60_000 -> "☁ " + getString(R.string.cp_synced_now)
            last > 0 -> "☁ " + getString(R.string.cp_last_sync, DateUtils.getRelativeTimeSpanString(last))
            else -> "☁ " + getString(R.string.cp_syncing)
        }
    }

    /**
     * Над списком — постоянные подсказки: что нажать в списке (есть записи) и «Включите автозаполнение» (пока не включено).
     * Без крестика: подсказка уходит, только когда сделано то, о чём она (владелец 15.12.2026: подсказки не исчезают).
     */
    private fun renderHint() {
        if (!::hintBox.isInitialized) return
        hintBox.removeAllViews()
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val sk = skin
        val mp = { top: Int -> LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { setMargins(dp(12), dp(top), dp(12), dp(2)) } }
        if (shown.isNotEmpty()) {
            val manual = HomeData.sortMode(this, tab) == SortMode.MANUAL && query.isBlank()
            val tip = getString(if (tab == Tab.TOKENS) R.string.cp_tip_tok else R.string.cp_tip_pass) +
                if (manual && shown.size > 1) " " + getString(R.string.cp_tip_drag) else ""
            col.addView(uk.zjd.cloudpass.Hints.box(this, sk, null, listOf(tip), "cp_tip").apply {
                setPadding(dp(12), dp(8), dp(12), dp(8))
                (getChildAt(0) as? TextView)?.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            }, mp(6))
        }
        autofillCard()?.let { col.addView(it, mp(6)) }
        if (col.childCount > 0) hintBox.addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    /** «Включите автозаполнение» — над паролями, пока автозаполнение не включено. */
    private fun autofillCard(): View? {
        if (tab != Tab.PASSWORDS || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return null
        val am = getSystemService(android.view.autofill.AutofillManager::class.java) ?: return null
        if (am.hasEnabledAutofillServices() || !am.isAutofillSupported) return null
        val sk = skin
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            tag = "cp_hint_autofill"
            setPadding(dp(14), dp(6), dp(6), dp(6))
            background = if (sk != null) CvSkinWindow.drawable(context, sk) else uk.zjd.cloudpass.Hints.box(context, null, null, emptyList()).background
            addView(TextView(context).apply {
                text = getString(R.string.cp_autofill_hint, Brand.get(this@HomeActivity).name)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                if (sk != null) setTextColor(sk.text.toInt())
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(com.google.android.material.button.MaterialButton(context, null, com.google.android.material.R.attr.borderlessButtonStyle).apply {
                text = getString(R.string.cp_autofill_on); isAllCaps = false
                if (sk != null) setTextColor(sk.accent.toInt())
                setOnClickListener {
                    runCatching {
                        startActivity(Intent(Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE).setData(Uri.parse("package:$packageName")))
                    }
                }
            })
        }
    }

    // ── меню ──

    private fun sortDialog() {
        val modes = SortMode.values()
        val names = arrayOf(getString(R.string.cp_sort_manual), getString(R.string.cp_sort_name), getString(R.string.cp_sort_recent))
        val cur = modes.indexOf(HomeData.sortMode(this, tab))
        AlertDialog.Builder(this).setTitle(R.string.cp_sort)
            .setSingleChoiceItems(names, cur) { d, i ->
                HomeData.setSortMode(this, tab, modes[i]); render(); d.dismiss() // «тяните за ≡» — в подсказке над списком
            }.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun gearDialog() {
        val db = mDatabase ?: return
        val items = listOf(
            getString(R.string.cp_account_title) to { startActivity(Intent(this, CloudAccountActivity::class.java)) },
            getString(R.string.cp_transfer) to { transferDialog() },
            getString(R.string.cp_generator) to { Transfer.generatorDialog(this) },
            getString(R.string.cp_advanced_mode) to { GroupActivity.launchClassic(this, db) },
            getString(R.string.cp_appearance) to { Skins.picker(this) },
            getString(R.string.settings) to { SettingsActivity.launch(this, true) },
            getString(R.string.cp_lock) to { lockToUnlock() },
        )
        AlertDialog.Builder(this).setTitle(R.string.cp_gear)
            .setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun transferDialog() {
        val items = listOf(
            getString(R.string.cp_import_file) to { runCatching { importSources.launch(Intent(this, ImportActivity::class.java)) }; Unit },
            getString(R.string.cp_export_google) to { Transfer.confirmCsv(this) { runCatching { exportGoogle.launch("passwords-google.csv") } } },
            getString(R.string.cp_export_apple) to { Transfer.confirmCsv(this) { runCatching { exportApple.launch("passwords-apple.csv") } } },
            getString(R.string.cp_export_ga) to { mDatabase?.let { Transfer.exportToAuthenticator(this, it) }; Unit },
        )
        AlertDialog.Builder(this).setTitle(R.string.cp_transfer)
            .setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    // ── добавление ──

    private fun onAdd() {
        if (mDatabase?.isReadOnly == true) { toast(getString(R.string.error_save_read_only)); return }
        if (tab == Tab.PASSWORDS) TokenFlow.passwordDialog(this) else TokenFlow.tokenSheet(this)
    }

    fun scan(migration: Boolean = false) {
        scanLauncher.launch(Intent(this, QrScanActivity::class.java).putExtra(QrScanActivity.EXTRA_MIGRATION, migration))
    }

    fun showTokens() {
        if (tab != Tab.TOKENS) tabs.getTabAt(1)?.select()
    }

    fun openEntry(item: HomeItem) {
        val db = mDatabase ?: return
        EntryActivity.launch(this, db, item.nodeId, null, entryLauncher)
    }

    fun editEntry(item: HomeItem) {
        val db = mDatabase ?: return
        EntryEditActivity.launch(this, db, EntryEditActivity.RegistrationType.UPDATE, item.nodeId, entryLauncher)
    }

    private fun deleteEntry(item: HomeItem) {
        AlertDialog.Builder(this).setMessage(getString(R.string.cp_delete_confirm, item.title.ifEmpty { item.user }))
            .setPositiveButton(R.string.cp_delete) { _, _ -> deleteNodes(Nodes(listEntriesIds = listOf(item.nodeId))) }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun copy(label: String, value: CharArray?) {
        if (value == null || value.isEmpty()) { toast(getString(R.string.cp_nothing_to_copy)); return }
        timeoutCopyToClipboard(label, value, sensitive = true)
        toast(getString(R.string.cp_copied, label))
    }

    private fun copyPassword(item: HomeItem) = copy(getString(R.string.password), mDatabase?.getEntryById(item.nodeId)?.password)

    private fun copyCode(item: HomeItem) {
        val otp = item.otp ?: return
        if (otp.type == OtpType.HOTP) { TokenFlow.nextHotp(this, item); return }
        copy(getString(R.string.cp_code), otp.token)
    }

    private fun itemMenu(anchor: View, item: HomeItem) {
        val p = PopupMenu(this, anchor)
        val acts = mutableListOf<Pair<String, () -> Unit>>()
        if (item.user.isNotEmpty()) acts += getString(R.string.cp_copy_login) to { copy(getString(R.string.cp_login_field), item.user.toCharArray()) }
        if (item.hasPassword) acts += getString(R.string.cp_copy_password) to { copyPassword(item) }
        if (item.otp != null) acts += getString(R.string.cp_copy_code) to { copyCode(item) }
        acts += getString(R.string.cp_open) to { openEntry(item) }
        acts += getString(R.string.cp_edit) to { editEntry(item) }
        if (item.otp != null) acts += getString(R.string.cp_show_qr) to { mDatabase?.let { Transfer.showTokenQr(this, it, item) }; Unit }
        acts += getString(R.string.cp_delete) to { deleteEntry(item) }
        acts.forEachIndexed { i, (name, _) -> p.menu.add(Menu.NONE, i, i, name) }
        p.setOnMenuItemClickListener { acts[it.itemId].second(); true }
        p.show()
    }

    // ── список ──

    private inner class Holder(val row: LinearLayout) : RecyclerView.ViewHolder(row) {
        val avatar = TextView(this@HomeActivity)
        val title = TextView(this@HomeActivity)
        val sub = TextView(this@HomeActivity)
        val code = TextView(this@HomeActivity)
        val ring = RingView(this@HomeActivity)
        val action = ImageButton(this@HomeActivity)
        val handle = TextView(this@HomeActivity)
    }

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = shown.size
        override fun getItemViewType(position: Int) = if (tab == Tab.TOKENS) 1 else 0

        @SuppressLint("ClickableViewAccessibility")
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val sk = skin
            val row = LinearLayout(parent.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(10), dp(8), dp(10))
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                if (sk != null) {
                    // строка — окно темы (стекло и рамка), между строками видно небо и сцену
                    (layoutParams as RecyclerView.LayoutParams).setMargins(dp(12), dp(4), dp(12), dp(4))
                    background = CvSkinWindow.pressable(context, sk)
                } else {
                    val tv = TypedValue()
                    context.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)
                    setBackgroundResource(tv.resourceId)
                }
                isClickable = true
            }
            val h = Holder(row)
            h.avatar.apply {
                gravity = Gravity.CENTER; setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            }
            val texts = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), 0, dp(8), 0)
                addView(h.title.apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f); setTypeface(typeface, Typeface.BOLD); isSingleLine = true
                    if (sk != null) setTextColor(sk.text.toInt())
                })
                addView(h.sub.apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); isSingleLine = true
                    if (sk != null) setTextColor(sk.dim.toInt()) else alpha = 0.75f
                })
                if (viewType == 1) addView(h.code.apply {
                    typeface = Typeface.MONOSPACE
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
                    setTextColor(MaterialColors.getColor(row, com.google.android.material.R.attr.colorPrimary))
                    letterSpacing = 0.05f
                })
            }
            row.addView(h.avatar, LinearLayout.LayoutParams(dp(42), dp(42)))
            row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (viewType == 1) {
                row.addView(h.ring, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(4) })
            } else {
                h.action.apply {
                    setImageResource(R.drawable.ic_content_copy_white_24dp)
                    setColorFilter(if (sk != null) sk.text.toInt() else MaterialColors.getColor(row, com.google.android.material.R.attr.colorOnSurface))
                    background = null
                    contentDescription = getString(R.string.cp_copy_password)
                }
                row.addView(h.action, LinearLayout.LayoutParams(dp(44), dp(44)))
            }
            h.handle.apply {
                text = "≡"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f); alpha = 0.6f
                if (sk != null) setTextColor(sk.text.toInt())
                gravity = Gravity.CENTER
                contentDescription = getString(R.string.cp_drag)
                setOnTouchListener { _, e ->
                    if (e.actionMasked == MotionEvent.ACTION_DOWN) touch.startDrag(h)
                    false
                }
            }
            row.addView(h.handle, LinearLayout.LayoutParams(dp(36), dp(44)))
            return h
        }

        override fun onBindViewHolder(h: Holder, position: Int, payloads: MutableList<Any>) {
            if (payloads.contains(TICK)) tick(h, shown[position]) else super.onBindViewHolder(h, position, payloads)
        }

        override fun onBindViewHolder(h: Holder, position: Int) {
            val it = shown[position]
            val name = it.title.ifEmpty { it.otp?.issuer.orEmpty() }.ifEmpty { it.user }.ifEmpty { "—" }
            h.title.text = name
            h.sub.text = if (tab == Tab.TOKENS) (it.otp?.takeIf { o -> o.isNamePopulated() }?.name ?: it.user)
            else it.user.ifEmpty { it.url } + (if (it.otp != null) "  · 2FA" else "")
            h.sub.visibility = if (h.sub.text.isNullOrBlank()) View.GONE else View.VISIBLE
            h.avatar.text = name.firstOrNull { c -> c.isLetterOrDigit() }?.uppercase() ?: "•"
            h.avatar.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(PALETTE[((name.lowercase().hashCode() % PALETTE.size) + PALETTE.size) % PALETTE.size])
            }
            h.handle.visibility = if (HomeData.sortMode(this@HomeActivity, tab) == SortMode.MANUAL && query.isBlank()) View.VISIBLE else View.GONE
            h.row.setOnClickListener { _ -> if (tab == Tab.TOKENS) copyCode(it) else openEntry(it) }
            h.row.setOnLongClickListener { v -> itemMenu(v, it); true }
            h.action.setOnClickListener { _ -> copyPassword(it) }
            h.action.visibility = if (it.hasPassword) View.VISIBLE else View.INVISIBLE
            if (tab == Tab.TOKENS) tick(h, it)
        }

        /** Код и кольцо: текст кода меняется только при смене кода (раз в период), кольцо рисуется само. */
        fun tick(h: Holder, it: HomeItem) {
            val otp = it.otp ?: return
            val code = String(otp.tokenFormatted)
            if (h.code.text.toString() != code) h.code.text = code
            val primary = MaterialColors.getColor(h.row, com.google.android.material.R.attr.colorPrimary)
            val onSurface = skin?.text?.toInt() ?: MaterialColors.getColor(h.row, com.google.android.material.R.attr.colorOnSurface)
            val track = onSurface and 0x33FFFFFF
            if (otp.type == OtpType.HOTP) { h.ring.set(1, 1, primary, track, onSurface, "↻"); return }
            val left = otp.secondsRemaining
            h.ring.set(left, otp.period, if (left <= 5) Color.rgb(0xE5, 0x39, 0x35) else primary, track, onSurface)
        }
    }

    private inner class DragCallback : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
        override fun isLongPressDragEnabled() = false
        override fun getMovementFlags(rv: RecyclerView, vh: RecyclerView.ViewHolder): Int =
            if (HomeData.sortMode(this@HomeActivity, tab) == SortMode.MANUAL && query.isBlank())
                makeMovementFlags(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) else 0

        override fun onMove(rv: RecyclerView, from: RecyclerView.ViewHolder, to: RecyclerView.ViewHolder): Boolean {
            val a = from.adapterPosition
            val b = to.adapterPosition
            if (a < 0 || b < 0) return false
            shown.add(b, shown.removeAt(a)) // при быстром перетаскивании a и b бывают не соседями
            adapter.notifyItemMoved(a, b)
            dragged = true
            return true
        }

        override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) {}

        override fun clearView(rv: RecyclerView, vh: RecyclerView.ViewHolder) {
            super.clearView(rv, vh)
            if (!dragged) return
            dragged = false
            HomeOpsRunnable.order(this@HomeActivity, tab, shown.map { it.uuid })
        }
    }

    companion object {
        private const val TICK = "tick"
        private const val TAG = "CloudPassHome"
        private const val MENU_SEARCH = 1
        private const val MENU_SORT = 2
        private const val MENU_LOCK = 3
        private const val MENU_GEAR = 4
        private val PALETTE = intArrayOf(0xFF5C6BC0.toInt(), 0xFF26A69A.toInt(), 0xFFEF6C00.toInt(), 0xFF8E24AA.toInt(),
            0xFF43A047.toInt(), 0xFF1E88E5.toInt(), 0xFFD81B60.toInt(), 0xFF6D4C41.toInt())

        fun launch(context: Context) {
            context.startActivity(Intent(context, HomeActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
    }
}
