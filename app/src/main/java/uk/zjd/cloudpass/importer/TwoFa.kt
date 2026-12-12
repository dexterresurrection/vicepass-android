package uk.zjd.cloudpass.importer

import org.json.JSONArray
import org.json.JSONObject
import uk.zjd.cloudpass.importer.Importer.orNull
import uk.zjd.cloudpass.otp.Tokens
import java.util.Locale
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Приложения кодов 2FA: Aegis (и с паролем), 2FAS (и с паролем), LastPass Authenticator, andOTP, FreeOTP+ и любой текст
 * со ссылками otpauth:// / otpauth-migration:// (Ente Auth, Proton Authenticator, списки ссылок). Запись = код без пароля.
 */
internal object TwoFa {

    /** otpauth-ссылка из частей. type: totp | hotp | steam. */
    fun uri(type: String, issuer: String, account: String, secretB32: String, algo: String = "SHA1",
            digits: Int = 6, period: Int = 30, counter: Long = 0): String? {
        val secret = secretB32.filter { !it.isWhitespace() && it != '-' }.uppercase(Locale.ROOT).trimEnd('=')
        if (secret.isEmpty() || !secret.matches(Regex("^[A-Z2-7]+$"))) return null
        fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")
        val label = when {
            issuer.isNotEmpty() && account.isNotEmpty() -> enc(issuer) + ":" + enc(account)
            else -> enc(issuer.ifEmpty { account }.ifEmpty { "Import" })
        }
        val t = type.lowercase(Locale.ROOT)
        val sb = StringBuilder("otpauth://")
        sb.append(if (t == "hotp") "hotp" else "totp").append('/').append(label).append("?secret=").append(secret)
        if (issuer.isNotEmpty()) sb.append("&issuer=").append(enc(issuer))
        when (t) {
            "steam" -> sb.append("&encoder=steam")
            "hotp" -> sb.append("&algorithm=").append(algo.uppercase(Locale.ROOT)).append("&digits=").append(digits).append("&counter=").append(counter)
            else -> sb.append("&algorithm=").append(algo.uppercase(Locale.ROOT)).append("&digits=").append(digits).append("&period=").append(period)
        }
        return sb.toString()
    }

    private fun token(issuer: String, account: String, otp: String?, folder: String = "", note: String = ""): ImportItem? =
        otp?.let { ImportItem(title = issuer.ifEmpty { account }.ifEmpty { "Код 2FA" }, username = account, otp = it, folder = folder, notes = note) }

    // ── Aegis ──

    fun aegis(text: String, password: CharArray?): List<ImportItem> {
        val root = Importer.json(text)
        val header = root.optJSONObject("header") ?: JSONObject()
        val dbAny = root.opt("db")
        val db: JSONObject = when (dbAny) {
            is JSONObject -> dbAny
            is String -> {
                val slots = header.optJSONArray("slots") ?: throw ImportException("В файле Aegis нет ключей")
                if (password == null) throw ImportNeedsPassword(ImportFormat.AEGIS)
                val master = aegisMasterKey(slots, password) ?: throw ImportWrongPassword()
                val params = header.optJSONObject("params") ?: throw ImportException("В файле Aegis нет параметров шифрования")
                val plain = gcm(master, hex(params.optString("nonce")), b64(dbAny) + hex(params.optString("tag")))
                    ?: throw ImportWrongPassword()
                Importer.json(plain.toString(Charsets.UTF_8))
            }
            else -> throw ImportException("Это не экспорт Aegis")
        }
        val groups = HashMap<String, String>()
        db.optJSONArray("groups")?.let { g -> for (i in 0 until g.length()) g.optJSONObject(i)?.let { groups[it.optString("uuid")] = it.optString("name") } }
        val entries = db.optJSONArray("entries") ?: JSONArray()
        val out = mutableListOf<ImportItem>()
        for (i in 0 until entries.length()) {
            val e = entries.optJSONObject(i) ?: continue
            val info = e.optJSONObject("info") ?: continue
            val type = e.optString("type").lowercase(Locale.ROOT)
            if (type !in setOf("totp", "hotp", "steam")) continue // mOTP, Yandex — KeePass их не считает
            val u = uri(type, e.optString("issuer").orNull(), e.optString("name").orNull(), info.optString("secret"),
                info.optString("algo", "SHA1"), info.optInt("digits", 6), info.optInt("period", 30), info.optLong("counter", 0))
            val folder = e.optJSONArray("groups")?.optString(0)?.let { groups[it] }.orEmpty()
            token(e.optString("issuer").orNull(), e.optString("name").orNull(), u, folder, e.optString("note").orNull())?.let { out.add(it) }
        }
        return out
    }

    private fun aegisMasterKey(slots: JSONArray, password: CharArray): ByteArray? {
        val pw = String(password).toByteArray(Charsets.UTF_8)
        for (i in 0 until slots.length()) {
            val s = slots.optJSONObject(i) ?: continue
            if (s.optInt("type") != 1) continue // 1 — пароль (2 — биометрия, её ключ только на том телефоне)
            val n = s.optInt("n"); val r = s.optInt("r"); val p = s.optInt("p")
            if (n <= 1 || n > (1 shl 20) || r !in 1..32 || p !in 1..16) continue
            val key = Crypto.scrypt(pw, hex(s.optString("salt")), n, r, p, 32)
            val kp = s.optJSONObject("key_params") ?: continue
            gcm(key, hex(kp.optString("nonce")), hex(s.optString("key")) + hex(kp.optString("tag")))?.let { return it }
        }
        return null
    }

    // ── 2FAS (.2fas) ──

    fun twoFas(text: String, password: CharArray?): List<ImportItem> {
        val root = Importer.json(text)
        val groups = HashMap<String, String>()
        root.optJSONArray("groups")?.let { g -> for (i in 0 until g.length()) g.optJSONObject(i)?.let { groups[it.optString("id")] = it.optString("name") } }
        val services: JSONArray = when {
            root.optJSONArray("services")?.length()?.let { it > 0 } == true || !root.has("servicesEncrypted") -> root.optJSONArray("services") ?: JSONArray()
            else -> {
                if (password == null) throw ImportNeedsPassword(ImportFormat.TWOFAS)
                val parts = root.optString("servicesEncrypted").split(":")
                if (parts.size < 3) throw ImportException("Файл 2FAS повреждён")
                val key = Crypto.pbkdf2Sha256(String(password).toByteArray(Charsets.UTF_8), b64(parts[1]), 10000, 32)
                val plain = gcm(key, b64(parts[2]), b64(parts[0])) ?: throw ImportWrongPassword()
                try { JSONArray(plain.toString(Charsets.UTF_8)) } catch (_: Exception) { throw ImportWrongPassword() }
            }
        }
        val out = mutableListOf<ImportItem>()
        for (i in 0 until services.length()) {
            val s = services.optJSONObject(i) ?: continue
            val o = s.optJSONObject("otp") ?: JSONObject()
            val issuer = o.optString("issuer").orNull().ifEmpty { s.optString("name").orNull() }
            val account = o.optString("account").orNull().ifEmpty { o.optString("label").orNull() }
            val type = o.optString("tokenType", "TOTP").lowercase(Locale.ROOT)
            if (type !in setOf("totp", "hotp", "steam")) continue
            val u = uri(type, issuer, account, s.optString("secret"), o.optString("algorithm", "SHA1"), o.optInt("digits", 6),
                o.optInt("period", 30), o.optLong("counter", 0))
            token(issuer, account, u, groups[s.optString("groupId")].orEmpty())?.let { out.add(it) }
        }
        return out
    }

    // ── LastPass Authenticator: Настройки → Перенести аккаунты → Экспорт в файл ──

    fun lastPassAuth(text: String): List<ImportItem> {
        val root = Importer.json(text)
        val folders = HashMap<Int, String>()
        root.optJSONArray("folders")?.let { f -> for (i in 0 until f.length()) f.optJSONObject(i)?.let { folders[it.optInt("id")] = it.optString("name") } }
        val acc = root.optJSONArray("accounts") ?: JSONArray()
        val out = mutableListOf<ImportItem>()
        for (i in 0 until acc.length()) {
            val a = acc.optJSONObject(i) ?: continue
            val issuer = a.optString("issuerName").orNull().ifEmpty { a.optString("originalIssuerName").orNull() }
            val user = a.optString("userName").orNull().ifEmpty { a.optString("originalUserName").orNull() }
            val u = uri("totp", issuer, user, a.optString("secret"), a.optString("algorithm", "SHA1"), a.optInt("digits", 6), a.optInt("timeStep", 30))
            val folder = a.optJSONObject("folderData")?.optInt("folderId", -1)?.let { folders[it] }?.takeIf { it != "Favorites" }.orEmpty()
            token(issuer, user, u, folder)?.let { out.add(it) }
        }
        return out
    }

    // ── andOTP (обычный JSON) ──

    fun andOtp(text: String): List<ImportItem> {
        val arr = try { JSONArray(text.trimStart('﻿')) } catch (_: Exception) { throw ImportException("Файл JSON не читается — он целый?") }
        val out = mutableListOf<ImportItem>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val label = o.optString("label").orNull()
            val issuer = o.optString("issuer").orNull().ifEmpty { label.substringBefore(':', "") }
            val account = if (':' in label) label.substringAfter(':') else label
            val type = o.optString("type", "TOTP").lowercase(Locale.ROOT)
            if (type !in setOf("totp", "hotp", "steam")) continue
            val u = uri(type, issuer, account, o.optString("secret"), o.optString("algorithm", "SHA1"), o.optInt("digits", 6),
                o.optInt("period", 30), o.optLong("counter", 0))
            token(issuer, account, u)?.let { out.add(it) }
        }
        return out
    }

    // ── FreeOTP+ (JSON, секрет — массив байтов) ──

    fun freeOtpPlus(text: String): List<ImportItem> {
        val tokens = Importer.json(text).optJSONArray("tokens") ?: JSONArray()
        val out = mutableListOf<ImportItem>()
        for (i in 0 until tokens.length()) {
            val o = tokens.optJSONObject(i) ?: continue
            val sec = o.optJSONArray("secret") ?: continue
            val bytes = ByteArray(sec.length()) { sec.optInt(it).toByte() }
            val issuer = o.optString("issuerExt").orNull().ifEmpty { o.optString("issuerInt").orNull() }
            val type = o.optString("type", "TOTP").lowercase(Locale.ROOT)
            val u = uri(type, issuer, o.optString("label").orNull(), base32(bytes), o.optString("algo", "SHA1"), o.optInt("digits", 6),
                o.optInt("period", 30), o.optLong("counter", 0))
            token(issuer, o.optString("label").orNull(), u)?.let { out.add(it) }
        }
        return out
    }

    // ── любой текст или JSON со ссылками ──

    fun otpauthText(text: String): List<ImportItem> {
        val t = text.replace("\\/", "/").replace("\\u0026", "&")
        val out = mutableListOf<ImportItem>()
        val seen = HashSet<String>()
        for (m in Importer.OTPAUTH_RE.findAll(t)) {
            val link = m.value.trimEnd('.', ')', ']', '}', '\\')
            if (!seen.add(link)) continue
            if (link.startsWith("otpauth-migration://", ignoreCase = true)) {
                val p = try { Tokens.parse(link) } catch (_: Exception) { continue }
                p.elements.forEach { e ->
                    // своя сборка ссылки: Tokens.uri идёт через android.net.Uri (нет в тестах на JVM)
                    val issuer = if (e.isIssuerPopulated()) e.issuer else ""
                    val account = (if (e.isNamePopulated()) e.name else "").removePrefix("$issuer:").trim()
                    val u = uri(if (e.type == com.kunzisoft.keepass.otp.OtpType.HOTP) "hotp" else "totp", issuer, account,
                        String(e.getBase32Secret()), e.algorithm.name, e.digits, e.period, e.counter)
                    token(issuer, account, u)?.let { out.add(it) }
                }
            } else {
                fun dec(s: String) = try { java.net.URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") } catch (_: Exception) { s }
                val label = dec(link.substringAfter("://").substringAfter('/').substringBefore('?'))
                val issuerParam = Regex("[?&]issuer=([^&]*)").find(link)?.groupValues?.get(1)?.let { dec(it) }.orEmpty()
                val issuer = issuerParam.ifEmpty { label.substringBefore(':', "") }
                val account = if (':' in label) label.substringAfter(':').trim() else if (issuerParam.isEmpty() || label == issuerParam) "" else label
                token(issuer, account, link)?.let { out.add(it) }
            }
        }
        if (out.isEmpty()) throw ImportException("В файле не нашлось кодов 2FA (ссылок otpauth://)")
        return out
    }

    // ── мелочи ──

    private fun gcm(key: ByteArray, nonce: ByteArray, cipherAndTag: ByteArray): ByteArray? = try {
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            doFinal(cipherAndTag)
        }
    } catch (_: AEADBadTagException) { null } catch (_: javax.crypto.BadPaddingException) { null } catch (_: IllegalArgumentException) { null }

    private fun hex(s: String): ByteArray {
        val c = s.trim()
        if (c.length % 2 != 0) throw ImportException("Файл повреждён")
        return ByteArray(c.length / 2) { i -> c.substring(2 * i, 2 * i + 2).toInt(16).toByte() }
    }

    private fun b64(s: String): ByteArray = try { Tokens.b64decode(s.trim()) } catch (_: Exception) { throw ImportException("Файл повреждён") }

    fun base32(b: ByteArray): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        val sb = StringBuilder()
        var buf = 0; var bits = 0
        for (x in b) {
            buf = (buf shl 8) or (x.toInt() and 0xFF); bits += 8
            while (bits >= 5) { sb.append(alphabet[(buf shr (bits - 5)) and 31]); bits -= 5 }
        }
        if (bits > 0) sb.append(alphabet[(buf shl (5 - bits)) and 31])
        return sb.toString()
    }
}

/** scrypt (RFC 7914) и PBKDF2-HMAC-SHA256 — на чистом javax: без библиотек и для любого API Android. */
internal object Crypto {
    fun pbkdf2Sha256(password: ByteArray, salt: ByteArray, iterations: Int, dkLen: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        // HMAC с пустым ключом: SecretKeySpec его не берёт — по RFC 2104 пустой ключ равен 64 нулям
        mac.init(SecretKeySpec(if (password.isEmpty()) ByteArray(64) else password, "HmacSHA256"))
        val out = ByteArray(dkLen)
        var block = 1; var pos = 0
        while (pos < dkLen) {
            mac.update(salt)
            mac.update(byteArrayOf((block ushr 24).toByte(), (block ushr 16).toByte(), (block ushr 8).toByte(), block.toByte()))
            var u = mac.doFinal()
            val t = u.copyOf()
            for (i in 1 until iterations) { u = mac.doFinal(u); for (j in t.indices) t[j] = (t[j].toInt() xor u[j].toInt()).toByte() }
            val n = minOf(t.size, dkLen - pos)
            System.arraycopy(t, 0, out, pos, n)
            pos += n; block++
        }
        return out
    }

    fun scrypt(password: ByteArray, salt: ByteArray, n: Int, r: Int, p: Int, dkLen: Int): ByteArray {
        require(n > 1 && (n and (n - 1)) == 0) { "N" }
        val b = pbkdf2Sha256(password, salt, 1, p * 128 * r)
        val xy = IntArray(64 * r)
        val v = IntArray(32 * r * n)
        for (i in 0 until p) smix(b, i * 128 * r, r, n, v, xy)
        return pbkdf2Sha256(password, b, 1, dkLen)
    }

    private fun smix(b: ByteArray, off: Int, r: Int, n: Int, v: IntArray, xy: IntArray) {
        val words = 32 * r
        val x = IntArray(words)
        for (k in 0 until words) {
            val q = off + 4 * k
            x[k] = (b[q].toInt() and 0xFF) or ((b[q + 1].toInt() and 0xFF) shl 8) or ((b[q + 2].toInt() and 0xFF) shl 16) or ((b[q + 3].toInt() and 0xFF) shl 24)
        }
        for (i in 0 until n) { System.arraycopy(x, 0, v, i * words, words); blockMix(x, r, xy) }
        for (i in 0 until n) {
            val j = x[(2 * r - 1) * 16] and (n - 1)
            for (k in 0 until words) x[k] = x[k] xor v[j * words + k]
            blockMix(x, r, xy)
        }
        for (k in 0 until words) {
            val q = off + 4 * k
            b[q] = x[k].toByte(); b[q + 1] = (x[k] ushr 8).toByte(); b[q + 2] = (x[k] ushr 16).toByte(); b[q + 3] = (x[k] ushr 24).toByte()
        }
    }

    private fun blockMix(b: IntArray, r: Int, y: IntArray) {
        val x = IntArray(16)
        System.arraycopy(b, (2 * r - 1) * 16, x, 0, 16)
        for (i in 0 until 2 * r) {
            for (k in 0 until 16) x[k] = x[k] xor b[i * 16 + k]
            salsa8(x)
            System.arraycopy(x, 0, y, i * 16, 16)
        }
        for (i in 0 until r) System.arraycopy(y, (2 * i) * 16, b, i * 16, 16)
        for (i in 0 until r) System.arraycopy(y, (2 * i + 1) * 16, b, (r + i) * 16, 16)
    }

    private fun salsa8(b: IntArray) {
        val x = b.copyOf()
        fun rot(a: Int, s: Int) = (a shl s) or (a ushr (32 - s))
        repeat(4) {
            x[4] = x[4] xor rot(x[0] + x[12], 7); x[8] = x[8] xor rot(x[4] + x[0], 9)
            x[12] = x[12] xor rot(x[8] + x[4], 13); x[0] = x[0] xor rot(x[12] + x[8], 18)
            x[9] = x[9] xor rot(x[5] + x[1], 7); x[13] = x[13] xor rot(x[9] + x[5], 9)
            x[1] = x[1] xor rot(x[13] + x[9], 13); x[5] = x[5] xor rot(x[1] + x[13], 18)
            x[14] = x[14] xor rot(x[10] + x[6], 7); x[2] = x[2] xor rot(x[14] + x[10], 9)
            x[6] = x[6] xor rot(x[2] + x[14], 13); x[10] = x[10] xor rot(x[6] + x[2], 18)
            x[3] = x[3] xor rot(x[15] + x[11], 7); x[7] = x[7] xor rot(x[3] + x[15], 9)
            x[11] = x[11] xor rot(x[7] + x[3], 13); x[15] = x[15] xor rot(x[11] + x[7], 18)
            x[1] = x[1] xor rot(x[0] + x[3], 7); x[2] = x[2] xor rot(x[1] + x[0], 9)
            x[3] = x[3] xor rot(x[2] + x[1], 13); x[0] = x[0] xor rot(x[3] + x[2], 18)
            x[6] = x[6] xor rot(x[5] + x[4], 7); x[7] = x[7] xor rot(x[6] + x[5], 9)
            x[4] = x[4] xor rot(x[7] + x[6], 13); x[5] = x[5] xor rot(x[4] + x[7], 18)
            x[11] = x[11] xor rot(x[10] + x[9], 7); x[8] = x[8] xor rot(x[11] + x[10], 9)
            x[9] = x[9] xor rot(x[8] + x[11], 13); x[10] = x[10] xor rot(x[9] + x[8], 18)
            x[12] = x[12] xor rot(x[15] + x[14], 7); x[13] = x[13] xor rot(x[12] + x[15], 9)
            x[14] = x[14] xor rot(x[13] + x[12], 13); x[15] = x[15] xor rot(x[14] + x[13], 18)
        }
        for (i in 0 until 16) b[i] += x[i]
    }
}
