package com.megalan.android

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaPlayer
import android.net.Uri
import android.util.Size
import android.widget.MediaController
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

enum class MediaKind { IMAGE, VIDEO, AUDIO }

private val images = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif")
private val videos = setOf("mp4", "mkv", "webm", "3gp", "mov", "avi", "m4v")
private val audios = setOf("mp3", "m4a", "aac", "wav", "ogg", "opus", "flac", "amr")

fun mediaKindOf(name: String): MediaKind? = when (name.substringAfterLast('.', "").lowercase()) {
    in images -> MediaKind.IMAGE
    in videos -> MediaKind.VIDEO
    in audios -> MediaKind.AUDIO
    else -> null
}

/** Where the bytes are on this phone: the saved copy for received files, the original for sent ones. */
fun mediaUri(t: Transfer): Uri? {
    if (t.kind != "FILE" || t.voice) return null
    val s = if (t.out) t.source else t.saved
    if (s.isBlank()) return null
    if (!t.out && t.state != "COMPLETED") return null
    if (t.out && t.state in setOf("FAILED", "REJECTED", "CANCELLED")) return null
    return Uri.parse(s)
}

private suspend fun loadThumb(context: Context, uri: Uri, kind: MediaKind): Bitmap? = withContext(Dispatchers.IO) {
    runCatching {
        if (kind == MediaKind.IMAGE) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (bounds.outWidth / sample > 1000 || bounds.outHeight / sample > 1000) sample *= 2
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
        } else if (uri.scheme == "file") {
            android.media.ThumbnailUtils.createVideoThumbnail(File(uri.path!!), Size(720, 480), null)
        } else context.contentResolver.loadThumbnail(uri, Size(720, 480), null)
    }.getOrNull()
}

/** A picture or a video poster inside the chat. Tapping opens the picture in the viewer or plays the video. */
@Composable
fun MediaPreview(uri: Uri, kind: MediaKind, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val thumb by produceState<Bitmap?>(null, uri) { value = loadThumb(context, uri, kind) }
    var playing by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(10.dp)
    Box(modifier.fillMaxWidth().heightIn(min = 90.dp, max = 260.dp).clip(shape).background(Color.Black).clickable {
        if (kind == MediaKind.VIDEO) playing = true
        else runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, context.contentResolver.getType(uri) ?: "image/*")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }, contentAlignment = Alignment.Center) {
        val bmp = thumb
        if (bmp != null) Image(bmp.asImageBitmap(), null, Modifier.fillMaxWidth().heightIn(max = 260.dp), contentScale = if (kind == MediaKind.IMAGE) ContentScale.FillWidth else ContentScale.Crop)
        else Ico(if (kind == MediaKind.VIDEO) Ic.video else Ic.image, Pc.muted, 32.dp)
        if (kind == MediaKind.VIDEO) Box(Modifier.size(52.dp).clip(CircleShape).background(Color(0x99000000)), contentAlignment = Alignment.Center) { Ico(Ic.play, Color.White, 26.dp) }
    }
    if (playing) VideoDialog(uri) { playing = false }
}

@Composable
fun VideoDialog(uri: Uri, close: () -> Unit) {
    Dialog(close, DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            AndroidView(factory = { ctx ->
                VideoView(ctx).apply {
                    val controls = MediaController(ctx).also { it.setAnchorView(this) }
                    setMediaController(controls)
                    setVideoURI(uri)
                    setOnPreparedListener { start() }
                    setOnErrorListener { _, _, _ -> close(); true }
                }
            }, modifier = Modifier.fillMaxSize().align(Alignment.Center))
            IconAction(Ic.x, "Close", Color.White, onClick = close)
        }
    }
}

/** A small audio player: play or pause, a progress bar and the time left. */
@Composable
fun AudioPill(uri: Uri, title: String) {
    val context = LocalContext.current
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    var playing by remember { mutableStateOf(false) }
    var position by remember { mutableIntStateOf(0) }
    var length by remember { mutableIntStateOf(0) }
    DisposableEffect(uri) { onDispose { runCatching { player?.release() }; player = null } }
    LaunchedEffect(playing) {
        while (playing) {
            position = runCatching { player?.currentPosition ?: 0 }.getOrDefault(0)
            delay(250)
        }
    }
    fun toggle() {
        val p = player
        if (p == null) {
            val created = runCatching {
                MediaPlayer().apply {
                    setDataSource(context, uri); prepare()
                    setOnCompletionListener { playing = false; position = 0 }
                }
            }.getOrNull() ?: return
            player = created; length = created.duration; created.start(); playing = true
        } else if (playing) { p.pause(); playing = false } else { p.start(); playing = true }
    }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Pc.raised).padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(38.dp).clip(CircleShape).background(Pc.accentSolid).clickable { toggle() }, contentAlignment = Alignment.Center) {
            Ico(if (playing) Ic.pause else Ic.play, Color.White, 20.dp)
        }
        Column(Modifier.weight(1f).padding(start = 10.dp)) {
            OneLine(title, Pc.text, 13, FontWeight.Medium)
            LinearProgressIndicator(progress = { if (length > 0) position.toFloat() / length else 0f }, Modifier.fillMaxWidth().padding(top = 6.dp).height(3.dp).clip(CircleShape),
                color = Pc.accent, trackColor = Pc.border)
        }
        val left = if (length > 0) (length - position) / 1000 else 0
        Text(if (length > 0) "%d:%02d".format(left / 60, left % 60) else "", Modifier.padding(start = 8.dp), color = Pc.muted, fontSize = 11.sp)
    }
}
