package uk.zjd.signin

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import java.security.MessageDigest

/**
 * Наши приложения: имя пакета и SHA-256 сертификата подписи (сняты с опубликованных или подписанных боевым ключом APK 2026-11-24; Pass и AI — 2026-12-05). У каждого
 * приложения свой ключ подписи, поэтому permission с protectionLevel="signature" между ними не работает — вместо него
 * обе стороны сверяют пакет и сертификат с этим списком. Cloud- и Vice-сборка одного приложения — один пакет и ключ.
 *
 * Новое приложение добавляется сюда строкой; у остальных оно заработает со следующей их версии.
 */
object OurApps {
    /** [vault] — имя элемента в /cabinet/vault, если приложение хранит там ключи: столько и не больше получает его ключ. */
    class App(val pkg: String, val cert: String, val vault: String? = null)

    val ALL = listOf(
        App("uk.zjd.cloudvpn", "908609876adf946eeb4da928052dd2d60dde28945a24d377d958dcd947d1628d"),
        App("uk.zjd.cloudmessenger", "f1000772e4bead5cff1763bad125b2a4669020d60903711c86723f664c1f56b3", "messenger"),
        App("uk.zjd.cloudsocial", "98e916eac3b741263dae670df33cc6db5cca33d2b0db755654728071716adfd5", "social"),
        App("uk.zjd.vicewave", "ced42506a1cf463a21898de4a538daeae29480e57e3d3c44f92194f8b864ada3", "wave"),
        App("uk.zjd.vicegrinch", "1924997e226b7354d64c07c4078679d28a3adfc58e496a6d155d81f9ec46072c", "grinch"),
        App("uk.zjd.cloudmail", "e10fc0ae672016a12eb41d754e33c45c0ebb52cc4594a1aec406d287f698b68a"),
        App("uk.zjd.cloudbrowser", "39d7d0153cbe1df518630e5b4450633276afe13a57fbaab4893a376f8bfb59c7"),
        App("uk.zjd.cloudlove", "c7092f76b166d5e8ebb5ab511ad036dbb474aa3cc6971b2d3a845fbd3de2382d"),
        App("uk.zjd.cloudwallet", "165f3b2e550420b8b3e695a3fea660cf9ee0cb050c212f4863121b0b53ff9d26"),
        App("uk.zjd.cloudtorrent", "30ef3b089bd2cab099dd5b8126392768c8271da6866efaf6439d9555e4d5e646"),
        App("uk.zjd.cloudtalk", "91b9a7367f6689a23390a56233ba5f2bdbc92d9fdbcfa01feed3e7d6b8214a89"),
        App("uk.zjd.cloudpass", "ef25ed77fc50c3c0e48737dac3ec6773477d3a245698c6008924df998e2e23df"),
        App("uk.zjd.cloudai", "8bf74308746b38024894e258ac94144da426001944e34cdec4f3e9fee2ab24b6"),
    )

    /** Наше ли это приложение: пакет из списка и подпись именно его ключом. null — чужое (или подменённое). */
    fun verify(ctx: Context, pkg: String?): App? {
        val app = ALL.firstOrNull { it.pkg == pkg } ?: return null
        return app.takeIf { certOf(ctx, app.pkg) == it.cert }
    }

    /** SHA-256 сертификата, которым приложение подписано сейчас; несколько подписей или не прочиталось — null. */
    fun certOf(ctx: Context, pkg: String): String? = runCatching {
        val pm = ctx.packageManager
        @Suppress("DEPRECATION", "PackageManagerGetSignatures")
        val signers = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo
                ?.takeIf { !it.hasMultipleSigners() }?.apkContentsSigners
        } else {
            pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES).signatures
        }
        val one = signers?.singleOrNull() ?: return null
        MessageDigest.getInstance("SHA-256").digest(one.toByteArray()).joinToString("") { "%02x".format(it) }
    }.getOrNull()

    fun label(ctx: Context, pkg: String): String = runCatching {
        ctx.packageManager.let { it.getApplicationLabel(it.getApplicationInfo(pkg, 0)).toString() }
    }.getOrDefault(pkg)
}
