package uk.zjd.cloudpass.home

import android.app.Activity
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.credentials.CredentialManagerCallback
import androidx.credentials.providerevents.ProviderEventsManager
import androidx.credentials.providerevents.exception.ImportCredentialsCancellationException
import androidx.credentials.providerevents.exception.ImportCredentialsException
import androidx.credentials.providerevents.exception.ImportCredentialsNoExportOptionException
import androidx.credentials.providerevents.exception.ImportCredentialsProviderConfigurationException
import androidx.credentials.providerevents.transfer.CredentialTypes
import androidx.credentials.providerevents.transfer.ImportCredentialsRequest
import androidx.credentials.providerevents.transfer.ProviderImportCredentialsResponse
import java.util.concurrent.Executors

/**
 * Прямой перенос из другого менеджера без файла — FIDO Credential Exchange (CXP/CXF) через Jetpack providerevents
 * (сервисы Google Play 26.21+, Android 14+). Система сама показывает менеджеры, которые умеют отдавать данные,
 * и спрашивает человека; ответ — JSON в формате CXF (его разбирает importer/Cxf.kt). Ответ не пишется ни в файл, ни в журнал.
 */
object DirectImport {
    enum class Fail { CANCELLED, NO_SOURCE, NO_PLAY, OTHER }

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    fun start(a: Activity, onJson: (String) -> Unit, onFail: (Fail) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) { onFail(Fail.OTHER); return }
        try { request(a, onJson, onFail) } catch (_: Throwable) { onFail(Fail.NO_PLAY) }
    }

    private fun request(a: Activity, onJson: (String) -> Unit, onFail: (Fail) -> Unit) {
        val req = ImportCredentialsRequest(
            setOf(CredentialTypes.CREDENTIAL_TYPE_BASIC_AUTH, CredentialTypes.CREDENTIAL_TYPE_PUBLIC_KEY,
                CredentialTypes.CREDENTIAL_TYPE_TOTP, CredentialTypes.CREDENTIAL_TYPE_NOTE),
            emptySet(),
        )
        ProviderEventsManager.create(a).importCredentialsAsync(a, req, null, io,
            object : CredentialManagerCallback<ProviderImportCredentialsResponse, ImportCredentialsException> {
                override fun onResult(result: ProviderImportCredentialsResponse) {
                    val json = result.response.responseJson
                    main.post { onJson(json) }
                }

                override fun onError(e: ImportCredentialsException) {
                    val kind = when (e) {
                        is ImportCredentialsCancellationException -> Fail.CANCELLED
                        is ImportCredentialsNoExportOptionException -> Fail.NO_SOURCE
                        is ImportCredentialsProviderConfigurationException -> Fail.NO_PLAY
                        else -> Fail.OTHER
                    }
                    // только вид ошибки, без текста ответа
                    android.util.Log.w("CloudPass", "direct import: ${e.type}")
                    main.post { onFail(kind) }
                }
            })
    }
}
