package com.megalan.android

import android.text.format.DateFormat
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Design tokens copied from the Windows app (ui/theme.py), so both apps look alike. */
object Pc {
    val bg = Color(0xFF0F1318)
    val panel = Color(0xFF151A21)
    val raised = Color(0xFF1B212A)
    val border = Color(0xFF262D38)
    val text = Color(0xFFE8EBF0)
    val muted = Color(0xFF9AA3B2)
    val accent = Color(0xFF3B82F6)
    val accentSolid = Color(0xFF2563EB)
    val accentBg = Color(0xFF101C30)
    val bubbleOut = Color(0xFF1D4A8A)
    val bubbleIn = Color(0xFF222A35)
    val card = Color(0xFF171C24)
    val danger = Color(0xFFE5534B)
    val dangerBg = Color(0xFF2A1717)
    val ok = Color(0xFF3FB950)
    val okBg = Color(0xFF12281A)
    val warn = Color(0xFFD97706)
    val lightSquare = Color(0xFFECDCBC)
    val darkSquare = Color(0xFF9C7650)

    /** Sender-name colours used in group chats. */
    val names = listOf(0xFFE9A23B, 0xFF5FB3B3, 0xFFC678DD, 0xFF7FC97F, 0xFFE06C75, 0xFF61AFEF, 0xFFD19A66, 0xFF56B6C2).map { Color(it) }
    fun nameColor(id: String): Color = names[(id.hashCode() and 0x7fffffff) % names.size]
}

private val MegaScheme = darkColorScheme(
    primary = Pc.accent, onPrimary = Color.White,
    primaryContainer = Pc.accentBg, onPrimaryContainer = Pc.accent,
    secondary = Pc.accent, background = Pc.bg, onBackground = Pc.text,
    surface = Pc.panel, onSurface = Pc.text, surfaceVariant = Pc.raised, onSurfaceVariant = Pc.muted,
    surfaceContainer = Pc.panel, surfaceContainerHigh = Pc.raised, surfaceContainerHighest = Pc.raised,
    outline = Pc.border, outlineVariant = Pc.border, error = Pc.danger
)

@Composable
fun MegaLANTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = MegaScheme, content = content)
}

/** A stroke icon from the shared set. */
@Composable
fun Ico(res: Int, tint: Color = Pc.muted, size: Dp = 22.dp, modifier: Modifier = Modifier) {
    Image(painterResource(res), null, modifier.size(size), colorFilter = ColorFilter.tint(tint))
}

@Composable
fun IconAction(res: Int, label: String, tint: Color = Pc.muted, enabled: Boolean = true, onClick: () -> Unit) {
    Box(Modifier.size(44.dp).clip(CircleShape).clickable(enabled = enabled, onClickLabel = label, onClick = onClick), contentAlignment = Alignment.Center) {
        Ico(res, if (enabled) tint else Pc.border, 22.dp)
    }
}

/** Round avatar with the person's initial, tinted by id like the group sender names. */
@Composable
fun Avatar(name: String, id: String = name, size: Dp = 44.dp, online: Boolean? = null, self: Boolean = false) {
    val kinds by Platforms.map.collectAsState()
    val kind = if (!self && size >= 32.dp) kinds[id]?.takeIf { it == "android" || it == "pc" } else null
    Box(Modifier.size(size)) {
        Box(Modifier.fillMaxSize().clip(CircleShape).background(if (self) Pc.accentSolid else Pc.accentBg).border(1.dp, if (self) Pc.accentSolid else Pc.border, CircleShape), contentAlignment = Alignment.Center) {
            if (self) Ico(Ic.bookmark, Color.White, size * 0.5f)
            else Text(name.trim().take(1).uppercase().ifBlank { "?" }, color = Pc.accent, fontWeight = FontWeight.Bold, fontSize = (size.value * 0.4f).sp)
        }
        // A small badge tells a phone from a PC at a glance.
        if (kind != null) Box(Modifier.align(Alignment.TopEnd).size(size * 0.38f).clip(CircleShape).background(Pc.raised).border(1.dp, Pc.border, CircleShape), contentAlignment = Alignment.Center) {
            Ico(if (kind == "pc") Ic.monitor else Ic.smartphone, Pc.accent, size * 0.22f)
        }
        if (online != null) Box(Modifier.align(Alignment.BottomEnd).size(size * 0.3f).clip(CircleShape).background(Pc.bg).padding(2.dp).clip(CircleShape).background(if (online) Pc.ok else Pc.border))
    }
}

@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
fun CardBox(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, onLongClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    val base = modifier.fillMaxWidth().clip(shape).background(Pc.card).border(1.dp, Pc.border, shape)
    Column(if (onClick != null) base.combinedClickable(onClick = onClick, onLongClick = onLongClick) else base, content = content)
}

@Composable
fun PageTitle(title: String, subtitle: String? = null, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, color = Pc.text, fontSize = 26.sp, fontWeight = FontWeight.SemiBold)
            if (subtitle != null) Text(subtitle, color = Pc.muted, fontSize = 13.sp)
        }
        trailing()
    }
}

@Composable
fun SectionTitle(title: String, action: String? = null, onAction: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title.uppercase(), Modifier.weight(1f), color = Pc.muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.sp)
        if (action != null && onAction != null) Text(action, color = Pc.accent, fontSize = 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.clickable(onClick = onAction).padding(4.dp))
    }
}

@Composable
fun Note(title: String, detail: String, icon: Int = Ic.info) {
    CardBox { Row(Modifier.padding(14.dp), verticalAlignment = Alignment.Top) {
        Ico(icon, Pc.muted, 20.dp, Modifier.padding(top = 2.dp))
        Column(Modifier.padding(start = 12.dp)) { Text(title, color = Pc.text, fontWeight = FontWeight.SemiBold, fontSize = 14.sp); Text(detail, color = Pc.muted, fontSize = 13.sp) }
    } }
}

/** The standing reminder about networks, shown where people connect. */
@Composable
fun TrustedNetworksWarning(modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color(0xFF2B2110)).padding(12.dp), verticalAlignment = Alignment.Top) {
        Ico(Ic.alert, Pc.warn, 18.dp, Modifier.padding(top = 1.dp))
        Column(Modifier.padding(start = 10.dp)) {
            Text("Only connect to trusted networks", color = Pc.warn, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            Text("Anyone on the same Wi-Fi can see that MegaLAN is running and send you a contact request. Avoid public or shared Wi-Fi, and only accept people you know.", color = Pc.muted, fontSize = 12.sp)
        }
    }
}

@Composable
fun Pill(text: String, color: Color = Pc.ok, bg: Color = Pc.okBg) {
    Box(Modifier.clip(CircleShape).background(bg).padding(horizontal = 10.dp, vertical = 4.dp)) { Text(text, color = color, fontSize = 12.sp, fontWeight = FontWeight.Medium) }
}

@Composable
fun CountBadge(n: Int) {
    Box(Modifier.defaultMinSize(minWidth = 22.dp, minHeight = 22.dp).clip(CircleShape).background(Pc.accentSolid).padding(horizontal = 6.dp), contentAlignment = Alignment.Center) {
        Text(if (n > 99) "99+" else n.toString(), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun PrimaryButton(text: String, icon: Int? = null, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick, modifier.heightIn(min = 46.dp), enabled = enabled, shape = RoundedCornerShape(10.dp),
        colors = ButtonDefaults.buttonColors(containerColor = Pc.accentSolid, contentColor = Color.White, disabledContainerColor = Pc.raised, disabledContentColor = Pc.muted)) {
        if (icon != null) { Ico(icon, if (enabled) Color.White else Pc.muted, 18.dp); Spacer(Modifier.width(8.dp)) }
        Text(text, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun SoftButton(text: String, icon: Int? = null, modifier: Modifier = Modifier, danger: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(onClick, modifier.heightIn(min = 44.dp), enabled = enabled, shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, if (danger) Pc.danger.copy(alpha = 0.5f) else Pc.border),
        colors = ButtonDefaults.outlinedButtonColors(containerColor = Pc.raised, contentColor = if (danger) Pc.danger else Pc.text, disabledContentColor = Pc.muted)) {
        if (icon != null) { Ico(icon, if (danger) Pc.danger else Pc.muted, 18.dp); Spacer(Modifier.width(8.dp)) }
        Text(text)
    }
}

@Composable
fun clock(time: Long): String { val c = LocalContext.current; return remember(time) { DateFormat.getTimeFormat(c).format(time) } }

@Composable
fun OneLine(text: String, color: Color = Pc.text, size: Int = 15, weight: FontWeight = FontWeight.Normal, modifier: Modifier = Modifier) =
    Text(text, modifier, color = color, fontSize = size.sp, fontWeight = weight, maxLines = 1, overflow = TextOverflow.Ellipsis)

/** Icon for a file kind, same names as the Windows file cards. */
fun kindIcon(kind: String, name: String): Int = when {
    kind == "FOLDER" -> Ic.folder
    name.substringAfterLast('.', "").lowercase() in setOf("png", "jpg", "jpeg", "gif", "webp", "bmp") -> Ic.image
    name.substringAfterLast('.', "").lowercase() in setOf("mp4", "mkv", "mov", "avi", "webm") -> Ic.video
    name.substringAfterLast('.', "").lowercase() in setOf("mp3", "wav", "ogg", "m4a", "flac") -> Ic.audio
    name.substringAfterLast('.', "").lowercase() in setOf("zip", "rar", "7z", "tar", "gz") -> Ic.archive
    name.substringAfterLast('.', "").lowercase() == "pdf" -> Ic.pdf
    else -> Ic.file
}
