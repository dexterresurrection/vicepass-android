package uk.zjd.cloudpass.importer

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.Locale
import java.util.zip.ZipInputStream

/**
 * Импорт паролей и кодов 2FA из чужих менеджеров (Cloud Pass / Vice Pass). Только разбор файла — без Android и без базы.
 * Содержимое файла никуда не пишется: ни в журнал, ни в сообщения об ошибках (там только вид ошибки).
 *
 *  CSV:  Google / Chrome / Edge / Opera / Яндекс / Brave (name,url,username,password,note), Firefox, Apple (OTPAuth),
 *        Bitwarden, 1Password, LastPass (http://sn — заметка), Proton Pass, Dashlane, KeePassXC, RoboForm, Kaspersky
 *        и любой CSV с похожими заголовками;
 *  JSON: Bitwarden и Bitwarden Authenticator (без шифрования), Enpass, Proton Pass, Aegis (и с паролем), 2FAS (и с паролем),
 *        LastPass Authenticator, andOTP, FreeOTP+, CXF (FIDO Credential Exchange — он же приходит при прямом переносе);
 *  ZIP:  1Password (.1pux), Proton Pass (data.json), Dashlane (CSV в архиве);
 *  XML:  KeePass 2 (Файл → Экспорт → KeePass XML);
 *  TXT:  Kaspersky Password Manager, любой текст со ссылками otpauth:// и otpauth-migration:// (Ente, Proton Authenticator…).
 * Файл KeePass (.kdbx) сюда не идёт: его сливает в базу «Объединить» (нужен пароль того файла).
 */
data class ImportItem(
    val title: String,
    val username: String = "",
    val password: String = "",
    val url: String = "",
    val notes: String = "",
    /** otpauth://… или голый секрет base32 */
    val otp: String = "",
    val folder: String = "",
    val extra: List<Pair<String, String>> = emptyList(),
    val passkey: ImportPasskey? = null,
)

/** Ключ доступа (passkey) — в полях записи так, как их пишет KeePassXC (KPEX_PASSKEY_*). */
data class ImportPasskey(
    val rpId: String,
    /** base64url без «=» */
    val credentialId: String,
    /** base64url без «=» */
    val userHandle: String,
    val username: String,
    val privateKeyPem: String,
)

open class ImportException(message: String) : Exception(message)

/** Файл зашифрован паролем программы-источника: спросить пароль и вызвать parse ещё раз. */
class ImportNeedsPassword(val format: ImportFormat) : ImportException("Файл защищён паролем")

class ImportWrongPassword : ImportException("Неверный пароль файла")

enum class ImportFormat {
    CSV, BITWARDEN_JSON, ONEPASSWORD_1PUX, KEEPASS, KEEPASS_XML, PROTON_ZIP, PROTON_JSON, DASHLANE_ZIP, ENPASS_JSON,
    AEGIS, TWOFAS, LASTPASS_AUTH, ANDOTP, FREEOTP_PLUS, CXF, OTPAUTH_TEXT, KASPERSKY_TXT,
}

/** Сколько чего в файле — для вопроса «Перенести?» перед записью в базу. */
data class ImportSummary(val total: Int, val passwords: Int, val codes: Int, val passkeys: Int, val notesOnly: Int)

object Importer {

    fun detect(fileName: String, data: ByteArray): ImportFormat {
        val name = fileName.lowercase(Locale.ROOT)
        if (data.size >= 4 && data[0] == 0x03.toByte() && data[1] == 0xD9.toByte() && data[2] == 0xA2.toByte() && data[3] == 0x9A.toByte())
            return ImportFormat.KEEPASS
        if (data.isEmpty() && name.endsWith(".kdbx")) return ImportFormat.KEEPASS
        if (data.size >= 2 && data[0] == 'P'.code.toByte() && data[1] == 'K'.code.toByte()) {
            val names = zipNames(data)
            return when {
                "export.data" in names -> ImportFormat.ONEPASSWORD_1PUX
                names.any { it.endsWith("data.json") || it.endsWith("data.pgp") } -> ImportFormat.PROTON_ZIP
                names.any { it.lowercase(Locale.ROOT).endsWith(".csv") } -> ImportFormat.DASHLANE_ZIP
                else -> ImportFormat.ONEPASSWORD_1PUX
            }
        }
        val text = String(data, Charsets.UTF_8).trimStart('﻿', ' ', '\n', '\r', '\t')
        if (text.startsWith("<") && text.contains("<KeePassFile")) return ImportFormat.KEEPASS_XML
        if (text.startsWith("{") || text.startsWith("[")) return detectJson(text) ?: ImportFormat.BITWARDEN_JSON
        if (name.endsWith(".json")) return detectJson(text) ?: ImportFormat.BITWARDEN_JSON
        if (Formats.looksKaspersky(text)) return ImportFormat.KASPERSKY_TXT
        if (!looksCsvHeader(text) && OTPAUTH_RE.containsMatchIn(text)) return ImportFormat.OTPAUTH_TEXT
        return ImportFormat.CSV
    }

    private fun detectJson(text: String): ImportFormat? {
        val t = text.trimStart()
        if (t.startsWith("[")) {
            val arr = try { JSONArray(t) } catch (_: Exception) { return if (OTPAUTH_RE.containsMatchIn(t)) ImportFormat.OTPAUTH_TEXT else null }
            val first = arr.optJSONObject(0)
            return when {
                first != null && first.has("secret") && (first.has("type") || first.has("issuer")) -> ImportFormat.ANDOTP
                OTPAUTH_RE.containsMatchIn(t.replace("\\/", "/")) -> ImportFormat.OTPAUTH_TEXT
                else -> null
            }
        }
        val o = try { JSONObject(t) } catch (_: Exception) { return if (OTPAUTH_RE.containsMatchIn(t)) ImportFormat.OTPAUTH_TEXT else null }
        return when {
            o.has("exporterRpId") || (o.optJSONArray("accounts")?.optJSONObject(0)?.has("items") == true) || o.has("payload") && o.has("exporter") -> ImportFormat.CXF
            o.has("db") && o.has("header") -> ImportFormat.AEGIS
            o.has("services") || o.has("servicesEncrypted") -> ImportFormat.TWOFAS
            o.has("vaults") && o.optJSONObject("vaults") != null -> ImportFormat.PROTON_JSON
            o.optJSONArray("accounts")?.optJSONObject(0)?.let { it.has("secret") || it.has("issuerName") } == true -> ImportFormat.LASTPASS_AUTH
            o.has("tokens") && o.optJSONArray("tokens") != null -> ImportFormat.FREEOTP_PLUS
            o.optJSONArray("items")?.optJSONObject(0)?.let { it.has("fields") && !it.has("login") && it.has("title") } == true -> ImportFormat.ENPASS_JSON
            o.has("items") || o.has("encrypted") -> ImportFormat.BITWARDEN_JSON
            OTPAUTH_RE.containsMatchIn(t.replace("\\/", "/")) -> ImportFormat.OTPAUTH_TEXT
            else -> null
        }
    }

    /** Разбор файла. [password] — пароль файла (Aegis, 2FAS), если [ImportNeedsPassword] его потребовал. */
    fun parse(fileName: String, data: ByteArray, password: CharArray? = null): List<ImportItem> {
        val f = detect(fileName, data)
        fun text() = String(data, Charsets.UTF_8).trimStart('﻿')
        return when (f) {
            ImportFormat.CSV -> parseCsv(text())
            ImportFormat.BITWARDEN_JSON -> parseBitwardenJson(text())
            ImportFormat.ONEPASSWORD_1PUX -> parse1pux(data)
            ImportFormat.KEEPASS -> throw ImportException("Это файл KeePass — его объединяют с хранилищем (нужен пароль того файла)")
            ImportFormat.KEEPASS_XML -> Formats.keepassXml(data)
            ImportFormat.PROTON_ZIP -> Formats.protonZip(data)
            ImportFormat.PROTON_JSON -> Formats.protonJson(text())
            ImportFormat.DASHLANE_ZIP -> Formats.dashlaneZip(data)
            ImportFormat.ENPASS_JSON -> Formats.enpass(text())
            ImportFormat.AEGIS -> TwoFa.aegis(text(), password)
            ImportFormat.TWOFAS -> TwoFa.twoFas(text(), password)
            ImportFormat.LASTPASS_AUTH -> TwoFa.lastPassAuth(text())
            ImportFormat.ANDOTP -> TwoFa.andOtp(text())
            ImportFormat.FREEOTP_PLUS -> TwoFa.freeOtpPlus(text())
            ImportFormat.CXF -> Cxf.parse(text())
            ImportFormat.OTPAUTH_TEXT -> TwoFa.otpauthText(text())
            ImportFormat.KASPERSKY_TXT -> Formats.kaspersky(text())
        }
    }

    fun summarize(items: List<ImportItem>): ImportSummary = ImportSummary(
        total = items.size,
        passwords = items.count { it.password.isNotEmpty() },
        codes = items.count { it.otp.isNotEmpty() },
        passkeys = items.count { it.passkey != null },
        notesOnly = items.count { it.password.isEmpty() && it.otp.isEmpty() && it.passkey == null },
    )

    internal val OTPAUTH_RE = Regex("""otpauth(-migration)?://[^\s"'<>,;]+""", RegexOption.IGNORE_CASE)

    private fun looksCsvHeader(text: String): Boolean {
        val head = text.substringBefore('\n').lowercase(Locale.ROOT)
        return listOf("password", "username", "login", "totp", "otpauth", "url", "title", "name").count { it in head } >= 2 &&
            (head.count { it == ',' } + head.count { it == ';' } + head.count { it == '\t' }) >= 1
    }

    internal fun zipNames(data: ByteArray): List<String> {
        val out = mutableListOf<String>()
        try {
            ZipInputStream(ByteArrayInputStream(data)).use { z -> while (true) { val e = z.nextEntry ?: break; out.add(e.name) } }
        } catch (_: Exception) {}
        return out
    }

    internal fun zipEntries(data: ByteArray, want: (String) -> Boolean): Map<String, ByteArray> {
        val out = LinkedHashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(data)).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (!e.isDirectory && want(e.name)) out[e.name] = z.readBytes()
            }
        }
        return out
    }

    // ── CSV ──

    /** RFC 4180: кавычки, "" внутри, переводы строк в поле; разделитель — запятая, точка с запятой или табуляция. */
    fun csvRows(text: String): List<List<String>> {
        val s = text.trimStart('﻿')
        val firstLine = s.substringBefore('\n')
        val delim = listOf(',', ';', '\t').maxByOrNull { d -> firstLine.count { it == d } } ?: ','
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val cell = StringBuilder()
        var quoted = false
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < s.length && s[i + 1] == '"') { cell.append('"'); i++ } else quoted = false
                } else cell.append(c)
            } else when (c) {
                '"' -> quoted = true
                delim -> { row.add(cell.toString()); cell.setLength(0) }
                '\r' -> {}
                '\n' -> { row.add(cell.toString()); cell.setLength(0); rows.add(row); row = mutableListOf() }
                else -> cell.append(c)
            }
            i++
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) { row.add(cell.toString()); rows.add(row) }
        return rows.filter { r -> r.any { it.isNotBlank() } }
    }

    private val TITLE = listOf("title", "name", "account", "site", "item name", "website name", "account name", "account_name",
        "название", "имя")
    private val URL = listOf("url", "login_uri", "website", "web site", "uri", "urls", "login url", "hostname", "origin",
        "website url", "адрес", "сайт")
    private val USER = listOf("username", "login_username", "login", "user", "user name", "login name", "логин", "имя пользователя")
    /** e-mail — логин, если колонки логина нет или она пустая (Proton Pass: email + username) */
    private val EMAIL = listOf("email", "e-mail", "itememail")
    private val PASS = listOf("password", "login_password", "pass", "passwd", "pwd", "пароль")
    private val NOTES = listOf("notes", "note", "notesplain", "extra", "comments", "comment", "заметки", "примечание", "комментарий")
    private val OTP = listOf("totp", "otp", "otpauth", "login_totp", "one-time password", "2fa", "one time password",
        "otpurl", "otpsecret", "totp secret", "totp uri")
    private val FOLDER = listOf("folder", "group", "grouping", "category", "vault", "группа", "папка")
    /** служебные колонки, которые не переносим в доп. поля */
    private val SKIP = setOf("favorite", "type", "reprompt", "fields", "httprealm", "formactionorigin", "guid", "timecreated",
        "timelastused", "timepasswordchanged", "icon", "last modified", "created", "archived", "tags", "fav", "createtime",
        "modifytime", "matchurl", "rffieldsv2", "login_fido2credentials")

    /**
     * [lenient] — разрешить файлы без колонок пароля и логина (заметки Dashlane, коды Bitwarden Authenticator):
     * тогда нужна хотя бы колонка названия, заметки или кода 2FA.
     */
    fun parseCsv(text: String, lenient: Boolean = false): List<ImportItem> {
        val rows = csvRows(text)
        if (rows.size < 2) throw ImportException("В файле нет записей (нужна строка заголовков и хотя бы одна строка)")
        val head = rows[0].map { it.trim().lowercase(Locale.ROOT) }
        fun col(names: List<String>) = names.firstNotNullOfOrNull { n -> head.indexOf(n).takeIf { it >= 0 } }
        val cTitle = col(TITLE)
        val cUrl = col(URL)
        val cUser = col(USER)
        val cEmail = col(EMAIL)
        val cPass = col(PASS)
        val cNotes = col(NOTES)
        val cOtp = col(OTP)
        val cFolder = col(FOLDER)
        if (cPass == null && cUser == null && cEmail == null && cOtp == null && !lenient)
            throw ImportException("Не нашёл колонок «password» и «username» — это не экспорт паролей?")
        val used = setOfNotNull(cTitle, cUrl, cUser, cEmail, cPass, cNotes, cOtp, cFolder)
        val fieldsCol = head.indexOf("fields").takeIf { it >= 0 }
        return rows.drop(1).map { r ->
            fun v(c: Int?) = c?.let { r.getOrNull(it) }?.trim().orEmpty()
            // LastPass: защищённая заметка — адрес «http://sn»
            val url = v(cUrl).takeUnless { it.equals("http://sn", ignoreCase = true) }.orEmpty()
            val email = v(cEmail)
            val user = v(cUser).ifEmpty { email }
            val extra = head.indices.filter { it !in used && head[it] !in SKIP && v(it).isNotEmpty() }
                .map { rows[0][it].trim() to v(it) }.toMutableList()
            if (email.isNotEmpty() && email != user) extra.add(0, "E-mail" to email)
            // Bitwarden CSV: доп. поля «имя: значение» построчно
            v(fieldsCol).lines().filter { ':' in it }.forEach { extra.add(it.substringBefore(':').trim() to it.substringAfter(':').trim()) }
            ImportItem(
                title = v(cTitle).ifEmpty { hostOf(url) }.ifEmpty { user }.ifEmpty { extra.firstOrNull()?.second.orEmpty().take(60) }
                    .ifEmpty { "Без названия" },
                username = user, password = v(cPass), url = url, notes = v(cNotes), otp = v(cOtp), folder = v(cFolder),
                extra = extra,
            )
        }.filter { it.password.isNotEmpty() || it.username.isNotEmpty() || it.notes.isNotEmpty() || it.otp.isNotEmpty() || it.extra.isNotEmpty() }
    }

    fun hostOf(url: String): String =
        url.substringAfter("://", url).substringBefore('/').substringBefore('?').substringBefore(':').removePrefix("www.")

    /** JSON без текста исключения: сообщение org.json содержит кусок файла (пароли). */
    internal fun json(text: String): JSONObject = try { JSONObject(text.trimStart('﻿')) } catch (_: Exception) {
        throw ImportException("Файл JSON не читается — он целый?")
    }

    // ── Bitwarden JSON ──

    fun parseBitwardenJson(text: String): List<ImportItem> {
        val root = json(text)
        if (root.optBoolean("encrypted", false))
            throw ImportException("Это зашифрованный экспорт Bitwarden — выгрузите заново в формате «.json» без пароля")
        val items = root.optJSONArray("items") ?: throw ImportException("В JSON нет списка items — это не экспорт Bitwarden?")
        val folders = HashMap<String, String>()
        root.optJSONArray("folders")?.let { arr -> for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { folders[it.optString("id")] = it.optString("name") } }
        root.optJSONArray("collections")?.let { arr -> for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { folders[it.optString("id")] = it.optString("name") } }
        val out = mutableListOf<ImportItem>()
        for (i in 0 until items.length()) {
            val it = items.optJSONObject(i) ?: continue
            val extra = mutableListOf<Pair<String, String>>()
            it.optJSONArray("fields")?.let { f -> for (j in 0 until f.length()) f.optJSONObject(j)?.let { x ->
                if (x.optString("name").isNotEmpty()) extra.add(x.optString("name") to x.optString("value").orNull()) } }
            val login = it.optJSONObject("login")
            val uris = login?.optJSONArray("uris")
            val urls = (0 until (uris?.length() ?: 0)).mapNotNull { j -> uris?.optJSONObject(j)?.optString("uri")?.takeIf { u -> u.isNotEmpty() && u != "null" } }
            urls.drop(1).forEachIndexed { j, u -> extra.add("URL ${j + 2}" to u) }
            it.optJSONObject("card")?.let { c -> listOf("cardholderName" to "Владелец карты", "brand" to "Платёжная система",
                "number" to "Номер карты", "expMonth" to "Месяц", "expYear" to "Год", "code" to "CVV").forEach { (k, n) ->
                c.optString(k).takeIf { v -> v.isNotEmpty() && v != "null" }?.let { v -> extra.add(n to v) } } }
            it.optJSONObject("identity")?.let { c -> c.keys().forEach { k -> c.optString(k).takeIf { v -> v.isNotEmpty() && v != "null" }?.let { v -> extra.add(k to v) } } }
            it.optJSONObject("sshKey")?.let { c -> c.keys().forEach { k -> c.optString(k).takeIf { v -> v.isNotEmpty() && v != "null" }?.let { v -> extra.add("SSH $k" to v) } } }
            val folder = folders[it.optString("folderId")] ?: it.optJSONArray("collectionIds")?.optString(0)?.let { c -> folders[c] }
            out.add(ImportItem(
                title = it.optString("name").orNull().ifEmpty { "Без названия" },
                username = login?.optString("username").orNull(), password = login?.optString("password").orNull(),
                url = urls.firstOrNull().orEmpty(), notes = it.optString("notes").orNull(), otp = login?.optString("totp").orNull(),
                folder = folder.orEmpty(), extra = extra,
            ))
        }
        return out
    }

    internal fun String?.orNull(): String = if (this == null || this == "null") "" else this

    // ── 1Password 1PUX ──

    fun parse1pux(data: ByteArray): List<ImportItem> {
        val raw = zipEntries(data) { it == "export.data" }["export.data"]?.toString(Charsets.UTF_8)
            ?: throw ImportException("В архиве нет export.data — это не экспорт 1Password (.1pux)?")
        val root = json(raw)
        val out = mutableListOf<ImportItem>()
        val accounts = root.optJSONArray("accounts") ?: JSONArray()
        for (a in 0 until accounts.length()) {
            val vaults = accounts.optJSONObject(a)?.optJSONArray("vaults") ?: continue
            for (v in 0 until vaults.length()) {
                val vault = vaults.optJSONObject(v) ?: continue
                val vname = vault.optJSONObject("attrs")?.optString("name").orEmpty()
                val items = vault.optJSONArray("items") ?: continue
                for (i in 0 until items.length()) {
                    val item = items.optJSONObject(i) ?: continue
                    if (item.optString("state") == "archived") continue
                    val ov = item.optJSONObject("overview") ?: JSONObject()
                    val det = item.optJSONObject("details") ?: JSONObject()
                    var user = ""; var pass = ""; var otp = ""
                    val extra = mutableListOf<Pair<String, String>>()
                    det.optJSONArray("loginFields")?.let { lf -> for (j in 0 until lf.length()) lf.optJSONObject(j)?.let { f ->
                        when (f.optString("designation")) {
                            "username" -> user = f.optString("value")
                            "password" -> pass = f.optString("value")
                            else -> if (f.optString("value").isNotEmpty() && f.optString("name").isNotEmpty()) extra.add(f.optString("name") to f.optString("value"))
                        } } }
                    if (pass.isEmpty()) pass = det.optString("password")
                    det.optJSONArray("sections")?.let { ss -> for (j in 0 until ss.length()) {
                        val fields = ss.optJSONObject(j)?.optJSONArray("fields") ?: continue
                        for (k in 0 until fields.length()) {
                            val f = fields.optJSONObject(k) ?: continue
                            val value = f.optJSONObject("value") ?: continue
                            val key = value.keys().asSequence().firstOrNull() ?: continue
                            val raw = value.opt(key)
                            val s = when (raw) { is JSONObject -> raw.toString(); null -> ""; else -> raw.toString() }
                            if (s.isEmpty() || s == "null") continue
                            if (key == "totp" && otp.isEmpty()) otp = s else extra.add(f.optString("title").ifEmpty { key } to s)
                        }
                    } }
                    val urls = ov.optJSONArray("urls")
                    val url = ov.optString("url").ifEmpty { urls?.optJSONObject(0)?.optString("url").orEmpty() }
                    out.add(ImportItem(title = ov.optString("title").ifEmpty { "Без названия" }, username = user, password = pass,
                        url = url, notes = det.optString("notesPlain"), otp = otp, folder = vname, extra = extra))
                }
            }
        }
        return out
    }

    /** otpauth-ссылка из того, что дал экспорт (ссылка как есть, голый секрет — в ссылку). */
    fun otpUri(otp: String, title: String, username: String): String? {
        val t = otp.trim()
        if (t.isEmpty()) return null
        if (t.startsWith("otpauth://", ignoreCase = true)) return t
        if (t.startsWith("steam://", ignoreCase = true)) return null
        val secret = t.replace(" ", "").replace("-", "").uppercase(Locale.ROOT)
        if (!secret.matches(Regex("^[A-Z2-7]+=*$"))) return null
        fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")
        val label = enc(title.ifEmpty { "Import" }) + (if (username.isNotEmpty()) ":" + enc(username) else "")
        return "otpauth://totp/$label?secret=$secret&issuer=${enc(title.ifEmpty { "Import" })}"
    }
}
