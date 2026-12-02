package uk.zjd.cloudpass.home

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.ResultPoint
import com.journeyapps.barcodescanner.BarcodeCallback
import com.journeyapps.barcodescanner.BarcodeResult
import com.journeyapps.barcodescanner.DecoratedBarcodeView
import com.journeyapps.barcodescanner.DefaultDecoderFactory
import com.kunzisoft.keepass.R
import com.kunzisoft.keepass.activities.stylish.StylishActivity
import java.util.concurrent.Executors

/**
 * QR-код двухфакторной защиты: камера (ZXing, Apache-2.0), картинка или скриншот из галереи, «Поделиться» картинкой
 * из другого приложения. Результат — текст (otpauth:// или otpauth-migration://) в EXTRA_TEXT;
 * «Ввести ключ» — EXTRA_MANUAL. Открыт через «Поделиться» — текст уходит на главный экран после разблокировки.
 */
class QrScanActivity : StylishActivity() {
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var scanner: DecoratedBarcodeView? = null
    private lateinit var frame: FrameLayout
    private var done = false

    private val askCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) startCamera() else noCamera(getString(R.string.cp_qr_no_permission))
    }
    private val pickImage = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { decodeUri(it) } }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // «Поделиться» картинкой с QR из другого приложения
        if (intent?.action == Intent.ACTION_SEND) {
            @Suppress("DEPRECATION")
            val uri = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
            if (uri == null) { finish(); return }
            setContentView(TextView(this).apply { text = getString(R.string.cp_qr_reading); gravity = Gravity.CENTER })
            decodeUri(uri)
            return
        }
        frame = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        val hint = TextView(this).apply {
            text = getString(if (intent.getBooleanExtra(EXTRA_MIGRATION, false)) R.string.cp_qr_hint_ga else R.string.cp_qr_hint)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(16), dp(20), dp(16))
            setBackgroundColor(0x99000000.toInt())
        }
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(20))
            setBackgroundColor(0xCC000000.toInt())
            addView(button(getString(R.string.cp_qr_from_image)) { runCatching { pickImage.launch(arrayOf("image/*")) } }.apply { tag = "cp_qr_image" })
            addView(button(getString(R.string.cp_token_manual)) { finishWith(null, manual = true) })
            addView(button(getString(android.R.string.cancel)) { finish() })
        }
        val root = FrameLayout(this).apply {
            addView(frame, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(hint, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))
            addView(bottom, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        }
        setContentView(root)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val i = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            v.setPadding(i.left, i.top, i.right, i.bottom)
            androidx.core.view.WindowInsetsCompat.CONSUMED
        }
        when {
            !packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) -> noCamera(getString(R.string.cp_qr_no_camera))
            ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED -> startCamera()
            else -> askCamera.launch(Manifest.permission.CAMERA)
        }
    }

    private fun button(text: String, click: () -> Unit) = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
        this.text = text
        isAllCaps = false
        setTextColor(Color.WHITE)
        setOnClickListener { click() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) }
    }

    private fun startCamera() {
        val v = DecoratedBarcodeView(this)
        v.barcodeView.decoderFactory = DefaultDecoderFactory(listOf(BarcodeFormat.QR_CODE))
        v.setStatusText("")
        frame.removeAllViews()
        frame.addView(v, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        scanner = v
        v.decodeSingle(object : BarcodeCallback {
            override fun barcodeResult(result: BarcodeResult?) { result?.text?.let { finishWith(it) } }
            override fun possibleResultPoints(resultPoints: MutableList<ResultPoint>?) {}
        })
        v.resume()
    }

    private fun noCamera(text: String) {
        frame.removeAllViews()
        frame.addView(TextView(this).apply {
            this.text = text
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    override fun onResume() { super.onResume(); scanner?.resume() }
    override fun onPause() { scanner?.pause(); super.onPause() }

    private fun finishWith(text: String?, manual: Boolean = false) {
        if (done) return
        done = true
        if (intent?.action == Intent.ACTION_SEND) {
            // пришли из другого приложения: код ляжет на главный экран после разблокировки
            if (text != null) {
                PendingToken.text = text
                StartActivity.launch(this)
            }
            finish()
            return
        }
        setResult(RESULT_OK, Intent().apply {
            if (text != null) putExtra(EXTRA_TEXT, text)
            putExtra(EXTRA_MANUAL, manual)
        })
        finish()
    }

    private fun decodeUri(uri: Uri) {
        io.execute {
            val text = try { decodeImage(uri) } catch (_: Exception) { null }
            main.post {
                if (text == null) {
                    Toast.makeText(this, R.string.cp_qr_not_found, Toast.LENGTH_LONG).show()
                    if (intent?.action == Intent.ACTION_SEND) finish()
                } else finishWith(text)
            }
        }
    }

    private fun decodeImage(uri: Uri): String? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2600) sample *= 2
        val bmp = contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null
        return decodeBitmap(bmp)
    }

    companion object {
        const val EXTRA_TEXT = "cp_qr_text"
        const val EXTRA_MANUAL = "cp_qr_manual"
        const val EXTRA_MIGRATION = "cp_qr_migration"

        /** Картинка → текст QR (несколько способов бинаризации, светлый QR на тёмном тоже). */
        fun decodeBitmap(bmp: Bitmap): String? {
            val w = bmp.width
            val h = bmp.height
            val px = IntArray(w * h)
            bmp.getPixels(px, 0, w, 0, 0, w, h)
            val src = RGBLuminanceSource(w, h, px)
            val hints = mapOf(DecodeHintType.TRY_HARDER to true, DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE))
            for (bin in listOf(HybridBinarizer(src), GlobalHistogramBinarizer(src), HybridBinarizer(src.invert()))) {
                try { return QRCodeReader().decode(BinaryBitmap(bin), hints).text } catch (_: Exception) {}
            }
            return null
        }
    }
}
