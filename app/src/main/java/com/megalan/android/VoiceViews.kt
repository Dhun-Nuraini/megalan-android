package com.megalan.android

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.border
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.megalan.android.core.Voice
import com.megalan.android.net.LanState
import com.megalan.android.net.TransferProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/** One note plays at a time. */
object VoicePlayer {
    val current = MutableStateFlow<String?>(null)
    val position = MutableStateFlow(0f)
    private var player: MediaPlayer? = null
    private val handler = Handler(Looper.getMainLooper())

    private val ticker = object : Runnable {
        override fun run() {
            val p = player ?: return
            position.value = runCatching { p.currentPosition / maxOf(1, p.duration).toFloat() }.getOrDefault(0f)
            handler.postDelayed(this, 100)
        }
    }

    fun toggle(uri: String) {
        if (current.value == uri) { stop(); return }
        stop()
        val path = Uri.parse(uri).path ?: return
        try {
            val p = MediaPlayer()
            p.setDataSource(path)
            p.setOnCompletionListener { this@VoicePlayer.stop() }
            p.prepare()
            p.start()
            player = p
            current.value = uri
            handler.post(ticker)
        } catch (e: Exception) {
            stop()
            LanState.status.value = "The voice note could not be played"
        }
    }

    fun stop() {
        handler.removeCallbacks(ticker)
        runCatching { player?.release() }
        player = null
        current.value = null
        position.value = 0f
    }
}

/** 16 kHz mono 16-bit recording, capped at five minutes. */
class Recorder {
    val level = MutableStateFlow(0f)
    val seconds = MutableStateFlow(0f)
    private val buffer = ByteArrayOutputStream()
    @Volatile var active = false; private set
    private var worker: Thread? = null

    @SuppressLint("MissingPermission")   // the caller asks for the microphone first
    fun start(): Boolean {
        val minimum = AudioRecord.getMinBufferSize(Voice.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minimum <= 0) return false
        val record = AudioRecord(MediaRecorder.AudioSource.MIC, Voice.RATE, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum, Voice.RATE))
        if (record.state != AudioRecord.STATE_INITIALIZED) { record.release(); return false }
        buffer.reset()
        active = true
        worker = thread(isDaemon = true) {
            val chunk = ByteArray(3200)
            try {
                record.startRecording()
                while (active) {
                    val n = record.read(chunk, 0, chunk.size)
                    if (n <= 0) break
                    val take = minOf(n, Voice.MAX_PCM - buffer.size())
                    buffer.write(chunk, 0, take)
                    var peak = 0
                    for (i in 0 until take - 1 step 2) {
                        val s = (chunk[i].toInt() and 0xFF) or (chunk[i + 1].toInt() shl 8)
                        peak = maxOf(peak, Math.abs(s.toShort().toInt()))
                    }
                    level.value = peak / 32768f
                    seconds.value = buffer.size() / (Voice.RATE * 2f)
                    if (take < n || buffer.size() >= Voice.MAX_PCM) break
                }
            } finally {
                active = false
                runCatching { record.stop() }
                record.release()
            }
        }
        return true
    }

    fun stop(): ByteArray {
        active = false
        worker?.join(1500)
        return buffer.toByteArray()
    }
}

private fun transfers() = LanService.node?.transfers

@Composable
fun VoiceRecorderBar(chat: String, close: () -> Unit) {
    val context = LocalContext.current
    val recorder = remember { Recorder() }
    var phase by remember { mutableStateOf("START") }   // START, RECORDING, PREVIEW
    var file by remember { mutableStateOf<File?>(null) }
    val level by recorder.level.collectAsState()
    val seconds by recorder.seconds.collectAsState()

    fun begin() {
        if (recorder.start()) phase = "RECORDING"
        else { LanState.status.value = "The microphone could not be started"; close() }
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) begin() else { LanState.status.value = "Microphone permission is needed for voice messages"; close() }
    }
    fun finish() {
        val pcm = recorder.stop()
        if (pcm.size < Voice.RATE * Voice.MIN_SECONDS * 2) {
            LanState.status.value = "Hold on a little longer: the recording was too short"
            close(); return
        }
        val dir = File(context.filesDir, "voice/out").apply { mkdirs() }
        val name = SimpleDateFormat("'voice'-yyyyMMdd-HHmmss", Locale.US).format(Date())
        file = File(dir, "$name.wav").also { it.writeBytes(Voice.wav(pcm)) }
        phase = "PREVIEW"
    }

    LaunchedEffect(Unit) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) begin()
        else ask.launch(Manifest.permission.RECORD_AUDIO)
    }
    // The recorder stops itself at five minutes.
    LaunchedEffect(phase) {
        while (phase == "RECORDING") {
            delay(200)
            if (!recorder.active) finish()
        }
    }
    DisposableEffect(Unit) {
        onDispose { if (recorder.active) recorder.stop(); VoicePlayer.stop() }
    }

    val history = remember { mutableStateListOf<Float>() }
    LaunchedEffect(phase) { if (phase == "RECORDING") { history.clear(); recorder.level.collect { history.add(it.coerceIn(0f, 1f)); if (history.size > 42) history.removeAt(0) } } }
    val pulse by rememberInfiniteTransition(label = "rec").animateFloat(1f, 0.25f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "dot")
    val shape = RoundedCornerShape(30.dp)
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp).clip(shape).background(Pc.card).border(1.dp, Pc.border, shape).padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        when (phase) {
            "RECORDING" -> {
                IconAction(Ic.trash, "Cancel", Pc.danger) { recorder.stop(); close() }
                Box(Modifier.size(10.dp).alpha(pulse).clip(CircleShape).background(Pc.danger))
                Text(Voice.duration(seconds.toDouble()), Modifier.padding(horizontal = 10.dp), color = Pc.text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Waveform(history.toList().let { h -> List(42 - h.size) { 0.04f } + h }, 0f, Pc.accent, Pc.border, Modifier.weight(1f).height(34.dp))
                Spacer(Modifier.width(8.dp))
                RoundButton(Ic.stop, Pc.danger) { finish() }
            }
            "PREVIEW" -> {
                val f = file
                val uri = f?.let { Uri.fromFile(it).toString() }
                val playing by VoicePlayer.current.collectAsState()
                val position by VoicePlayer.position.collectAsState()
                val bars = remember(f) { runCatching { Voice.peaks(f!!.readBytes()) }.getOrNull() ?: List(48) { 0.2f } }
                IconAction(Ic.trash, "Discard", Pc.danger) { f?.delete(); close() }
                Box(Modifier.size(40.dp).clip(CircleShape).background(Pc.accentBg).clickable { uri?.let { VoicePlayer.toggle(it) } }, contentAlignment = Alignment.Center) { Ico(if (playing == uri) Ic.pause else Ic.play, Pc.accent, 20.dp) }
                Waveform(bars, if (playing == uri) position else 0f, Pc.accent, Pc.border, Modifier.weight(1f).height(34.dp).padding(horizontal = 10.dp))
                Text(Voice.duration(seconds.toDouble()), Modifier.padding(end = 8.dp), color = Pc.muted, fontSize = 13.sp)
                RoundButton(Ic.send, Pc.accentSolid) { f?.let { transfers()?.sendVoice(chat, it) }; close() }
            }
            else -> Text("Starting\u2026", Modifier.padding(12.dp), color = Pc.muted)
        }
    }
}

/** Vertical bars for a voice note. Bars up to [progress] (0..1) are drawn in the bright colour. */
@Composable
fun Waveform(bars: List<Float>, progress: Float, played: Color, idle: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        if (bars.isEmpty()) return@Canvas
        val slot = size.width / bars.size
        bars.forEachIndexed { i, peak ->
            val h = maxOf(3.dp.toPx(), peak.coerceIn(0f, 1f) * size.height)
            drawRoundRect(if (i < progress * bars.size) played else idle, Offset(i * slot + slot * 0.2f, (size.height - h) / 2), Size(slot * 0.6f, h), CornerRadius(slot * 0.3f))
        }
    }
}

@Composable
private fun RoundButton(icon: Int, bg: Color, click: () -> Unit) {
    Box(Modifier.padding(2.dp).size(46.dp).clip(CircleShape).background(bg).clickable(onClick = click), contentAlignment = Alignment.Center) { Ico(icon, Color.White, 22.dp) }
}

/** A voice note: play button, waveform drawn from the real samples, and its transfer state. */
@Composable
fun VoiceCard(t: Transfer) {
    val progress by TransferProgress.all.collectAsState()
    val playing by VoicePlayer.current.collectAsState()
    val position by VoicePlayer.position.collectAsState()
    val uri = t.saved.ifEmpty { t.source }
    val ready = t.state == "COMPLETED" && uri.isNotEmpty()
    val data by produceState<Pair<List<Float>, Double>?>(null, uri, ready) {
        value = if (!ready) null else withContext(Dispatchers.Default) {
            runCatching {
                val bytes = File(Uri.parse(uri).path!!).readBytes()
                Voice.peaks(bytes) to Voice.parse(bytes).duration
            }.getOrNull()
        }
    }
    // The sender can already play a note that is still going out.
    val local = t.out && uri.isNotEmpty()
    val bars = data?.first ?: List(48) { 0.15f }
    val isPlaying = playing == uri
    val shown = t.out && t.state != "COMPLETED" && t.state != "FAILED" && t.state != "CANCELLED"

    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (t.out) Alignment.End else Alignment.Start) {
        Column(Modifier.widthIn(max = 300.dp).clip(RoundedCornerShape(20.dp)).background(if (t.out) Pc.bubbleOut else Pc.bubbleIn).padding(horizontal = 12.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(46.dp).clip(CircleShape).background(Color.White).clickable(enabled = ready || local) { VoicePlayer.toggle(uri) }, contentAlignment = Alignment.Center) {
                    Ico(if (isPlaying) Ic.pause else Ic.play, if (t.out) Pc.bubbleOut else Pc.accentSolid, 22.dp)
                }
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Waveform(bars, if (isPlaying) position else 0f, Color.White, Color.White.copy(alpha = 0.3f), Modifier.fillMaxWidth().height(32.dp))
                    Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                        Ico(Ic.mic, Color.White.copy(alpha = 0.7f), 12.dp)
                        Text(data?.second?.let { Voice.duration(it) } ?: "Voice message", Modifier.padding(start = 4.dp), color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp)
                    }
                }
            }
            if (!ready || shown || t.error.isNotEmpty()) {
                Text(t.state.lowercase().replaceFirstChar { it.uppercase() } + if (t.error.isNotEmpty()) " · ${t.error}" else "", color = if (t.error.isNotEmpty()) Pc.danger else Pc.muted, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
                progress[t.id]?.let { p ->
                    LinearProgressIndicator(progress = { if (p.total > 0) p.done.toFloat() / p.total else 1f }, Modifier.fillMaxWidth().padding(top = 4.dp).height(3.dp), color = Color.White, trackColor = Color.White.copy(alpha = 0.2f))
                }
            }
            Row {
                if (!t.finished) TextButton({ transfers()?.cancel(t.id) }) { Text("Cancel", color = Pc.danger, fontSize = 12.sp) }
                if (t.out && (t.state == "FAILED" || t.state == "CANCELLED")) TextButton({ transfers()?.retry(t.id) }) { Text("Retry", color = Color.White, fontSize = 12.sp) }
                if (t.finished) TextButton({ transfers()?.remove(t.id) }) { Text("Remove", color = Pc.muted, fontSize = 12.sp) }
            }
        }
    }
}
