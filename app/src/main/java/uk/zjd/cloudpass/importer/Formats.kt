package uk.zjd.cloudpass.importer

import org.json.JSONArray
import org.json.JSONObject
import org.w3c.dom.Element
import org.w3c.dom.Node
import uk.zjd.cloudpass.importer.Importer.orNull
import java.io.ByteArrayInputStream
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

/** Менеджеры паролей со своими форматами: KeePass XML, Proton Pass, Dashlane, Enpass, Kaspersky. */
internal object Formats {

    // ── KeePass 2 XML (Файл → Экспорт → KeePass XML 2.x) ──

    fun keepassXml(data: ByteArray): List<ImportItem> {
        val f = DocumentBuilderFactory.newInstance()
        // без внешних сущностей и DTD — файл чужой
        runCatching { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        runCatching { f.setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { f.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        runCatching { f.setAttribute("http://javax.xml.XMLConstants/property/accessExternalDTD", "") }
        f.isExpandEntityReferences = false
        val doc = try { f.newDocumentBuilder().parse(ByteArrayInputStream(data)) } catch (_: Exception) {
            throw ImportException("Файл XML не читается — он целый?")
        }
        if (doc.documentElement.getElementsByTagName("CipherValue").length > 0 && doc.documentElement.getElementsByTagName("Entry").length == 0)
            throw ImportException("Это зашифрованный XML — выгрузите KeePass XML без шифрования")
        val root = child(doc.documentElement, "Root") ?: throw ImportException("В XML нет раздела Root — это не экспорт KeePass?")
        val recycle = child(doc.documentElement, "Meta")?.let { m -> child(m, "RecycleBinUUID")?.textContent?.trim() }.orEmpty()
        val out = mutableListOf<ImportItem>()
        fun walk(g: Element, path: String, top: Boolean) {
            val uuid = child(g, "UUID")?.textContent?.trim().orEmpty()
            if (recycle.isNotEmpty() && uuid == recycle && recycle != "AAAAAAAAAAAAAAAAAAAAAA==") return
            val name = child(g, "Name")?.textContent.orEmpty()
            val here = if (top) "" else if (path.isEmpty()) name else "$path/$name"
            for (n in children(g)) when (n.tagName) {
                "Entry" -> entry(n, here)?.let { out.add(it) }
                "Group" -> walk(n, here, false)
            }
        }
        children(root).filter { it.tagName == "Group" }.forEach { walk(it, "", true) }
        return out
    }

    private fun entry(e: Element, folder: String): ImportItem? {
        val s = LinkedHashMap<String, String>()
        for (st in children(e).filter { it.tagName == "String" }) {
            val k = child(st, "Key")?.textContent ?: continue
            s[k] = child(st, "Value")?.textContent.orEmpty()
        }
        val title = s.remove("Title").orEmpty()
        val user = s.remove("UserName").orEmpty()
        val pass = s.remove("Password").orEmpty()
        val url = s.remove("URL").orEmpty()
        val notes = s.remove("Notes").orEmpty()
        val otp = s.remove("otp").orEmpty()
        val extra = s.filterValues { it.isNotEmpty() }.map { it.key to it.value }
        if (title.isEmpty() && user.isEmpty() && pass.isEmpty() && notes.isEmpty() && extra.isEmpty()) return null
        return ImportItem(title.ifEmpty { Importer.hostOf(url) }.ifEmpty { "Без названия" }, user, pass, url, notes, otp, folder, extra)
    }

    private fun children(e: Element): List<Element> {
        val out = mutableListOf<Element>()
        val nl = e.childNodes
        for (i in 0 until nl.length) (nl.item(i) as? Element)?.let { out.add(it) }
        return out
    }

    private fun child(e: Element, tag: String): Element? {
        val nl = e.childNodes
        for (i in 0 until nl.length) { val n = nl.item(i); if (n.nodeType == Node.ELEMENT_NODE && n.nodeName == tag) return n as Element }
        return null
    }

    // ── Proton Pass: zip с «Proton Pass/data.json» или сам data.json ──

    fun protonZip(data: ByteArray): List<ImportItem> {
        val names = Importer.zipNames(data)
        if (names.any { it.endsWith(".pgp") } && names.none { it.endsWith("data.json") })
            throw ImportException("Это экспорт Proton Pass, зашифрованный PGP — выгрузите заново без шифрования (CSV или zip без PGP)")
        val json = Importer.zipEntries(data) { it.endsWith("data.json") }.values.firstOrNull()
            ?: throw ImportException("В архиве нет data.json — это не экспорт Proton Pass?")
        return protonJson(json.toString(Charsets.UTF_8))
    }

    fun protonJson(text: String): List<ImportItem> {
        val root = Importer.json(text)
        if (root.optBoolean("encrypted", false)) throw ImportException("Экспорт Proton Pass зашифрован — выгрузите заново без шифрования")
        val vaults = root.optJSONObject("vaults") ?: throw ImportException("В файле нет хранилищ Proton Pass")
        val out = mutableListOf<ImportItem>()
        for (vid in vaults.keys()) {
            val v = vaults.optJSONObject(vid) ?: continue
            val vname = v.optString("name").orNull()
            val items = v.optJSONArray("items") ?: continue
            for (i in 0 until items.length()) {
                val it = items.optJSONObject(i) ?: continue
                if (it.optInt("state", 1) == 2) continue // в корзине
                val d = it.optJSONObject("data") ?: continue
                val meta = d.optJSONObject("metadata") ?: JSONObject()
                val c = d.optJSONObject("content") ?: JSONObject()
                val extra = mutableListOf<Pair<String, String>>()
                var otp = ""
                d.optJSONArray("extraFields")?.let { arr -> for (j in 0 until arr.length()) arr.optJSONObject(j)?.let { x ->
                    val value = x.optJSONObject("data")?.optString("content").orNull()
                    if (value.isEmpty()) return@let
                    if (x.optString("type") == "totp" && otp.isEmpty()) otp = value
                    else extra.add(x.optString("fieldName").ifEmpty { "Поле" } to value)
                } }
                var user = ""; var pass = ""; var url = ""
                when (d.optString("type")) {
                    "login" -> {
                        val email = c.optString("itemEmail").orNull()
                        user = c.optString("itemUsername").orNull().ifEmpty { c.optString("username").orNull() }.ifEmpty { email }
                        if (email.isNotEmpty() && email != user) extra.add(0, "E-mail" to email)
                        pass = c.optString("password").orNull()
                        val urls = c.optJSONArray("urls")
                        url = urls?.optString(0).orNull()
                        for (j in 1 until (urls?.length() ?: 0)) extra.add("URL ${j + 1}" to urls!!.optString(j))
                        c.optString("totpUri").orNull().takeIf { it.isNotEmpty() }?.let { otp = it }
                    }
                    "creditCard" -> listOf("cardholderName" to "Владелец карты", "number" to "Номер карты", "expirationDate" to "Срок",
                        "verificationNumber" to "CVV", "pin" to "PIN").forEach { (k, n) -> c.optString(k).orNull().takeIf { it.isNotEmpty() }?.let { extra.add(n to it) } }
                    "alias" -> extra.add("Псевдоним" to it.optString("aliasEmail").orNull())
                    else -> c.keys().forEach { k -> (c.opt(k) as? String)?.takeIf { s -> s.isNotEmpty() }?.let { s -> extra.add(k to s) } }
                }
                out.add(ImportItem(meta.optString("name").orNull().ifEmpty { Importer.hostOf(url) }.ifEmpty { "Без названия" },
                    user, pass, url, meta.optString("note").orNull(), otp, vname, extra.filter { it.second.isNotEmpty() }))
            }
        }
        return out
    }

    // ── Dashlane: «Экспорт в CSV» — zip с credentials.csv, securenotes.csv, payments.csv, ids.csv, personalInfo.csv ──

    fun dashlaneZip(data: ByteArray): List<ImportItem> {
        val files = Importer.zipEntries(data) { it.lowercase(Locale.ROOT).endsWith(".csv") }
        if (files.isEmpty()) throw ImportException("В архиве нет CSV")
        val out = mutableListOf<ImportItem>()
        for ((name, bytes) in files) {
            val text = bytes.toString(Charsets.UTF_8)
            val n = name.substringAfterLast('/').lowercase(Locale.ROOT)
            val items = try { Importer.parseCsv(text, lenient = true) } catch (_: ImportException) { continue }
            val folder = when {
                n.startsWith("credentials") -> ""
                n.startsWith("securenotes") -> "Заметки"
                n.startsWith("payments") -> "Платёжные данные"
                n.startsWith("ids") -> "Документы"
                n.startsWith("personalinfo") -> "Личные данные"
                else -> n.removeSuffix(".csv")
            }
            out += items.map { if (folder.isEmpty() || it.folder.isNotEmpty()) it else it.copy(folder = folder) }
        }
        if (out.isEmpty()) throw ImportException("В архиве Dashlane не нашлось записей")
        return out
    }

    // ── Enpass JSON ──

    fun enpass(text: String): List<ImportItem> {
        val root = Importer.json(text)
        val folders = HashMap<String, String>()
        root.optJSONArray("folders")?.let { a -> for (i in 0 until a.length()) a.optJSONObject(i)?.let { folders[it.optString("uuid")] = it.optString("title") } }
        val items = root.optJSONArray("items") ?: JSONArray()
        val out = mutableListOf<ImportItem>()
        for (i in 0 until items.length()) {
            val it = items.optJSONObject(i) ?: continue
            if (it.optInt("trashed", 0) == 1 || it.optInt("archived", 0) == 1) continue
            var user = ""; var pass = ""; var url = ""; var otp = ""; var email = ""
            val extra = mutableListOf<Pair<String, String>>()
            it.optJSONArray("fields")?.let { f -> for (j in 0 until f.length()) f.optJSONObject(j)?.let { x ->
                val v = x.optString("value").orNull()
                if (v.isEmpty() || x.optInt("deleted", 0) == 1) return@let
                when (x.optString("type")) {
                    "username" -> if (user.isEmpty()) user = v else extra.add(x.optString("label") to v)
                    "email" -> if (email.isEmpty()) email = v else extra.add(x.optString("label") to v)
                    "password" -> if (pass.isEmpty()) pass = v else extra.add(x.optString("label") to v)
                    "url" -> if (url.isEmpty()) url = v else extra.add(x.optString("label") to v)
                    "totp" -> if (otp.isEmpty()) otp = v else extra.add(x.optString("label") to v)
                    "section" -> {}
                    else -> extra.add(x.optString("label").ifEmpty { "Поле" } to v)
                }
            } }
            if (user.isEmpty()) user = email else if (email.isNotEmpty()) extra.add(0, "E-mail" to email)
            val folder = it.optJSONArray("folders")?.optString(0)?.let { f -> folders[f] }.orEmpty()
            out.add(ImportItem(it.optString("title").orNull().ifEmpty { "Без названия" }, user, pass, url, it.optString("note").orNull(), otp, folder, extra))
        }
        return out
    }

    // ── Kaspersky Password Manager: «Экспорт в TXT» — блоки «Метка: значение», между записями «---» ──

    private val KPM_TITLE = listOf("website name", "application", "name", "название сайта", "название веб-сайта", "название", "приложение", "имя")
    private val KPM_URL = listOf("website url", "url", "адрес сайта", "адрес веб-сайта", "адрес", "ссылка")
    private val KPM_LOGIN_NAME = listOf("login name", "account name", "имя учетной записи", "имя учётной записи")
    private val KPM_USER = listOf("login", "username", "логин", "имя пользователя")
    private val KPM_PASS = listOf("password", "пароль")
    private val KPM_NOTES = listOf("comment", "comments", "note", "text", "комментарий", "заметка", "текст")
    private val LABEL = Regex("""^\s*([^:\n]{2,40}):\s?(.*)$""")

    fun looksKaspersky(text: String): Boolean {
        val labels = text.lineSequence().take(200).mapNotNull { LABEL.find(it)?.groupValues?.get(1)?.trim()?.lowercase(Locale.ROOT) }.toSet()
        return labels.any { it in KPM_PASS } && labels.any { it in KPM_TITLE || it in KPM_URL } &&
            !text.substringBefore('\n').contains(',')
    }

    fun kaspersky(text: String): List<ImportItem> {
        val out = mutableListOf<ImportItem>()
        var section = ""
        val cur = LinkedHashMap<String, String>()
        var lastKey: String? = null
        fun flush() {
            if (cur.isEmpty()) return
            fun take(keys: List<String>): String { val k = cur.keys.firstOrNull { it.lowercase(Locale.ROOT) in keys } ?: return ""; return cur.remove(k).orEmpty() }
            val title = take(KPM_TITLE); val url = take(KPM_URL); val loginName = take(KPM_LOGIN_NAME)
            val user = take(KPM_USER); val pass = take(KPM_PASS); val notes = take(KPM_NOTES)
            val extra = mutableListOf<Pair<String, String>>()
            if (loginName.isNotEmpty() && loginName != user) extra.add("Имя учётной записи" to loginName)
            cur.filterValues { it.isNotEmpty() }.forEach { (k, v) -> extra.add(k to v) }
            if (title.isNotEmpty() || user.isNotEmpty() || pass.isNotEmpty() || notes.isNotEmpty())
                out.add(ImportItem(title.ifEmpty { Importer.hostOf(url) }.ifEmpty { loginName }.ifEmpty { "Без названия" },
                    user, pass, url, notes.trim(), "", section, extra))
            cur.clear(); lastKey = null
        }
        for (raw in text.lines()) {
            val line = raw.trimEnd()
            if (line.trim().matches(Regex("^-{3,}$"))) { flush(); continue }
            val m = LABEL.find(line)
            when {
                m != null && !line.startsWith(" ") -> {
                    val k = m.groupValues[1].trim()
                    // новая запись без разделителя: повтор метки названия
                    if (cur.keys.any { it.equals(k, true) } && k.lowercase(Locale.ROOT) in KPM_TITLE) flush()
                    cur[k] = m.groupValues[2].trim(); lastKey = k
                }
                line.isBlank() -> {}
                lastKey != null && lastKey!!.lowercase(Locale.ROOT) in KPM_NOTES -> cur[lastKey!!] = cur[lastKey!!] + "\n" + line
                cur.isEmpty() -> section = line.trim() // «Websites», «Applications», «Other Accounts», «Notes»
            }
        }
        flush()
        if (out.isEmpty()) throw ImportException("В файле Kaspersky не нашлось записей")
        return out
    }
}
