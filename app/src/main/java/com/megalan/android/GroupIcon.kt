package com.megalan.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.io.ByteArrayOutputStream

/** Round group picture: the group's icon when it has one, otherwise the users glyph. */
@Composable
fun GroupAvatar(icon: ByteArray, size: Dp = 44.dp) {
    val bmp = remember(icon) { if (icon.isEmpty()) null else runCatching { BitmapFactory.decodeByteArray(icon, 0, icon.size) }.getOrNull() }
    Box(Modifier.size(size).clip(CircleShape).background(Pc.accentBg).border(1.dp, Pc.border, CircleShape), contentAlignment = Alignment.Center) {
        if (bmp != null) Image(bmp.asImageBitmap(), null, Modifier.size(size), contentScale = ContentScale.Crop)
        else Ico(Ic.users, Pc.accent, size / 2)
    }
}

/** Picks a square crop of the chosen picture and shrinks it until it fits the 12,000-byte limit of the group protocol. */
fun makeGroupIcon(context: android.content.Context, uri: Uri): ByteArray? = runCatching {
    val src = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) } ?: return null
    val side = minOf(src.width, src.height)
    val square = Bitmap.createBitmap(src, (src.width - side) / 2, (src.height - side) / 2, side, side)
    for (px in intArrayOf(128, 96, 72, 56)) {
        val small = Bitmap.createScaledBitmap(square, px, px, true)
        for (q in intArrayOf(80, 65, 50, 35)) {
            val out = ByteArrayOutputStream()
            small.compress(Bitmap.CompressFormat.JPEG, q, out)
            if (out.size() <= 11_500) return out.toByteArray()
        }
    }
    null
}.getOrNull()
