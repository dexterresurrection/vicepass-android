package uk.zjd.cloudpass.remote

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import uk.zjd.cloudpass.Cabinet
import uk.zjd.cloudpass.CabinetError
import uk.zjd.cloudpass.Net
import uk.zjd.cloudpass.PassApi
import uk.zjd.cloudpass.PassMeta
import uk.zjd.cloudpass.PutResult
import java.net.URLEncoder
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Где лежит копия хранилища (docs/SIMPLE-MODE.md, «Облака»). Движок синхронизации (CloudVault) один:
 * версия, отправка «если версия та же», слияние при конфликте. Сервер — сменный:
 *   ours   — pass.zjd.uk (вход через кабинет, история версий);
 *   webdav — Яндекс Диск, Nextcloud и любой WebDAV: файл `<адрес>/CloudPass.kdbx`;
 *   github — закрытый репозиторий cloud-pass-vault, файл vault.kdbx;
 *   saf    — документ у любого поставщика Android (Google Диск, Яндекс Диск, Dropbox, OneDrive…).
 * Для всех, кроме ours, номер версии — FNV-1a 64 от метки (ETag, sha, время+размер): движок сравнивает версии
 * только на равенство.
 */
interface Remote {
    val kind: String
    /** Чей это файл (отличает хранилища разных аккаунтов/облаков). Только буквы, цифры и дефис. */
    fun account(): String
    fun meta(): PassMeta?
    fun download(): Pair<PassMeta, ByteArray>?
    fun upload(data: ByteArray, ifVersion: Long, device: String): PutResult
    val hasHistory: Boolean get() = false
}

object Remotes {
    const val OURS = "ours"
    const val WEBDAV = "webdav"
    const val GITHUB = "github"
    const val SAF = "saf"

    const val FILE_NAME = "CloudPass.kdbx"
    const val GITHUB_REPO = "cloud-pass-vault"
    const val YANDEX = "https://webdav.yandex.ru"
    const val GITHUB_TOKEN_URL = "https://github.com/settings/tokens/new?scopes=repo&description=Cloud%20Pass"

    private const val PREFS = "cloudpass_remote"
    private const val KEY_ALIAS = "cloudpass_remote"

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun kind(ctx: Context): String = prefs(ctx).getString("kind", OURS) ?: OURS

    /** Настройки выбранного облака (для ours — пусто). */
    fun config(ctx: Context): JSONObject? = prefs(ctx).getString("config", null)?.let { unseal(it) }?.let {
        try { JSONObject(it) } catch (_: Exception) { null }
    }

    /** Есть куда синхронизировать. */
    fun configured(ctx: Context): Boolean {
        Cabinet.init(ctx)
        return when (kind(ctx)) {
            OURS -> Cabinet.loggedIn
            else -> config(ctx) != null
        }
    }

    fun current(ctx: Context): Remote? {
        Cabinet.init(ctx)
        return when (kind(ctx)) {
            OURS -> if (Cabinet.loggedIn) Ours else null
            WEBDAV -> config(ctx)?.let { WebDav(it.optString("url"), it.optString("user"), it.optString("pass")) }
            GITHUB -> config(ctx)?.let { GitHub(it.optString("token"), it.optString("owner"), it.optString("repo", GITHUB_REPO), uk.zjd.cloudpass.Brand.get(ctx).name) }
            SAF -> config(ctx)?.let { Saf(ctx.applicationContext, Uri.parse(it.optString("uri"))) }
            else -> null
        }
    }

    /** Выбрать облако. Секреты (пароль WebDAV, токен GitHub) лежат зашифрованными ключом Android Keystore. */
    fun set(ctx: Context, kind: String, config: JSONObject?) {
        val sealed = config?.let { seal(it.toString()) ?: throw CabinetError(500, "Не удалось сохранить ключ облака") }
        prefs(ctx).edit().putString("kind", kind).apply {
            if (sealed == null) remove("config") else putString("config", sealed)
        }.commit()
    }

    /** Подпись для экрана «Аккаунт и облако». */
    fun label(ctx: Context): String {
        val c = config(ctx)
        return when (kind(ctx)) {
            WEBDAV -> {
                val url = c?.optString("url").orEmpty()
                (if (url.startsWith(YANDEX)) "Яндекс Диск" else "WebDAV " + Uri.parse(url).host.orEmpty()) +
                    (c?.optString("user")?.takeIf { it.isNotEmpty() }?.let { " · $it" } ?: "")
            }
            GITHUB -> "GitHub · ${c?.optString("owner")}/${c?.optString("repo")}"
            SAF -> c?.optString("name")?.takeIf { it.isNotEmpty() } ?: "Файл в облаке"
            else -> ""
        }
    }

    // ── метки → версии ──

    fun versionOf(tag: String): Long {
        var h = -0x340d631b7bdddcdbL // 0xcbf29ce484222325
        for (b in tag.toByteArray(Charsets.UTF_8)) {
            h = h xor (b.toLong() and 0xff)
            h *= 0x100000001b3L
        }
        val v = h and Long.MAX_VALUE
        return if (v == 0L) 1 else v
    }

    fun hex(b: ByteArray, algo: String = "SHA-256"): String =
        MessageDigest.getInstance(algo).digest(b).joinToString("") { "%02x".format(it) }

    // ── ключ Android Keystore ──

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build())
        return gen.generateKey()
    }

    private fun seal(plain: String): String? = try {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, secretKey())
        Base64.encodeToString(c.iv + c.doFinal(plain.toByteArray()), Base64.NO_WRAP)
    } catch (_: Exception) { null }

    private fun unseal(sealed: String): String? = try {
        val raw = Base64.decode(sealed, Base64.NO_WRAP)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, raw, 0, 12))
        String(c.doFinal(raw, 12, raw.size - 12))
    } catch (_: Exception) { null }
}

/** pass.zjd.uk — как раньше. */
object Ours : Remote {
    override val kind = Remotes.OURS
    override fun account(): String = PassApi.account()
    override fun meta(): PassMeta? = PassApi.meta()
    override fun download(): Pair<PassMeta, ByteArray>? = PassApi.download()
    override fun upload(data: ByteArray, ifVersion: Long, device: String): PutResult = PassApi.upload(data, ifVersion, device)
    override val hasHistory: Boolean get() = true
}

/** Общее для облаков с меткой версии вместо номера. */
abstract class TagRemote : Remote {
    /** метка и размер файла; null — файла нет */
    protected abstract fun stat(): Pair<String, Long>?
    protected abstract fun get(): Pair<String, ByteArray>?
    /** записать; [expectedTag] null — создать (если файл уже есть — null в ответ). Ответ — новая метка или null (конфликт). */
    protected abstract fun put(data: ByteArray, expectedTag: String?): String?

    private fun metaOf(tag: String, size: Long, sha: String = "", device: String = "") =
        PassMeta(Remotes.versionOf(tag), sha, size, System.currentTimeMillis() / 1000, device)

    override fun meta(): PassMeta? = stat()?.let { (tag, size) -> metaOf(tag, size) }

    override fun download(): Pair<PassMeta, ByteArray>? = get()?.let { (tag, b) -> metaOf(tag, b.size.toLong(), Remotes.hex(b)) to b }

    override fun upload(data: ByteArray, ifVersion: Long, device: String): PutResult {
        val cur = stat()
        val written: String? = if (ifVersion == 0L) {
            if (cur != null) return PutResult.Conflict(metaOf(cur.first, cur.second))
            put(data, null)
        } else {
            if (cur == null) return PutResult.Conflict(null)
            if (Remotes.versionOf(cur.first) != ifVersion) return PutResult.Conflict(metaOf(cur.first, cur.second))
            put(data, cur.first)
        }
        if (written == null) {
            // отказ без чужой правки (правила репозитория, сломанный If-Match у сервера) — это ошибка, а не конфликт:
            // иначе движок качал бы ту же версию, сливал и снова отправлял после каждого сохранения
            val now = stat()
            val same = if (ifVersion == 0L) now == null else now != null && Remotes.versionOf(now.first) == ifVersion
            if (same) throw CabinetError(409, "Облако отказалось принять файл хранилища — проверьте права доступа")
            return PutResult.Conflict(now?.let { metaOf(it.first, it.second) })
        }
        return PutResult.Ok(metaOf(written, data.size.toLong(), Remotes.hex(data), device))
    }
}

/** WebDAV: Яндекс Диск (https://webdav.yandex.ru, пароль приложения), Nextcloud, ownCloud, Koofr и другие. */
class WebDav(base: String, private val user: String, private val pass: String) : TagRemote() {
    override val kind = Remotes.WEBDAV
    private val url = base.trim().trimEnd('/') + "/" + Remotes.FILE_NAME
    private val auth = "Basic " + Base64.encodeToString("$user:$pass".toByteArray(), Base64.NO_WRAP)

    override fun account(): String = "dav-" + Remotes.hex("$url\n$user".toByteArray()).take(16)

    private fun call(method: String, body: ByteArray? = null, headers: Map<String, String> = emptyMap()) =
        Net.request(method, url, body, headers + ("Authorization" to auth), timeoutMs = 25000).also {
            if (it.code == 401 || it.code == 403) throw CabinetError(it.code, "Облако не приняло логин или пароль приложения")
            if (it.code >= 500) throw CabinetError(it.code, "Облако не отвечает (${it.code})")
        }

    private fun tagOf(h: Map<String, String>): String? =
        h["etag"]?.takeIf { it.isNotBlank() } ?: h["last-modified"]?.let { "$it|${h["content-length"].orEmpty()}" }

    override fun stat(): Pair<String, Long>? {
        val r = call("HEAD")
        if (r.code == 404) return null
        if (r.code !in 200..299) throw CabinetError(r.code, "Облако: ответ ${r.code}")
        val tag = tagOf(r.headers) ?: throw CabinetError(500, "Облако не сообщает версию файла (нет ETag и Last-Modified)")
        return tag to (r.headers["content-length"]?.toLongOrNull() ?: 0)
    }

    override fun get(): Pair<String, ByteArray>? {
        val r = call("GET")
        if (r.code == 404) return null
        if (r.code != 200) throw CabinetError(r.code, "Облако: ответ ${r.code}")
        return (tagOf(r.headers) ?: stat()?.first ?: "") to r.body
    }

    override fun put(data: ByteArray, expectedTag: String?): String? {
        val cond = when {
            expectedTag == null -> mapOf("If-None-Match" to "*")
            // слабый ETag (W/…) в If-Match сервер сравнивает строго и всегда отвечает 412 — тогда только сверка метки выше
            expectedTag.startsWith("\"") -> mapOf("If-Match" to expectedTag)
            else -> emptyMap()
        }
        val r = call("PUT", data, cond + ("Content-Type" to "application/octet-stream"))
        if (r.code == 412) return null
        if (r.code !in 200..299) throw CabinetError(r.code, "Облако не приняло файл (${r.code})")
        return r.headers["etag"]?.takeIf { it.isNotBlank() } ?: stat()?.first
    }

    companion object {
        /** Проверка при подключении: логин верный, адрес отвечает. */
        fun check(base: String, user: String, pass: String) {
            WebDav(base, user, pass).stat()
        }
    }
}

/** GitHub: закрытый репозиторий владельца токена. Открытый — отказ (файл зашифрован, но выкладывать его незачем). */
class GitHub(private val token: String, private val owner: String, private val repo: String, private val appName: String = "Cloud Pass") : TagRemote() {
    override val kind = Remotes.GITHUB
    override fun account(): String = "gh-" + Remotes.hex("$owner/$repo".lowercase().toByteArray()).take(16)

    private fun call(method: String, path: String, body: JSONObject? = null) = api(token, method, "/repos/$owner/$repo$path", body)

    override fun stat(): Pair<String, Long>? {
        val r = call("GET", "/contents/")
        if (r.code == 404) return null // пустой репозиторий
        if (r.code != 200) throw CabinetError(r.code, message(r))
        val a = try { JSONArray(r.text) } catch (_: Exception) { return null }
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            if (o.optString("name") == FILE) return o.optString("sha") to o.optLong("size")
        }
        return null
    }

    override fun get(): Pair<String, ByteArray>? {
        val (sha, _) = stat() ?: return null
        val r = call("GET", "/git/blobs/$sha")
        if (r.code != 200) throw CabinetError(r.code, message(r))
        return sha to Base64.decode(JSONObject(r.text).optString("content"), Base64.DEFAULT)
    }

    override fun put(data: ByteArray, expectedTag: String?): String? {
        val body = JSONObject().put("message", "$appName: ${android.os.Build.MODEL}")
            .put("content", Base64.encodeToString(data, Base64.NO_WRAP))
        if (expectedTag != null) body.put("sha", expectedTag)
        val r = call("PUT", "/contents/$FILE", body)
        if (r.code == 409 || r.code == 422) return null // sha не тот (или файл уже есть); upload отличит отказ от чужой правки
        if (r.code !in 200..201) throw CabinetError(r.code, message(r))
        return JSONObject(r.text).optJSONObject("content")?.optString("sha")
    }

    companion object {
        const val FILE = "vault.kdbx"

        fun api(token: String, method: String, path: String, body: JSONObject? = null) =
            Net.request(method, "https://api.github.com$path", body?.toString()?.toByteArray(), mapOf(
                "Authorization" to "Bearer $token", "Accept" to "application/vnd.github+json",
                "X-GitHub-Api-Version" to "2022-11-28"), timeoutMs = 25000).also {
                if (it.code == 401) throw CabinetError(401, "GitHub не принял токен — создайте новый")
                if (it.code >= 500) throw CabinetError(it.code, "GitHub не отвечает (${it.code})")
            }

        fun message(r: uk.zjd.cloudpass.HttpResult): String =
            (try { JSONObject(r.text).optString("message") } catch (_: Exception) { "" }).ifEmpty { "GitHub: ответ ${r.code}" }

        /** Подключение: владелец токена, закрытый репозиторий (создаётся, если нет). Ответ — настройки для Remotes.set. */
        fun connect(token: String): JSONObject {
            val me = api(token, "GET", "/user")
            if (me.code != 200) throw CabinetError(me.code, message(me))
            val login = JSONObject(me.text).optString("login")
            var r = api(token, "GET", "/repos/$login/${Remotes.GITHUB_REPO}")
            if (r.code == 404) {
                r = api(token, "POST", "/user/repos", JSONObject().put("name", Remotes.GITHUB_REPO).put("private", true)
                    .put("auto_init", true).put("description", "Encrypted KeePass vault (Cloud Pass / Vice Pass)"))
                if (r.code !in 200..201) throw CabinetError(r.code, "Не удалось создать репозиторий: " + message(r) +
                    " (нужен токен с правом repo)")
            } else if (r.code != 200) throw CabinetError(r.code, message(r))
            if (!JSONObject(r.text).optBoolean("private", false))
                throw CabinetError(409, "Репозиторий ${Remotes.GITHUB_REPO} открытый — сделайте его закрытым или удалите")
            return JSONObject().put("token", token).put("owner", login).put("repo", Remotes.GITHUB_REPO)
        }
    }
}

/**
 * Документ у поставщика Android (Google Диск, Яндекс Диск, Dropbox, OneDrive…), выбранный в системном окне.
 * Метка версии — sha256 содержимого: время изменения у поставщиков бывает 0, а правка может не менять размер.
 */
class Saf(private val ctx: Context, private val uri: Uri) : TagRemote() {
    override val kind = Remotes.SAF
    override fun account(): String = "saf-" + Remotes.hex(uri.toString().toByteArray()).take(16)

    private fun read(): ByteArray? = try {
        ctx.contentResolver.openInputStream(uri)?.use { it.readBytes() }
    } catch (e: SecurityException) {
        throw CabinetError(403, "Нет доступа к файлу в облаке — выберите его заново в «Аккаунт и облако»")
    } catch (e: java.io.FileNotFoundException) { null }

    // пустой документ (только что созданный) — хранилища там ещё нет
    override fun stat(): Pair<String, Long>? = read()?.takeIf { it.isNotEmpty() }?.let { Remotes.hex(it) to it.size.toLong() }

    override fun get(): Pair<String, ByteArray>? = read()?.takeIf { it.isNotEmpty() }?.let { Remotes.hex(it) to it }

    override fun put(data: ByteArray, expectedTag: String?): String? {
        val cur = stat()?.first
        if (cur != expectedTag) return null // создать — только в пустой документ; заменить — только ту версию, что видели
        ctx.contentResolver.openOutputStream(uri, "wt")?.use { it.write(data); it.flush() }
            ?: throw CabinetError(500, "Файл в облаке не открылся для записи")
        return Remotes.hex(data)
    }
}

/** Ссылка в адресе (для подсказок). */
internal fun enc(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
