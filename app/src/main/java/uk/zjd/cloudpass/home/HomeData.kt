package uk.zjd.cloudpass.home

import android.content.Context
import android.content.Intent
import com.kunzisoft.keepass.database.element.Database
import com.kunzisoft.keepass.database.element.Entry
import com.kunzisoft.keepass.database.element.EntryId
import com.kunzisoft.keepass.database.element.Group
import com.kunzisoft.keepass.database.element.node.NodeHandler
import com.kunzisoft.keepass.otp.OtpElement
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

/** Строка списка: запись KeePass, как её видит простой режим. */
class HomeItem(
    val uuid: UUID,
    val nodeId: EntryId,
    val title: String,
    val user: String,
    val url: String,
    val otp: OtpElement?,
    val hasPassword: Boolean,
    val modified: Long,
) {
    /** «только токен»: код 2FA есть, пароля нет — в «Паролях» не показываем */
    val tokenOnly: Boolean get() = otp != null && !hasPassword
}

enum class Tab(val key: String) { PASSWORDS("p"), TOKENS("t") }
enum class SortMode(val key: String) { MANUAL("manual"), NAME("name"), RECENT("recent") }

/**
 * Списки «Пароли» и «Токены» и их порядок (docs/SIMPLE-MODE.md): Meta/CustomData `CloudPass.Order` =
 * {"p":[uuid…],"t":[uuid…]}; записи не из списка — после перечисленных, по названию.
 */
object HomeData {
    const val ORDER_KEY = "CloudPass.Order"
    private const val PREFS = "cloudpass_home"

    fun collect(db: Database): List<HomeItem> {
        val out = ArrayList<HomeItem>()
        val root = db.rootGroup ?: return out
        val bin = db.recycleBin
        val templates = db.templatesGroup
        val take = { e: Entry ->
            val id = e.nodeId.id
            out += HomeItem(
                uuid = id, nodeId = e.nodeId, title = e.title, user = e.username, url = e.url,
                otp = try { e.getOtpElement()?.takeIf { it.secret != null } } catch (_: Exception) { null },
                hasPassword = e.password.isNotEmpty(),
                modified = e.lastModificationTime.instant.millis,
            )
        }
        root.doForEachChild(object : NodeHandler<Entry>() {
            override fun operate(node: Entry): Boolean { take(node); return true }
        }, object : NodeHandler<Group>() {
            // в корзину и шаблоны не заходим, остальные группы — как одна общая куча
            override fun operate(node: Group): Boolean = node != bin && node != templates
        }, false)
        return out
    }

    fun order(db: Database): Map<Tab, List<String>> {
        val raw = db.getMetaCustomData(ORDER_KEY) ?: return emptyMap()
        return try {
            val o = JSONObject(raw)
            Tab.values().associateWith { t ->
                val a = o.optJSONArray(t.key) ?: JSONArray()
                (0 until a.length()).map { a.optString(it).lowercase(Locale.ROOT) }
            }
        } catch (_: Exception) { emptyMap() }
    }

    /** Записать порядок вкладки (остальные вкладки — как были). Сохранять базу — вызывающему. */
    fun saveOrder(db: Database, tab: Tab, ids: List<UUID>): Boolean {
        val o = try { JSONObject(db.getMetaCustomData(ORDER_KEY) ?: "{}") } catch (_: Exception) { JSONObject() }
        o.put(tab.key, JSONArray(ids.map { it.toString().lowercase(Locale.ROOT) }))
        return db.putMetaCustomData(ORDER_KEY, o.toString())
    }

    /** Новая запись — в начало своего списка (и в «Токены», если у неё есть код). */
    fun putFirst(db: Database, id: UUID, tabs: List<Tab>): Boolean {
        val o = try { JSONObject(db.getMetaCustomData(ORDER_KEY) ?: "{}") } catch (_: Exception) { JSONObject() }
        val s = id.toString().lowercase(Locale.ROOT)
        for (t in tabs) {
            val a = o.optJSONArray(t.key) ?: JSONArray()
            val list = mutableListOf(s)
            for (i in 0 until a.length()) a.optString(i).takeIf { it.isNotEmpty() && it != s }?.let { list += it }
            o.put(t.key, JSONArray(list))
        }
        return db.putMetaCustomData(ORDER_KEY, o.toString())
    }

    fun sorted(items: List<HomeItem>, mode: SortMode, manual: List<String>): List<HomeItem> {
        val byName = compareBy<HomeItem, String>(String.CASE_INSENSITIVE_ORDER) { it.title.ifEmpty { it.user } }
        return when (mode) {
            SortMode.NAME -> items.sortedWith(byName)
            SortMode.RECENT -> items.sortedByDescending { it.modified }
            SortMode.MANUAL -> {
                val pos = HashMap<String, Int>()
                manual.forEachIndexed { i, s -> if (!pos.containsKey(s)) pos[s] = i }
                val (known, rest) = items.partition { pos.containsKey(it.uuid.toString().lowercase(Locale.ROOT)) }
                known.sortedBy { pos[it.uuid.toString().lowercase(Locale.ROOT)] } + rest.sortedWith(byName)
            }
        }
    }

    fun matches(it: HomeItem, q: String): Boolean = q.isBlank() || listOf(it.title, it.user, it.url,
        it.otp?.issuer.orEmpty(), it.otp?.name.orEmpty()).any { s -> s.contains(q.trim(), ignoreCase = true) }

    // ── вид сортировки: настройка устройства ──

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun sortMode(ctx: Context, tab: Tab): SortMode =
        prefs(ctx).getString("sort_${tab.key}", null)?.let { k -> SortMode.values().firstOrNull { it.key == k } } ?: SortMode.MANUAL
    fun setSortMode(ctx: Context, tab: Tab, m: SortMode) { prefs(ctx).edit().putString("sort_${tab.key}", m.key).apply() }
    fun autofillHintClosed(ctx: Context) = prefs(ctx).getBoolean("autofill_hint_closed", false)
    fun closeAutofillHint(ctx: Context) { prefs(ctx).edit().putBoolean("autofill_hint_closed", true).apply() }
    /** «Перенести пароли из другого менеджера» с первого экрана: когда хранилище откроется — сразу экран переноса (шаг 2). */
    fun importAfterOpen(ctx: Context) = prefs(ctx).getBoolean("import_after_open", false)
    fun setImportAfterOpen(ctx: Context, on: Boolean) { prefs(ctx).edit().putBoolean("import_after_open", on).commit() }
    fun lastTab(ctx: Context): Tab = if (prefs(ctx).getString("tab", "p") == "t") Tab.TOKENS else Tab.PASSWORDS
    fun setLastTab(ctx: Context, t: Tab) { prefs(ctx).edit().putString("tab", t.key).apply() }
}

/** Ссылка otpauth:// пришла, когда база закрыта: держим в памяти (не на диске — в ней секрет) до открытия. */
object PendingToken {
    @Volatile
    var text: String? = null

    fun take(intent: Intent?) {
        val d = intent?.data ?: return
        if (d.scheme.equals("otpauth", true) || d.scheme.equals("otpauth-migration", true)) text = d.toString()
    }

    fun consume(): String? = text.also { text = null }
}
