package uk.zjd.cloudpass.otp

import com.kunzisoft.keepass.database.element.Field
import com.kunzisoft.keepass.database.element.security.ProtectedString
import com.kunzisoft.keepass.model.EntryInfo
import com.kunzisoft.keepass.otp.OtpElement
import com.kunzisoft.keepass.otp.OtpEntryFields
import com.kunzisoft.keepass.otp.OtpTokenType
import com.kunzisoft.keepass.otp.OtpType
import com.kunzisoft.keepass.otp.TokenCalculator
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.SecureRandom

/**
 * Коды 2FA «как в Google Authenticator» (docs/SIMPLE-MODE.md): ссылки otpauth://, перенос из Google Authenticator
 * (otpauth-migration://offline?data=… — protobuf MigrationPayload) и обратно, ключ вручную.
 * Запись-токен — обычная запись KeePass с полем `otp` (как у KeePassXC), её читают и KeePassXC, и программа для Windows.
 */
object Tokens {
    /** поле записи с кодом 2FA (как у KeePassXC; в KeePassDX константа закрыта) */
    const val OTP_FIELD = "otp"


    class Parsed(val elements: List<OtpElement>, val skipped: Int)

    /** Текст из QR-кода, ссылки или буфера: otpauth://, otpauth-migration://. Пусто — не код 2FA. */
    fun parse(text: String): Parsed {
        val t = text.trim()
        return when {
            t.startsWith("otpauth-migration://", ignoreCase = true) -> parseMigration(t)
            t.startsWith("otpauth://", ignoreCase = true) ->
                OtpEntryFields.parseOTPUri(t)?.takeIf { it.secret != null }?.let { Parsed(listOf(it), 0) } ?: Parsed(emptyList(), 1)
            else -> Parsed(emptyList(), 0)
        }
    }

    /** Ключ вручную (Base32, пробелы и дефисы можно). null — ключ не Base32. */
    fun manual(issuer: String, account: String, secret: String, hotp: Boolean = false,
               algorithm: TokenCalculator.HashAlgorithm = TokenCalculator.OTP_DEFAULT_ALGORITHM,
               digits: Int = TokenCalculator.OTP_DEFAULT_DIGITS, period: Int = TokenCalculator.TOTP_DEFAULT_PERIOD): OtpElement? {
        val clean = secret.filter { !it.isWhitespace() && it != '-' }.uppercase()
        if (clean.isEmpty()) return null
        val e = OtpElement()
        e.type = if (hotp) OtpType.HOTP else OtpType.TOTP
        try { e.setBase32Secret(clean.toCharArray()) } catch (_: IllegalArgumentException) { return null }
        e.issuer = issuer.trim()
        e.name = account.trim()
        e.algorithm = algorithm
        try {
            e.digits = digits
            if (!hotp) e.period = period
        } catch (_: NumberFormatException) { return null }
        return e
    }

    /** Ссылка otpauth:// для поля `otp`. */
    fun uri(e: OtpElement): String = OtpEntryFields.buildOtpField(e, null, null).protectedValue.toString()

    /** Название записи-токена: эмитент, иначе аккаунт. */
    fun titleOf(e: OtpElement): String = when {
        e.isIssuerPopulated() -> e.issuer
        e.isNamePopulated() -> e.name
        else -> "2FA"
    }

    /** Новая запись-токен (пароль пустой, группа — корень; кладёт вызывающий). */
    fun newEntry(e: OtpElement): EntryInfo = EntryInfo().apply {
        title = titleOf(e)
        username = if (e.isNamePopulated()) e.name else ""
        customFields.add(Field(OTP_FIELD, ProtectedString(true, uri(e))))
    }

    /** Добавить код к существующей записи (raw-копия записи). */
    fun attach(info: EntryInfo, e: OtpElement) {
        info.otpModel = null // иначе при сохранении KeePassDX добавит второе поле otp из старой модели (старый счётчик HOTP)
        info.customFields.removeAll { it.name == OTP_FIELD }
        info.customFields.add(Field(OTP_FIELD, ProtectedString(true, uri(e))))
    }

    // ── Google Authenticator: перенос ──

    private const val ALG_SHA1 = 1
    private const val ALG_SHA256 = 2
    private const val ALG_SHA512 = 3
    private const val ALG_MD5 = 4

    fun parseMigration(uri: String): Parsed {
        val q = uri.substringAfter('?', "")
        val data = q.split('&').firstOrNull { it.startsWith("data=") }?.substringAfter("data=") ?: return Parsed(emptyList(), 1)
        val raw = try { b64decode(URLDecoder.decode(data, "UTF-8")) } catch (_: Exception) { return Parsed(emptyList(), 1) }
        val out = mutableListOf<OtpElement>()
        var skipped = 0
        try {
            val p = Pb(raw)
            while (!p.eof()) {
                val tag = p.varint().toInt()
                if (tag ushr 3 == 1 && tag and 7 == 2) {
                    val e = otpParameters(p.bytes())
                    if (e != null) out += e else skipped++
                } else p.skip(tag and 7)
            }
        } catch (_: Exception) {
            return Parsed(out, skipped + 1)
        }
        return Parsed(out, skipped)
    }

    private fun otpParameters(b: ByteArray): OtpElement? {
        var secret: ByteArray? = null
        var name = ""
        var issuer = ""
        var alg = 0
        var digits = 0
        var type = 0
        var counter = 0L
        val p = Pb(b)
        while (!p.eof()) {
            val tag = p.varint().toInt()
            when (tag ushr 3) {
                1 -> secret = p.bytes()
                2 -> name = String(p.bytes(), Charsets.UTF_8)
                3 -> issuer = String(p.bytes(), Charsets.UTF_8)
                4 -> alg = p.varint().toInt()
                5 -> digits = p.varint().toInt()
                6 -> type = p.varint().toInt()
                7 -> counter = p.varint()
                else -> p.skip(tag and 7)
            }
        }
        if (secret == null || secret.isEmpty() || alg == ALG_MD5) return null
        val e = OtpElement()
        e.type = if (type == 1) OtpType.HOTP else OtpType.TOTP
        e.otpModel.secret = secret
        e.algorithm = when (alg) {
            ALG_SHA256 -> TokenCalculator.HashAlgorithm.SHA256
            ALG_SHA512 -> TokenCalculator.HashAlgorithm.SHA512
            else -> TokenCalculator.HashAlgorithm.SHA1
        }
        e.otpModel.digits = if (digits == 2) 8 else 6
        if (type == 1) e.otpModel.counter = counter
        // «Эмитент:аккаунт» в имени — как в ссылках otpauth
        val n = if (issuer.isNotEmpty() && name.startsWith("$issuer:")) name.substring(issuer.length + 1).trim() else name
        e.issuer = issuer
        e.name = n
        return e
    }

    /** QR переноса для Google Authenticator: не больше [perCode] аккаунтов на код (как делает сам Authenticator). */
    fun migrationUris(list: List<OtpElement>, perCode: Int = 10): List<String> {
        val usable = list.filter { it.secret != null && it.tokenType != OtpTokenType.STEAM }
        if (usable.isEmpty()) return emptyList()
        val batches = usable.chunked(perCode)
        val batchId = SecureRandom().nextInt() and 0x7fffffff
        return batches.mapIndexed { i, chunk ->
            val w = PbWriter()
            chunk.forEach { e ->
                val o = PbWriter()
                o.bytes(1, e.secret!!)
                o.bytes(2, (if (e.isIssuerPopulated() && e.isNamePopulated()) "${e.issuer}:${e.name}" else e.name).toByteArray())
                if (e.isIssuerPopulated()) o.bytes(3, e.issuer.toByteArray())
                o.varint(4, when (e.algorithm) {
                    TokenCalculator.HashAlgorithm.SHA256 -> ALG_SHA256.toLong()
                    TokenCalculator.HashAlgorithm.SHA512 -> ALG_SHA512.toLong()
                    else -> ALG_SHA1.toLong()
                })
                o.varint(5, if (e.digits == 8) 2 else 1)
                o.varint(6, if (e.type == OtpType.HOTP) 1 else 2)
                if (e.type == OtpType.HOTP) o.varint(7, e.counter)
                w.bytes(1, o.toByteArray())
            }
            w.varint(2, 1)
            w.varint(3, batches.size.toLong())
            w.varint(4, i.toLong())
            w.varint(5, batchId.toLong())
            "otpauth-migration://offline?data=" + URLEncoder.encode(b64encode(w.toByteArray()), "UTF-8")
        }
    }

    // ── мелочи без android.* (проверяются на JVM) ──

    private class Pb(val b: ByteArray) {
        var p = 0
        fun eof() = p >= b.size
        fun varint(): Long {
            var r = 0L
            var s = 0
            while (true) {
                require(p < b.size)
                val x = b[p++].toInt() and 0xff
                r = r or ((x and 0x7f).toLong() shl s)
                if (x and 0x80 == 0) return r
                s += 7
                require(s < 64)
            }
        }
        fun bytes(): ByteArray {
            val n = varint().toInt()
            require(n >= 0 && p + n <= b.size)
            return b.copyOfRange(p, p + n).also { p += n }
        }
        fun skip(wireType: Int) {
            when (wireType) {
                0 -> varint()
                1 -> p += 8
                2 -> bytes()
                5 -> p += 4
                else -> throw IllegalArgumentException("wire type $wireType")
            }
            require(p <= b.size)
        }
    }

    private class PbWriter {
        private val out = java.io.ByteArrayOutputStream()
        private fun raw(v: Long) {
            var x = v
            while (true) {
                if (x and 0x7fL.inv() == 0L) { out.write(x.toInt()); return }
                out.write(((x and 0x7f) or 0x80).toInt())
                x = x ushr 7
            }
        }
        fun varint(field: Int, v: Long) { raw((field shl 3).toLong()); raw(v) }
        fun bytes(field: Int, v: ByteArray) { raw(((field shl 3) or 2).toLong()); raw(v.size.toLong()); out.write(v) }
        fun toByteArray(): ByteArray = out.toByteArray()
    }

    private const val B64 = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    fun b64encode(b: ByteArray): String {
        val sb = StringBuilder()
        var i = 0
        while (i < b.size) {
            val n = minOf(3, b.size - i)
            var v = 0
            for (k in 0 until 3) v = (v shl 8) or (if (k < n) b[i + k].toInt() and 0xff else 0)
            for (k in 0 until 4) sb.append(if (k <= n) B64[(v ushr (18 - 6 * k)) and 63] else '=')
            i += 3
        }
        return sb.toString()
    }

    fun b64decode(s: String): ByteArray {
        val clean = s.trim().replace('-', '+').replace('_', '/').filter { it != '=' && !it.isWhitespace() }
        val out = java.io.ByteArrayOutputStream()
        var buf = 0
        var bits = 0
        for (c in clean) {
            val v = B64.indexOf(c)
            require(v >= 0) { "не base64" }
            buf = (buf shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.write((buf ushr bits) and 0xff)
            }
        }
        return out.toByteArray()
    }
}
