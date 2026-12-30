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

/** How sharp or how smooth the shared screen should be. Chosen on the share screen and kept for next time. */
enum class ShareMode(val label: String, val longSide: Int, val quality: Int, val intervalMs: Long, val hint: String) {
    AUTO("Auto", 1600, 68, 140, "Balanced"),
    SHARP("Sharp", 1920, 82, 260, "Best for reading text"),
    SMOOTH("Smooth", 1024, 55, 70, "Best for video and scrolling"),
}

object ShareQuality {
    val mode = kotlinx.coroutines.flow.MutableStateFlow(ShareMode.AUTO)
    fun init(context: Context) {
        val saved = runCatching { context.getSharedPreferences("settings", Context.MODE_PRIVATE).getString("share_quality", null) }.getOrNull()
        mode.value = ShareMode.values().firstOrNull { it.name == saved } ?: ShareMode.AUTO
    }
    fun set(context: Context, m: ShareMode) {
        mode.value = m
        runCatching { context.getSharedPreferences("settings", Context.MODE_PRIVATE).edit().putString("share_quality", m.name).apply() }
    }
}

/** User-consented Android display capture. Frames are downscaled and rate-limited before encryption. */
class ScreenCapture(
    private val context: Context,
    resultCode: Int,
    data: Intent,
    private val onJpeg: (ByteArray) -> Unit,
    private val onAudio: ((ByteArray) -> Unit)? = null,
    private val onStopped: () -> Unit
) {
    private val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
    private val projection: MediaProjection = manager.getMediaProjection(resultCode, data)
    private val thread = HandlerThread("MegaLAN-ScreenCapture").apply { start() }
    private val handler = Handler(thread.looper)
    private val stopped = AtomicBoolean(false)
    private fun realMetrics() = DisplayMetrics().also { context.getSystemService(WindowManager::class.java).defaultDisplay.getRealMetrics(it) }
    private var metrics = realMetrics()
    private fun scaled(v: Int) = (v * minOf(1f, 1920f / maxOf(metrics.widthPixels, metrics.heightPixels))).toInt().coerceAtLeast(2).let { it - it % 2 }     // captured large; each picture is scaled to the chosen quality
    @Volatile private var width = scaled(metrics.widthPixels)
    @Volatile private var height = scaled(metrics.heightPixels)
    private var reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
    private var display: VirtualDisplay? = null
    private var lastFrame = 0L
    /** 0 = the network keeps up; 1 and 2 = the connection is behind, so pictures get smaller and rarer until it recovers. */
    @Volatile private var level = 0
    private var busy = 0
    private var calm = 0

    /** Called after every picture with whether the connection was still busy sending the previous one. */
    fun congestion(isBusy: Boolean) {
        if (isBusy) { calm = 0; if (++busy >= 3) { busy = 0; level = minOf(2, level + 1) } }
        else { busy = 0; if (++calm >= 40) { calm = 0; level = maxOf(0, level - 1) } }
    }

    init {
        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stop(false) }
        }, handler)
        listen(reader)
        display = projection.createVirtualDisplay("MegaLAN screen share", width, height, metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.surface, null, handler)
        startAudio()
    }

    /** The phone was turned: the picture follows the new shape, so the viewer sees the screen the way it looks now. */
    private fun followRotation() {
        val now = realMetrics()
        if (now.widthPixels == metrics.widthPixels && now.heightPixels == metrics.heightPixels) return
        metrics = now; width = scaled(now.widthPixels); height = scaled(now.heightPixels)
        val old = reader
        reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        listen(reader)
        display?.resize(width, height, now.densityDpi); display?.surface = reader.surface
        runCatching { old.setOnImageAvailableListener(null, null); old.close() }
    }

    private var audioThread: Thread? = null
    /** The sound the phone is playing (not the microphone): 16 kHz mono, in pieces of 100 ms. Needs the microphone permission, otherwise the share has no sound. */
    private fun startAudio() {
        val sink = onAudio ?: return
        if (android.os.Build.VERSION.SDK_INT < 29 || context.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        audioThread = Thread({
            var record: android.media.AudioRecord? = null
            try {
                val config = android.media.AudioPlaybackCaptureConfiguration.Builder(projection)
                    .addMatchingUsage(android.media.AudioAttributes.USAGE_MEDIA).addMatchingUsage(android.media.AudioAttributes.USAGE_GAME).addMatchingUsage(android.media.AudioAttributes.USAGE_UNKNOWN).build()
                record = android.media.AudioRecord.Builder()
                    .setAudioFormat(android.media.AudioFormat.Builder().setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT).setSampleRate(16000).setChannelMask(android.media.AudioFormat.CHANNEL_IN_MONO).build())
                    .setAudioPlaybackCaptureConfig(config).setBufferSizeInBytes(16000).build()
                record.startRecording()
                val piece = ByteArray(3200)
                while (!stopped.get()) {
                    var got = 0
                    while (got < piece.size && !stopped.get()) { val n = record.read(piece, got, piece.size - got); if (n <= 0) break; got += n }
                    if (got == piece.size) sink(piece.copyOf())
                    else if (got <= 0) Thread.sleep(50)
                }
            } catch (_: Exception) { } finally { runCatching { record?.stop(); record?.release() } }
        }, "MegaLAN-ScreenSound").also { it.isDaemon = true; it.start() }
    }

    private fun listen(reader: ImageReader) {
        reader.setOnImageAvailableListener({ source ->
            if (reader !== this.reader) { source.acquireLatestImage()?.close(); return@setOnImageAvailableListener }
            runCatching { followRotation() }
            if (reader !== this.reader) { source.acquireLatestImage()?.close(); return@setOnImageAvailableListener }
            val now = System.currentTimeMillis()
            val mode = ShareQuality.mode.value
            val gap = (mode.intervalMs * (1 + 0.8 * level)).toLong()
            if (now - lastFrame < gap || stopped.get()) { source.acquireLatestImage()?.close(); return@setOnImageAvailableListener }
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
                val fit = minOf(1f, mode.longSide * (1f - 0.2f * level) / maxOf(width, height))
                val tw = (width * fit).toInt().coerceAtLeast(2).let { it - it % 2 }; val th = (height * fit).toInt().coerceAtLeast(2).let { it - it % 2 }
                val picture = if (tw != width || th != height) android.graphics.Bitmap.createScaledBitmap(cropped, tw, th, true) else cropped
                var quality = mode.quality - 14 * level
                var bytes: ByteArray
                do {
                    val output = ByteArrayOutputStream()
                    picture.compress(android.graphics.Bitmap.CompressFormat.JPEG, quality, output)
                    bytes = output.toByteArray(); quality -= 12
                } while (bytes.size > 850_000 && quality > 30)        // a very detailed screen: lower the quality until it fits
                if (bytes.size in 1..850_000) { lastFrame = now; onJpeg(bytes) }
                if (picture !== cropped) picture.recycle()
                if (cropped !== bitmap) cropped.recycle()
                bitmap.recycle()
            } catch (_: Exception) { } finally { image.close() }
        }, handler)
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
