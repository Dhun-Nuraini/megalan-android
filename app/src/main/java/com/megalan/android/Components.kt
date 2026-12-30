package com.megalan.android

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** A small rounded square with an icon in it, used to tell settings and actions apart at a glance. */
@Composable
fun IconChip(icon: Int, tint: Color = Pc.accent, bg: Color = Pc.accentBg, size: Dp = 36.dp) {
    Box(Modifier.size(size).clip(RoundedCornerShape(size * 0.3f)).background(bg), contentAlignment = Alignment.Center) { Ico(icon, tint, size * 0.55f) }
}

/** Rounded search field with a magnifier. */
@Composable
fun SearchPill(value: String, change: (String) -> Unit, hint: String) {
    OutlinedTextField(value, change, Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(28.dp),
        placeholder = { Text(hint, color = Pc.muted, fontSize = 14.sp) },
        leadingIcon = { Ico(Ic.search, Pc.muted, 20.dp) },
        trailingIcon = { if (value.isNotEmpty()) IconAction(Ic.x, "Clear", Pc.muted) { change("") } },
        colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Pc.accent, unfocusedBorderColor = Color.Transparent, focusedContainerColor = Pc.raised, unfocusedContainerColor = Pc.raised, cursorColor = Pc.accent))
}

/** Section heading with a count, e.g. "PEOPLE  12". */
@Composable
fun CountHeader(title: String, count: Int? = null) {
    Row(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 6.dp, start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title.uppercase(), color = Pc.muted, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.2.sp)
        if (count != null && count > 0) Text("$count", Modifier.padding(start = 8.dp).clip(RoundedCornerShape(10.dp)).background(Pc.raised).padding(horizontal = 7.dp, vertical = 1.dp), color = Pc.muted, fontSize = 11.sp)
    }
}

/** A tinted panel with a gradient wash, used for the profile and group headers. */
@Composable
fun HeroCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Column(modifier.fillMaxWidth().clip(shape).background(Brush.verticalGradient(listOf(Color(0xFF16284A), Pc.card))).border(1.dp, Pc.border, shape).padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally, content = content)
}

@Composable
fun StatPill(icon: Int, text: String, tint: Color = Pc.accent) {
    Row(Modifier.clip(CircleShape).background(Pc.raised).padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Ico(icon, tint, 14.dp); Spacer(Modifier.width(6.dp)); Text(text, color = Pc.text, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    }
}
