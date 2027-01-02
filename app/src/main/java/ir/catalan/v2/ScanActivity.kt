@file:Suppress("DEPRECATION")
package ir.catalan.v2

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.hardware.Camera
import android.os.Bundle
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.FrameLayout
import android.widget.TextView
import com.google.zxing.BinaryBitmap
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import kotlin.concurrent.thread

// اسکنر سادهٔ خود برنامه؛ هر خطای دوربین به صفحهٔ اصلی برمی‌گردد و برنامه بسته نمی‌شود
class ScanActivity : Activity(), SurfaceHolder.Callback, Camera.PreviewCallback {
    private var camera: Camera? = null
    private lateinit var view: SurfaceView
    private var width = 0
    private var height = 0

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        view = SurfaceView(this)
        val hint = TextView(this).apply {
            text = "کد QR را جلوی دوربین بگیرید"
            setTextColor(Color.WHITE); textSize = 16f; gravity = Gravity.CENTER
            setPadding(32, 32, 32, 96)
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(view, FrameLayout.LayoutParams(-1, -1, Gravity.CENTER))
            addView(hint, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        })
        view.holder.addCallback(this)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        try {
            val c = Camera.open() ?: Camera.open(0)
            camera = c
            val p = c.parameters
            val size = p.supportedPreviewSizes.minByOrNull { Math.abs(it.width * it.height - 1280 * 720) }!!
            width = size.width; height = size.height
            p.setPreviewSize(width, height)
            if (Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE in p.supportedFocusModes)
                p.focusMode = Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE
            c.parameters = p
            val info = Camera.CameraInfo()
            Camera.getCameraInfo(0, info)
            c.setDisplayOrientation(info.orientation)
            // نسبت تصویر حفظ می‌شود تا کشیده دیده نشود
            val w = resources.displayMetrics.widthPixels
            view.layoutParams = FrameLayout.LayoutParams(w, w * width / height, Gravity.CENTER)
            c.setPreviewDisplay(holder)
            c.startPreview()
            next()
        } catch (e: Exception) { fail(e) }
    }
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {}
    override fun surfaceDestroyed(holder: SurfaceHolder) = release()

    // فوکوس دوباره (برای دوربین‌هایی که فوکوس پیوسته ندارند) و گرفتن فریم بعدی
    private fun next() {
        val c = camera ?: return
        runCatching {
            if (c.parameters.focusMode == Camera.Parameters.FOCUS_MODE_AUTO) c.autoFocus { _, _ -> }
            c.setOneShotPreviewCallback(this)
        }.onFailure { fail(it) }
    }

    override fun onPreviewFrame(data: ByteArray?, c: Camera?) {
        if (data == null) return next()
        val w = width
        val h = height
        thread {
            val text = try {
                QRCodeReader().decode(BinaryBitmap(HybridBinarizer(PlanarYUVLuminanceSource(data, w, h, 0, 0, w, h, false)))).text
            } catch (e: Throwable) { null }
            runOnUiThread {
                if (isFinishing || camera == null) return@runOnUiThread
                if (text == null) view.postDelayed({ next() }, 150)
                else { setResult(RESULT_OK, Intent().putExtra("qr", text)); finish() }
            }
        }
    }

    private fun fail(e: Throwable) {
        release()
        setResult(RESULT_OK, Intent().putExtra("err", e.toString()))
        finish()
    }
    private fun release() {
        val c = camera ?: return
        camera = null
        runCatching { c.setOneShotPreviewCallback(null); c.stopPreview() }
        runCatching { c.release() }
    }
}
