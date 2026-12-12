package uk.zjd.cloudpass.importer

import org.json.JSONArray
import org.json.JSONObject
import uk.zjd.cloudpass.importer.Importer.orNull
import uk.zjd.cloudpass.otp.Tokens
import java.util.Locale

/**
 * FIDO Credential Exchange Format (CXF 1.0): то, что отдаёт другой менеджер при прямом переносе (Android 14+,
 * ProviderEventsManager.importCredentials → ImportCredentialsResponse.responseJson), и файл в этом формате.
 * Берём: basic-auth (логин, пароль), totp, note, passkey (ключ доступа — в поля KeePassXC), custom-fields, адреса из scope.
 * Остальное (карты, адреса, документы, Wi-Fi, SSH) — доп. полями, если там простые значения.
 */
internal object Cxf {

    fun parse(text: String): List<ImportItem> {
        var root = Importer.json(text)
        // обёртка CXP: {"version":…, "exporter":…, "payload": base64url(CXF)} без шифрования
        root.optString("payload").orNull().takeIf { it.isNotEmpty() && !root.has("accounts") }?.let { p ->
            if (root.has("hpkeParameters") && root.optJSONObject("hpkeParameters")?.optString("mode").orNull().let { it.isNotEmpty() && it != "base" && it != "none" })
                throw ImportException("Данные пришли зашифрованными — этот способ переноса пока не поддержан")
            root = try { Importer.json(Tokens.b64decode(p).toString(Charsets.UTF_8)) } catch (_: Exception) {
                throw ImportException("Ответ другого менеджера не читается")
            }
        }
        val accounts = root.optJSONArray("accounts") ?: throw ImportException("В ответе нет учётных записей (accounts)")
        val out = mutableListOf<ImportItem>()
        for (a in 0 until accounts.length()) {
            val acc = accounts.optJSONObject(a) ?: continue
            val collections = HashMap<String, String>()
            fun walk(arr: JSONArray?, prefix: String) {
                for (i in 0 until (arr?.length() ?: 0)) {
                    val c = arr!!.optJSONObject(i) ?: continue
                    val name = c.optString("title").orNull()
                    val path = if (prefix.isEmpty()) name else "$prefix/$name"
                    c.optJSONArray("items")?.let { refs -> for (j in 0 until refs.length()) {
                        val id = refs.optJSONObject(j)?.optString("item").orNull().ifEmpty { refs.optString(j) }
                        if (id.isNotEmpty()) collections.putIfAbsent(id, path)
                    } }
                    walk(c.optJSONArray("subCollections"), path)
                }
            }
            walk(acc.optJSONArray("collections"), "")
            val items = acc.optJSONArray("items") ?: continue
            for (i in 0 until items.length()) item(items.optJSONObject(i) ?: continue, collections, out)
        }
        return out
    }

    private fun value(o: Any?): String = when (o) {
        null -> ""
        is JSONObject -> o.optString("value").orNull()
        is String -> o
        else -> o.toString()
    }

    private fun item(it: JSONObject, collections: Map<String, String>, out: MutableList<ImportItem>) {
        val title = it.optString("title").orNull()
        val scope = it.optJSONObject("scope")
        val urls = mutableListOf<String>()
        scope?.optJSONArray("urls")?.let { u -> for (j in 0 until u.length()) u.optString(j).orNull().takeIf { s -> s.isNotEmpty() }?.let { s -> urls.add(s) } }
        scope?.optJSONArray("androidApps")?.let { u -> for (j in 0 until u.length()) u.optJSONObject(j)?.optString("bundleId").orNull().takeIf { s -> s.isNotEmpty() }?.let { s -> urls.add("androidapp://$s") } }
        val folder = collections[it.optString("id")].orEmpty()
        var user = ""; var pass = ""; var otp = ""
        val notes = StringBuilder()
        val extra = mutableListOf<Pair<String, String>>()
        val passkeys = mutableListOf<ImportPasskey>()
        val creds = it.optJSONArray("credentials") ?: JSONArray()
        for (j in 0 until creds.length()) {
            val c = creds.optJSONObject(j) ?: continue
            when (c.optString("type").lowercase(Locale.ROOT)) {
                "basic-auth" -> {
                    val u = value(c.opt("username")); val p = value(c.opt("password"))
                    if (user.isEmpty() && pass.isEmpty()) { user = u; pass = p }
                    else { if (u.isNotEmpty()) extra.add("Логин ${j + 1}" to u); if (p.isNotEmpty()) extra.add("Пароль ${j + 1}" to p) }
                    c.optJSONArray("urls")?.let { u2 -> for (k in 0 until u2.length()) u2.optString(k).orNull().takeIf { s -> s.isNotEmpty() && s !in urls }?.let { s -> urls.add(s) } }
                }
                "totp" -> {
                    val u = TwoFa.uri("totp", c.optString("issuer").orNull().ifEmpty { title }, value(c.opt("username")).ifEmpty { user },
                        c.optString("secret"), c.optString("algorithm", "sha1").let { a -> if (a.equals("unknown", true)) "SHA1" else a },
                        c.optInt("digits", 6), c.optInt("period", 30))
                    if (u != null) { if (otp.isEmpty()) otp = u else extra.add("otp ${j + 1}" to u) }
                }
                "note" -> value(c.opt("content")).takeIf { s -> s.isNotEmpty() }?.let { s -> if (notes.isNotEmpty()) notes.append("\n\n"); notes.append(s) }
                "passkey" -> {
                    val key = c.optString("key").orNull()
                    val credId = c.optString("credentialId").orNull()
                    if (key.isNotEmpty() && credId.isNotEmpty()) passkeys.add(ImportPasskey(
                        rpId = c.optString("rpId").orNull(),
                        credentialId = credId.trimEnd('='),
                        userHandle = c.optString("userHandle").orNull().trimEnd('='),
                        username = c.optString("username").orNull().ifEmpty { c.optString("userDisplayName").orNull() },
                        privateKeyPem = pem(key),
                    ))
                }
                "custom-fields" -> c.optJSONArray("fields")?.let { f -> for (k in 0 until f.length()) f.optJSONObject(k)?.let { x ->
                    val v = x.optString("value").orNull()
                    if (v.isNotEmpty()) extra.add(x.optString("label").orNull().ifEmpty { c.optString("label").orNull() }.ifEmpty { "Поле" } to v)
                } }
                else -> {
                    // карта, адрес, документ, Wi-Fi, ключ API… — простые поля как есть
                    val kind = c.optString("type")
                    c.keys().forEach { k ->
                        if (k == "type" || k == "id") return@forEach
                        val v = value(c.opt(k))
                        if (v.isNotEmpty() && v != "{}" && v != "[]") extra.add("$kind: $k" to v)
                    }
                }
            }
        }
        urls.drop(1).forEachIndexed { k, u -> extra.add("URL ${k + 2}" to u) }
        val base = ImportItem(
            title = title.ifEmpty { urls.firstOrNull()?.let { Importer.hostOf(it) }.orEmpty() }.ifEmpty { user }.ifEmpty { "Без названия" },
            username = user, password = pass, url = urls.firstOrNull().orEmpty(), notes = notes.toString(), otp = otp, folder = folder,
            extra = extra, passkey = passkeys.firstOrNull(),
        )
        if (base.password.isNotEmpty() || base.otp.isNotEmpty() || base.notes.isNotEmpty() || base.passkey != null || base.extra.isNotEmpty() || base.username.isNotEmpty())
            out.add(base)
        // второй и следующие ключи доступа одной записи — отдельными записями (в KeePass один ключ на запись)
        passkeys.drop(1).forEach { pk -> out.add(ImportItem(title = base.title, username = pk.username, url = "https://${pk.rpId}", folder = folder, passkey = pk)) }
    }

    /** PKCS#8 в base64url → PEM, как его хранит KeePassXC / KeePassDX. */
    fun pem(b64url: String): String {
        val std = Tokens.b64encode(Tokens.b64decode(b64url))
        return "-----BEGIN PRIVATE KEY-----\n" + std.chunked(64).joinToString("\n") + "\n-----END PRIVATE KEY-----"
    }
}
