package com.megalan.android

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.util.DisplayMetrics
import android.view.WindowManager
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean

/** User-consented Android display capture. Frames are downscaled and rate-limited before encryption. */
class ScreenCapture(
    private val context: Context,
    resultCode: Int,
    data: Intent,
    private val onJpeg: (ByteArray) -> Unit,
    private val onStopped: () -> Unit
) {
    private val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
    private val projection: MediaProjection = manager.getMediaProjection(resultCode, data)
    private val thread = HandlerThread("MegaLAN-ScreenCapture").apply { start() }
    private val handler = Handler(thread.looper)
    private val stopped = AtomicBoolean(false)
    private val metrics = DisplayMetrics().also { context.getSystemService(WindowManager::class.java).defaultDisplay.getRealMetrics(it) }
    private val scale = minOf(1f, 1280f / metrics.widthPixels, 800f / metrics.heightPixels)
    private val width = (metrics.widthPixels * scale).toInt().coerceAtLeast(2).let { it - it % 2 }
    private val height = (metrics.heightPixels * scale).toInt().coerceAtLeast(2).let { it - it % 2 }
    private val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
    private var display: VirtualDisplay? = null
    private var lastFrame = 0L

    init {
        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stop(false) }
        }, handler)
        reader.setOnImageAvailableListener({ source ->
            val now = System.currentTimeMillis()
            if (now - lastFrame < 300 || stopped.get()) { source.acquireLatestImage()?.close(); return@setOnImageAvailableListener }
            val image = source.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val plane = image.planes[0]
                val buffer = plane.buffer
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                val rowPadding = rowStride - pixelStride * width
                val bitmap = android.graphics.Bitmap.createBitmap(width + rowPadding / pixelStride, height, android.graphics.Bitmap.Config.ARGB_8888)
                bitmap.copyPixelsFromBuffer(buffer)
                val cropped = if (bitmap.width != width) android.graphics.Bitmap.createBitmap(bitmap, 0, 0, width, height) else bitmap
                val output = ByteArrayOutputStream()
                cropped.compress(android.graphics.Bitmap.CompressFormat.JPEG, 45, output)
                val bytes = output.toByteArray()
                if (bytes.size in 1..450_000) { lastFrame = now; onJpeg(bytes) }
                if (cropped !== bitmap) cropped.recycle()
                bitmap.recycle()
            } catch (_: Exception) { } finally { image.close() }
        }, handler)
        display = projection.createVirtualDisplay("MegaLAN screen share", width, height, metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.surface, null, handler)
    }

    fun stop(notifyProjection: Boolean = true) {
        if (!stopped.compareAndSet(false, true)) return
        runCatching { display?.release() }; display = null
        runCatching { reader.setOnImageAvailableListener(null, null); reader.close() }
        if (notifyProjection) runCatching { projection.stop() }
        thread.quitSafely()
        onStopped()
    }
}
