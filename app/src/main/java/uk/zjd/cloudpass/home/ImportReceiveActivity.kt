package uk.zjd.cloudpass.home

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.kunzisoft.keepass.R
import java.util.concurrent.Executors

/**
 * Файл экспорта другого менеджера пришёл «Поделиться» или «Открыть с помощью» (почта, мессенджер, «Файлы»): читаем его сразу,
 * пока есть разрешение, и держим в памяти до разблокировки — дальше HomeActivity покажет «Перенести?» (как с кодом из QR).
 * Ни на диск, ни в журнал содержимое не попадает.
 */
class ImportReceiveActivity : Activity() {
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        @Suppress("DEPRECATION")
        val uri: Uri? = when (intent?.action) {
            Intent.ACTION_SEND -> intent.getParcelableExtra(Intent.EXTRA_STREAM)
            Intent.ACTION_VIEW -> intent.data
            else -> null
        }
        if (uri == null) { finish(); return }
        val name = try {
            contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Exception) { null } ?: uri.lastPathSegment.orEmpty()
        io.execute {
            val data = try {
                contentResolver.openInputStream(uri)?.use { s -> s.readBytes().takeIf { it.size <= 64 * 1024 * 1024 } }
            } catch (_: Exception) { null }
            main.post {
                if (data == null) Toast.makeText(this, R.string.cp_imp_cant_read, Toast.LENGTH_LONG).show()
                else {
                    PendingImport.put(name, data, uri)
                    StartActivity.launch(this)
                }
                finish()
            }
        }
    }
}

/** Файл экспорта, пришедший извне, — до разблокировки хранилища; забирается один раз. */
object PendingImport {
    class Item(val name: String, val data: ByteArray, val uri: Uri)

    @Volatile private var item: Item? = null

    fun put(name: String, data: ByteArray, uri: Uri) { item = Item(name, data, uri) }
    fun consume(): Item? = item.also { item = null }
}
