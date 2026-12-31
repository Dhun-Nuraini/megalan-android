package com.megalan.android

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Message text with tappable web links. Tapping never opens anything by itself: it goes through [LinkOpener]. */
@Composable
fun LinkText(text: String, color: Color, fontSize: TextUnit, lineHeight: TextUnit, linkColor: Color = Color(0xFF9CC9FF)) {
    val context = LocalContext.current
    val shown = remember(text) { Links.clean(text) }
    val annotated = remember(shown, linkColor) {
        buildAnnotatedString {
            var last = 0
            for (l in Links.find(shown)) {
                append(shown.substring(last, l.start))
                withLink(LinkAnnotation.Clickable("link", TextLinkStyles(SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline, fontWeight = FontWeight.Medium))) { LinkOpener.request(context, l.url) }) { append(l.text) }
                last = l.end
            }
            append(shown.substring(last))
        }
    }
    Text(annotated, color = color, fontSize = fontSize, lineHeight = lineHeight)
}

/** "Open this link?" with the real address, warnings, and a choice to always open a site. */
@Composable
fun LinkConfirmDialog() {
    val a by LinkOpener.pending.collectAsState()
    val item = a ?: return
    val context = LocalContext.current
    val bad = item.suspicious.isNotEmpty()
    var always by remember(item) { mutableStateOf(false) }
    val close = { LinkOpener.pending.value = null }
    AlertDialog(
        onDismissRequest = close, containerColor = Pc.panel,
        title = { Text(if (bad) "This link looks suspicious" else "Open this link?", color = if (bad) Pc.danger else Pc.text) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("The link goes to", color = Pc.muted, fontSize = 12.sp)
            Text(item.asciiHost, color = Pc.text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
            Text(item.url.take(300) + if (item.url.length > 300) "\u2026" else "", color = Pc.muted, fontSize = 12.sp)
            for (r in item.suspicious) WarnBox(r, Pc.danger, Color(0xFF2B1416))
            for (r in item.notes) WarnBox(r, Pc.warn, Color(0xFF2B2110))
            if (bad) Text("Do not enter passwords, codes or payment details on a site you were sent like this.", color = Pc.muted, fontSize = 12.sp)
            else Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { always = !always }, verticalAlignment = Alignment.CenterVertically) {
                Checkbox(always, { always = it }); Text("Always open links from ${item.asciiHost}", color = Pc.text, fontSize = 13.sp)
            }
        } },
        confirmButton = { TextButton({ if (always && !bad) Links.trust(context, item.asciiHost); Links.open(context, item.url); close() }) { Text(if (bad) "Open anyway" else "Open", color = if (bad) Pc.danger else Pc.accent) } },
        dismissButton = { Row {
            TextButton({ (context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("link", item.url)); close() }) { Text("Copy link", color = Pc.muted) }
            TextButton(close) { Text("Cancel", color = Pc.text, fontWeight = FontWeight.SemiBold) }
        } },
    )
}

@Composable
private fun WarnBox(text: String, color: Color, bg: Color) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(bg).padding(10.dp), verticalAlignment = Alignment.Top) {
        Ico(Ic.info, color, 16.dp); Text(text, Modifier.padding(start = 8.dp), color = color, fontSize = 12.5.sp)
    }
}
