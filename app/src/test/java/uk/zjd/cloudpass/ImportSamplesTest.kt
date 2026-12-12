package uk.zjd.cloudpass

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import uk.zjd.cloudpass.importer.Crypto
import uk.zjd.cloudpass.importer.ImportException
import uk.zjd.cloudpass.importer.ImportItem
import uk.zjd.cloudpass.importer.ImportNeedsPassword
import uk.zjd.cloudpass.importer.ImportWrongPassword
import uk.zjd.cloudpass.importer.Importer

/**
 * Импорт на синтетических файлах экспорта каждого источника (tools/make_import_samples.py — данные выдуманы).
 * Что должно найтись в каждом файле — import-samples/MANIFEST.json (по нему же проверяется Windows).
 */
class ImportSamplesTest {
    private fun bytes(name: String): ByteArray =
        javaClass.classLoader!!.getResourceAsStream("import-samples/$name")?.use { it.readBytes() } ?: error("нет образца $name")

    private val manifest by lazy { JSONObject(String(bytes("MANIFEST.json"), Charsets.UTF_8)) }

    @Test fun everySample() {
        val failures = mutableListOf<String>()
        var checked = 0
        for (name in manifest.keys()) {
            try { checkSample(name, manifest.getJSONObject(name)); checked++ } catch (e: Throwable) {
                failures += "$name (${manifest.getJSONObject(name).optString("source")}): ${e.message}"
            }
        }
        if (failures.isNotEmpty()) fail("не прошли ${failures.size} из ${manifest.length()}:\n" + failures.joinToString("\n"))
        assertTrue("образцов мало: $checked", checked >= 30)
    }

    private fun checkSample(name: String, m: JSONObject) {
        val data = bytes(name)
        if (m.optBoolean("error")) {
            try { Importer.parse(name, data); throw AssertionError("ждали ошибку") } catch (_: ImportException) {}
            return
        }
        val pw = m.optString("password").takeIf { it.isNotEmpty() }?.toCharArray()
        if (pw != null) {
            try { Importer.parse(name, data); throw AssertionError("без пароля должен спросить пароль") } catch (_: ImportNeedsPassword) {}
            try { Importer.parse(name, data, "wrong".toCharArray()); throw AssertionError("неверный пароль принят") } catch (_: ImportWrongPassword) {}
        }
        val items = Importer.parse(name, data, pw)
        val s = Importer.summarize(items)
        assertEquals("записей", m.getInt("count"), s.total)
        assertEquals("паролей", m.optInt("passwords"), s.passwords)
        assertEquals("кодов", m.optInt("codes"), s.codes)
        assertEquals("ключей доступа", m.optInt("passkeys"), s.passkeys)
        m.optJSONObject("check")?.let { check(items[0], it) }
        m.optJSONObject("check2")?.let { check(items[1], it) }
        // коды 2FA — ссылкой otpauth:// или голым секретом, который станет ссылкой
        items.filter { it.otp.isNotEmpty() }.forEach { assertNotNull("код 2FA не превращается в ссылку: ${it.title}", Importer.otpUri(it.otp, it.title, it.username)) }
    }

    private fun check(it: ImportItem, c: JSONObject) {
        for (k in c.keys()) when (k) {
            "title" -> assertEquals(k, c.getString(k), it.title)
            "username" -> assertEquals(k, c.getString(k), it.username)
            "password" -> assertEquals(k, c.getString(k), it.password)
            "notes" -> assertEquals(k, c.getString(k), it.notes)
            "folder" -> assertEquals(k, c.getString(k), it.folder)
            "url" -> assertEquals(k, c.getString(k), it.url)
            "otp_prefix" -> assertTrue("otp: ${it.otp.take(20)}", it.otp.startsWith(c.getString(k)))
            "otp_contains" -> assertTrue("otp", it.otp.contains(c.getString(k)))
            "extra" -> { val a = c.getJSONArray(k); assertTrue("доп. поле ${a.getString(0)}", it.extra.contains(a.getString(0) to a.getString(1))) }
            "extra_count" -> assertEquals("доп. полей: ${it.extra.map { e -> e.first }}", c.getInt(k), it.extra.size)
            "passkey_rp" -> {
                val pk = it.passkey ?: throw AssertionError("нет ключа доступа")
                assertEquals(c.getString(k), pk.rpId)
                assertTrue(pk.privateKeyPem.startsWith("-----BEGIN PRIVATE KEY-----\n"))
                assertTrue(pk.credentialId.isNotEmpty() && pk.userHandle.isNotEmpty())
            }
            else -> throw AssertionError("неизвестная проверка $k")
        }
    }

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    @Test fun scryptRfc7914() {
        assertEquals("77d6576238657b203b19ca42c18a0497f16b4844e3074ae8dfdffa3fede21442fcd0069ded0948f8326a753a0fc81f17e8d3e0fb2e0d3628cf35e20c38d18906",
            Crypto.scrypt(ByteArray(0), ByteArray(0), 16, 1, 1, 64).joinToString("") { "%02x".format(it) })
        assertEquals("fdbabe1c9d3472007856e7190d01e9fe7c6ad7cbc8237830e77376634b3731622eaf30d92e22a3886ff109279d9830dac727afb94a83ee6d8360cbdfa2cc0640",
            Crypto.scrypt("password".toByteArray(), "NaCl".toByteArray(), 1024, 8, 16, 64).joinToString("") { "%02x".format(it) })
    }

    @Test fun pbkdf2Sha256() {
        // RFC 7914 §11: PBKDF2-HMAC-SHA256 P="passwd", S="salt", c=1, dkLen=64
        assertEquals("55ac046e56e3089fec1691c22544b605f94185216dde0465e68b9d57c20dacbc49ca9cccf179b645991664b39d77ef317c71b845b1e30bd509112041d3a19783",
            Crypto.pbkdf2Sha256("passwd".toByteArray(), "salt".toByteArray(), 1, 64).joinToString("") { "%02x".format(it) })
        assertEquals(hex("ae4d0c95af6b46d32d0adff928f06dd02a303f8ef3c251dfd6e2d85a95474c43").toList(),
            Crypto.pbkdf2Sha256("password".toByteArray(), "salt".toByteArray(), 2, 32).toList())
    }
}
