package uk.zjd.signin

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Bundle
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Что единому входу нужно от приложения, у которого уже есть аккаунт. Вызывается не на UI-потоке. */
interface SignInHost {
    /** Вход в аккаунт сервиса есть и ещё действует (насколько известно без сети). */
    val signedIn: Boolean

    /**
     * В каком сервисе вход у этого приложения сейчас: [SignIn.CLOUD] или [SignIn.VICE]; другое значение — приложение
     * молчит. Где бывает аккаунт Vice, переопределить обязательно: он не должен отвечать за cabinet.zjd.uk.
     */
    val origin: String get() = SignIn.CLOUD

    /** Как назвать аккаунт человеку: имя из кабинета. */
    val accountName: String? get() = null

    /** Где ключи этого приложения: unified | anonymous | phrase; null — у приложения своих ключей нет. */
    val accountKind: String? get() = null

    /** POST /cabinet/auth/device/approve {user_code} со своим access-токеном; ошибка — исключение с понятным текстом. */
    fun approve(userCode: String)

    /** Ключ элемента [app] объединённого аккаунта (K_app), если K есть на этом устройстве; иначе null. */
    fun appKey(app: String): ByteArray? = null

    /** Тема диалога согласия; 0 — системная. */
    val dialogTheme: Int get() = 0
}

/**
 * Единый вход (docs/SHARED_SIGNIN.md): приложение без входа находит на устройстве наше приложение с аккаунтом, берёт у
 * кабинета код входа и просит то приложение подтвердить код. Токены между приложениями не ходят: у нового приложения
 * появляется собственный сеанс, его можно завершить отдельно.
 */
object SignIn {
    const val ACTION = "uk.zjd.signin.APPROVE"
    const val EXTRA_CODE = "code"
    const val EXTRA_PUB = "pub"
    const val EXTRA_BOX = "box"
    const val EXTRA_ERROR = "error"
    const val EXTRA_NO_ACCOUNT = "no_account"
    const val EXTRA_ORIGIN = "origin"

    /** Аккаунты сервиса: вход в одном ничего не значит в другом. Адрес только сверяется со списком, обращаются к нему сами. */
    const val CLOUD = "https://cabinet.zjd.uk"
    const val VICE = "https://vice.zjd.uk"
    private val ACCOUNTS = mapOf(CLOUD to "cloud", "https://cabinet.0nn.us" to "cloud", VICE to "vice")

    /** Чей это адрес; null — неизвестный: он не совпадает ни с чем, даже сам с собой. */
    internal fun account(origin: String?): String? = ACCOUNTS[origin]

    /** То же для поля, пришедшего от другого приложения: нет поля — оно старше этого модуля, такие бывают только на CLOUD. */
    private fun wireAccount(origin: String?) = account(origin?.ifEmpty { null } ?: CLOUD)

    /** Просят вход в том же сервисе, в котором он у этого приложения. */
    internal fun sameAccount(host: SignInHost, asked: String?): Boolean {
        val mine = account(runCatching { host.origin }.getOrNull()) ?: return false
        return mine == wireAccount(asked)
    }
    internal const val AAD = "cloud-signin/v1"
    internal val CODE = Regex("[A-Za-z0-9-]{8,16}")

    /** Наше приложение на этом устройстве, у которого есть вход. */
    class Donor(val pkg: String, val label: String, val icon: Drawable?, val accountName: String?, val kind: String?, val origin: String = CLOUD)

    // ---------- приложение, которому нужен вход ----------

    /**
     * Кто может поделиться входом в сервис [origin] ([CLOUD] или [VICE]), сначала тот, у кого есть ключи объединённого
     * аккаунта. Не на UI-потоке.
     */
    @JvmOverloads fun donors(ctx: Context, origin: String = CLOUD): List<Donor> {
        val want = account(origin) ?: return emptyList()
        val pm = ctx.packageManager
        return OurApps.ALL.filter { it.pkg != ctx.packageName }.mapNotNull { app ->
            runCatching {
                // подпись сверяется до первого обращения: подставное приложение не узнает, что его спрашивали
                OurApps.verify(ctx, app.pkg) ?: return@mapNotNull null
                val b = state(ctx, app.pkg, origin) ?: return@mapNotNull null
                if (!b.getBoolean("signed_in")) return@mapNotNull null
                // прежнее приложение поля не знает и отвечает за CLOUD, о чём бы ни спросили
                if (wireAccount(b.getString(EXTRA_ORIGIN)) != want) return@mapNotNull null
                Donor(app.pkg, OurApps.label(ctx, app.pkg), runCatching { pm.getApplicationIcon(app.pkg) }.getOrNull(),
                    b.getString("name")?.takeIf { it.isNotBlank() }?.take(60), b.getString("kind"), origin)
            }.getOrNull()
        }.sortedByDescending { if (it.kind == "unified" || it.kind == "phrase") 1 else 0 }
    }

    private fun state(ctx: Context, pkg: String, origin: String): Bundle? {
        val uri = Uri.parse("content://$pkg.signin")
        // провайдер с таким authority обязан принадлежать именно этому пакету
        val info = ctx.packageManager.resolveContentProvider("$pkg.signin", 0) ?: return null
        if (info.packageName != pkg) return null
        return ctx.contentResolver.acquireUnstableContentProviderClient(uri)?.use { it.call("state", null, Bundle().apply { putString(EXTRA_ORIGIN, origin) }) }
    }

    /** Открыть через startActivityForResult: другое приложение спросит человека (один раз) и подтвердит код. */
    fun approveIntent(donor: Donor, userCode: String, key: KeyRequest? = null): Intent = Intent(ACTION)
        .setComponent(ComponentName(donor.pkg, "uk.zjd.signin.SignInApproveActivity"))
        .putExtra(EXTRA_CODE, userCode)
        .putExtra(EXTRA_ORIGIN, donor.origin)
        .apply { if (key != null) putExtra(EXTRA_PUB, key.pub) }

    /** Почему не получилось — готовый текст; null — человек просто отказался. */
    fun error(data: Intent?): String? = when {
        data?.getBooleanExtra(EXTRA_NO_ACCOUNT, false) == true -> "в том приложении вход уже кончился"
        else -> data?.getStringExtra(EXTRA_ERROR)
    }

    /** Ключ своего элемента объединённого аккаунта из ответа: пароль второй раз спрашивать не нужно. */
    fun appKey(data: Intent?, key: KeyRequest): ByteArray? = data?.getByteArrayExtra(EXTRA_BOX)?.let { key.open(it) }?.takeIf { it.size == 32 }

    // ---------- приложение с аккаунтом ----------

    @Volatile private var hostCache: SignInHost? = null

    /** Сторона этого приложения: meta-data uk.zjd.signin.host (объект Kotlin или класс с пустым конструктором). */
    fun host(ctx: Context): SignInHost? = hostCache ?: runCatching {
        val app = ctx.applicationContext
        @Suppress("DEPRECATION")
        val name = app.packageManager.getApplicationInfo(app.packageName, PackageManager.GET_META_DATA).metaData
            ?.getString("uk.zjd.signin.host") ?: return null
        val cls = Class.forName(name)
        (runCatching { cls.getField("INSTANCE").get(null) }.getOrNull() ?: cls.getDeclaredConstructor().newInstance()) as SignInHost
    }.getOrNull().also { hostCache = it }

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("shared_signin", Context.MODE_PRIVATE)

    // согласие — на приложение, его сертификат и аккаунт сервиса (у CLOUD запись прежняя: согласия, данные раньше, в силе)
    private fun mark(app: OurApps.App, origin: String) = account(origin).let { if (it == "cloud") app.cert else "${app.cert}|$it" }
    internal fun granted(ctx: Context, app: OurApps.App, origin: String) =
        account(origin) != null && prefs(ctx).getString(app.pkg, null) == mark(app, origin)
    internal fun grant(ctx: Context, app: OurApps.App, origin: String) = prefs(ctx).edit().putString(app.pkg, mark(app, origin)).apply()

    /** Приложения, которым человек разрешил входить через это. */
    fun grantedApps(ctx: Context): List<String> = prefs(ctx).all.keys.sorted()
    fun revoke(ctx: Context, pkg: String) = prefs(ctx).edit().remove(pkg).apply()

    /** Вызвать при выходе из аккаунта: другой человек на этом телефоне даст согласие сам. */
    fun forgetGrants(ctx: Context) = prefs(ctx).edit().clear().apply()

    // ---------- коробка для ключа: ECDH P-256 → AES-256-GCM ----------

    /** Разовая пара ключей того, кто просит: ключ объединённого аккаунта едет только ей. */
    class KeyRequest {
        private val pair: KeyPair = generate()
        val pub: ByteArray = pair.public.encoded

        fun open(box: ByteArray): ByteArray? = runCatching {
            val n = box[0].toInt() and 0xff
            val eph = box.copyOfRange(1, 1 + n)
            val nonce = box.copyOfRange(1 + n, 13 + n)
            Cipher.getInstance("AES/GCM/NoPadding").run {
                init(Cipher.DECRYPT_MODE, SecretKeySpec(shared(pair, eph, eph, pub), "AES"), GCMParameterSpec(128, nonce))
                updateAAD(AAD.toByteArray())
                doFinal(box, 13 + n, box.size - 13 - n)
            }
        }.getOrNull()
    }

    fun seal(peer: ByteArray, plain: ByteArray): ByteArray {
        val eph = generate()
        val mine = eph.public.encoded
        val nonce = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val ct = Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(shared(eph, peer, mine, peer), "AES"), GCMParameterSpec(128, nonce))
            updateAAD(AAD.toByteArray())
            doFinal(plain)
        }
        return byteArrayOf(mine.size.toByte()) + mine + nonce + ct
    }

    private fun generate(): KeyPair = KeyPairGenerator.getInstance("EC").run {
        initialize(ECGenParameterSpec("secp256r1"), SecureRandom())
        generateKeyPair()
    }

    private fun shared(own: KeyPair, peer: ByteArray, eph: ByteArray, to: ByteArray): ByteArray {
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(peer)) as ECPublicKey
        require(key.params.order == (own.public as ECPublicKey).params.order) { "не та кривая" }
        val z = KeyAgreement.getInstance("ECDH").run {
            init(own.private)
            doPhase(key, true)
            generateSecret()
        }
        return MessageDigest.getInstance("SHA-256").run {
            update(AAD.toByteArray()); update(z); update(eph); update(to)
            digest()
        }
    }
}
