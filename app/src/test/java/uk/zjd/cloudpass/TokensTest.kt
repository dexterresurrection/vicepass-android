package uk.zjd.cloudpass

import com.kunzisoft.keepass.database.element.node.NodeIdUUID
import com.kunzisoft.keepass.otp.OtpElement
import com.kunzisoft.keepass.otp.OtpType
import com.kunzisoft.keepass.otp.TokenCalculator
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uk.zjd.cloudpass.home.HomeData
import uk.zjd.cloudpass.home.HomeItem
import uk.zjd.cloudpass.home.SortMode
import uk.zjd.cloudpass.otp.Tokens
import uk.zjd.cloudpass.remote.Remotes
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import java.util.UUID

class TokensTest {

    private fun varint(o: ByteArrayOutputStream, v: Long) {
        var x = v
        while (x and 0x7fL.inv() != 0L) { o.write(((x and 0x7f) or 0x80).toInt()); x = x ushr 7 }
        o.write(x.toInt())
    }

    private fun field(o: ByteArrayOutputStream, n: Int, b: ByteArray) { varint(o, ((n shl 3) or 2).toLong()); varint(o, b.size.toLong()); o.write(b) }
    private fun num(o: ByteArrayOutputStream, n: Int, v: Long) { varint(o, (n shl 3).toLong()); varint(o, v) }

    /** Перенос из Google Authenticator: payload собран вручную по схеме MigrationPayload (как его пишет Authenticator). */
    @Test fun googleAuthenticatorExport() {
        val p1 = ByteArrayOutputStream().also {
            field(it, 1, "Hello!".toByteArray()); field(it, 2, "Example:alice@example.com".toByteArray()); field(it, 3, "Example".toByteArray())
            num(it, 4, 1); num(it, 5, 1); num(it, 6, 2)
        }.toByteArray()
        val p2 = ByteArrayOutputStream().also {
            field(it, 1, byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10)); field(it, 2, "bob".toByteArray())
            num(it, 4, 2); num(it, 5, 2); num(it, 6, 1); num(it, 7, 42)
        }.toByteArray()
        val md5 = ByteArrayOutputStream().also { field(it, 1, byteArrayOf(9, 9)); field(it, 2, "old".toByteArray()); num(it, 4, 4) }.toByteArray()
        val payload = ByteArrayOutputStream().also {
            field(it, 1, p1); field(it, 1, p2); field(it, 1, md5); num(it, 2, 1); num(it, 3, 1); num(it, 4, 0); num(it, 5, 77)
        }.toByteArray()
        val uri = "otpauth-migration://offline?data=" + URLEncoder.encode(Tokens.b64encode(payload), "UTF-8")
        val r = Tokens.parse(uri)
        assertEquals(2, r.elements.size)
        assertEquals("MD5 пропускается", 1, r.skipped)
        val a = r.elements[0]
        assertEquals("Example", a.issuer)
        assertEquals("alice@example.com", a.name)
        assertArrayEquals("Hello!".toByteArray(), a.secret)
        assertEquals(OtpType.TOTP, a.type)
        assertEquals(6, a.digits)
        assertEquals(30, a.period)
        val b = r.elements[1]
        assertEquals(OtpType.HOTP, b.type)
        assertEquals(42L, b.counter)
        assertEquals(8, b.digits)
        assertEquals(TokenCalculator.HashAlgorithm.SHA256, b.algorithm)
    }

    /** Экспорт в Google Authenticator и обратно — то же самое; больше 10 — несколько QR. */
    @Test fun migrationRoundTrip() {
        val list = (1..23).map { i ->
            OtpElement().apply {
                type = if (i % 5 == 0) OtpType.HOTP else OtpType.TOTP
                otpModel.secret = ByteArray(20) { (it * i).toByte() }
                issuer = "Service$i"
                name = "user$i@example.com"
                algorithm = if (i % 3 == 0) TokenCalculator.HashAlgorithm.SHA512 else TokenCalculator.HashAlgorithm.SHA1
                otpModel.digits = if (i % 2 == 0) 8 else 6
                if (type == OtpType.HOTP) otpModel.counter = i.toLong()
            }
        }
        val uris = Tokens.migrationUris(list)
        assertEquals(3, uris.size)
        val back = uris.flatMap { Tokens.parse(it).elements }
        assertEquals(23, back.size)
        list.zip(back).forEach { (x, y) ->
            assertEquals(x.issuer, y.issuer)
            assertEquals(x.name, y.name)
            assertArrayEquals(x.secret, y.secret)
            assertEquals(x.type, y.type)
            assertEquals(x.algorithm, y.algorithm)
            assertEquals(x.digits, y.digits)
            if (x.type == OtpType.HOTP) assertEquals(x.counter, y.counter)
        }
    }

    @Test fun manualKey() {
        val e = Tokens.manual("GitHub", "me", "jbsw y3dp ehpk 3pxp")
        assertNotNull(e)
        assertArrayEquals("Hello!Þ­¾ï".toByteArray(Charsets.ISO_8859_1), e!!.secret)
        assertNull("не Base32", Tokens.manual("X", "y", "not a key 1!"))
        assertNull("пусто", Tokens.manual("X", "y", "  "))
    }

    @Test fun notOtp() {
        assertTrue(Tokens.parse("https://example.com").elements.isEmpty())
        assertTrue(Tokens.parse("otpauth-migration://offline?data=%%%").elements.isEmpty())
    }

    @Test fun base64() {
        for (n in 0..40) {
            val b = ByteArray(n) { (it * 37 + n).toByte() }
            assertArrayEquals(b, Tokens.b64decode(Tokens.b64encode(b)))
        }
        assertArrayEquals("any carnal pleas".toByteArray(), Tokens.b64decode("YW55IGNhcm5hbCBwbGVhcw"))
    }

    private fun item(title: String, modified: Long, id: UUID = UUID.randomUUID()) =
        HomeItem(id, NodeIdUUID(id), title, "", "", null, true, modified)

    /** Ручной порядок: сначала перечисленные, остальные — по названию; названия без учёта регистра. */
    @Test fun order() {
        val a = item("beta", 3)
        val b = item("Alpha", 1)
        val c = item("gamma", 2)
        val d = item("delta", 5)
        val all = listOf(a, b, c, d)
        val manual = listOf(c.uuid.toString(), a.uuid.toString(), UUID.randomUUID().toString())
        assertEquals(listOf(c, a, b, d), HomeData.sorted(all, SortMode.MANUAL, manual))
        assertEquals(listOf(b, a, d, c), HomeData.sorted(all, SortMode.NAME, manual))
        assertEquals(listOf(d, a, c, b), HomeData.sorted(all, SortMode.RECENT, manual))
    }

    /** Версия облака из метки — FNV-1a 64 (как в программе для Windows), без знака, не ноль. */
    @Test fun versionOfTag() {
        assertEquals(0x4bf29ce484222325L, Remotes.versionOf(""))
        assertEquals(0x2f63dc4c8601ec8cL, Remotes.versionOf("a"))
        assertTrue(Remotes.versionOf("\"etag-1\"") != Remotes.versionOf("\"etag-2\""))
    }
}
