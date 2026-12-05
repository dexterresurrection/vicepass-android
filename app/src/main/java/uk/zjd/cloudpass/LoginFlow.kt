package uk.zjd.cloudpass

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.google.android.material.button.MaterialButton
import com.kunzisoft.keepass.R
import java.util.concurrent.Executors

/**
 * Вход в аккаунт Cloud VPN / Vice кодом устройства (как в других наших приложениях): код показывается здесь,
 * подтверждается в кабинете или боте — или одним нажатием в нашем приложении с аккаунтом на этом телефоне (модуль
 * uk.zjd.signin). Общий для первого экрана и «Аккаунта и облака».
 */
object LoginFlow {
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    /** Ответ приложения, через которое входят, не нужен: вход получит ожидание кода (devicePoll). */
    private const val REQ_SIGNIN = 7301

    private fun dp(a: Activity, v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), a.resources.displayMetrics).toInt()

    /** [done] — true, если вход выполнен (вызывается в главном потоке). */
    fun start(a: Activity, done: (Boolean) -> Unit) {
        Cabinet.init(a)
        io.execute {
            val code = try { Cabinet.deviceRequest() } catch (e: Exception) {
                main.post { toast(a, e.message ?: a.getString(R.string.cp_sync_error)); done(false) }; return@execute
            }
            main.post { if (!a.isFinishing) showCode(a, code, done) }
        }
    }

    private fun toast(a: Activity, s: String) = Toast.makeText(a.applicationContext, s, Toast.LENGTH_LONG).show()

    private fun showCode(a: Activity, code: DeviceCode, done: (Boolean) -> Unit) {
        var alive = true
        var reported = false
        // экран мог закрыться или пересоздаться за время ожидания — тогда не трогаем его
        fun gone() = a.isFinishing || a.isDestroyed
        fun finish(ok: Boolean) { if (!reported && !gone()) { reported = true; done(ok) } }
        fun close(d: AlertDialog) { if (!gone() && d.isShowing) try { d.dismiss() } catch (_: Exception) {} }
        fun btn(text: String, primary: Boolean, click: () -> Unit): Button =
            MaterialButton(a, null, if (primary) com.google.android.material.R.attr.materialButtonStyle
            else com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                this.text = text
                isAllCaps = false
                setOnClickListener { click() }
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = dp(a, 6) }
            }
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(a, 20), dp(a, 8), dp(a, 20), 0) }
        box.addView(TextView(a).apply { setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f); text = a.getString(R.string.cp_code_hint) })
        box.addView(TextView(a).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f); setTypeface(typeface, Typeface.BOLD)
            text = code.userCode; gravity = Gravity.CENTER; setTextIsSelectable(true)
            setPadding(0, dp(a, 10), 0, dp(a, 10))
        })
        // единый вход: наше приложение с аккаунтом на этом телефоне подтвердит тот же код (токены между приложениями не ходят,
        // ожидание ниже само получит вход). Кнопки — сверху, когда такие приложения есть.
        val via = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; visibility = android.view.View.GONE }
        box.addView(via)
        io.execute {
            val donors = runCatching { uk.zjd.signin.SignIn.donors(a, uk.zjd.signin.SignIn.CLOUD) }.getOrDefault(emptyList())
            if (donors.isEmpty()) return@execute
            main.post {
                if (gone()) return@post
                via.addView(TextView(a).apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f); text = a.getString(R.string.cp_login_via_hint)
                    setPadding(0, dp(a, 4), 0, 0)
                })
                for (d in donors) via.addView(btn(a.getString(R.string.cp_login_via, d.label), true) {
                    runCatching { a.startActivityForResult(uk.zjd.signin.SignIn.approveIntent(d, code.userCode), REQ_SIGNIN) }
                        .onFailure { toast(a, a.getString(R.string.cp_login_via_failed, d.label)) }
                })
                via.visibility = android.view.View.VISIBLE
            }
        }
        box.addView(btn(a.getString(R.string.cp_open_cabinet), true) { open(a, code.verificationUrl) })
        code.telegramUrl?.let { url -> box.addView(btn(a.getString(R.string.cp_open_telegram), false) { open(a, url) }) }
        val dlg = AlertDialog.Builder(a).setTitle(a.getString(R.string.cp_login_title, Brand.get(a).serviceName)).setView(box)
            .setNegativeButton(android.R.string.cancel) { _, _ -> alive = false }
            .setOnDismissListener { alive = false; main.postDelayed({ finish(false) }, 300) }
            .show()
        val until = System.currentTimeMillis() + code.expiresIn * 1000L
        io.execute {
            while (alive && System.currentTimeMillis() < until) {
                Thread.sleep(code.interval * 1000L)
                if (!alive || gone()) return@execute
                when (try { Cabinet.devicePoll(code.token) } catch (e: Exception) { main.post { toast(a, e.message ?: "") }; PollState.EXPIRED }) {
                    PollState.DONE -> {
                        // сразу проверим, пускает ли сервер хранилища
                        val err = try { PassApi.forget(); PassApi.meta(); null } catch (e: Exception) { e.message }
                        main.post {
                            finish(true)
                            close(dlg)
                            toast(a, err?.let { a.getString(R.string.cp_login_ok_but, it) } ?: a.getString(R.string.cp_login_ok))
                        }
                        return@execute
                    }
                    PollState.EXPIRED -> { main.post { close(dlg); toast(a, a.getString(R.string.cp_code_expired)) }; return@execute }
                    PollState.PENDING -> {}
                }
            }
        }
    }

    fun open(a: Activity, url: String) {
        runCatching { a.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }
}
