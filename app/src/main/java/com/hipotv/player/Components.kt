package com.hipotv.player

import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage

val Accent = Color(0xFFFFB020)
val Backdrop = Color(0xFF121317)
val Panel = Color(0xFF1C1E24)
val Focused = Color(0xFF353945)
val Muted = Color(0xFFA6A9B2)

@Composable
fun HipoTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Accent,
            onPrimary = Backdrop,
            secondary = Accent,
            secondaryContainer = Focused,
            background = Backdrop,
            surface = Panel,
            onBackground = Color.White,
            onSurface = Color.White,
            onSurfaceVariant = Muted,
        ),
        content = content,
    )
}

/** Makes the remote's focus position obvious on a TV. */
@Composable
fun Modifier.tvClickable(onClick: () -> Unit): Modifier {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(10.dp)
    return onFocusChanged { focused = it.isFocused }
        .border(BorderStroke(3.dp, if (focused) Accent else Color.Transparent), shape)
        .clip(shape)
        .background(if (focused) Focused else Panel)
        .clickable(onClick = onClick)
}

@Composable
fun Chip(text: String, modifier: Modifier = Modifier, active: Boolean = false, onClick: () -> Unit) {
    Text(
        text,
        color = if (active) Accent else Color.White,
        fontSize = 16.sp,
        modifier = modifier.tvClickable(onClick).padding(horizontal = 16.dp, vertical = 10.dp),
    )
}

@Composable
fun VideoCard(video: Video, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Column(modifier.tvClickable(onClick).padding(6.dp)) {
        AsyncImage(
            model = Uri.parse(video.uri),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black),
        )
        if (video.position > 0 && video.duration > 0) {
            val watched = (video.position.toFloat() / video.duration).coerceIn(0f, 1f)
            LinearProgressIndicator(progress = { watched }, modifier = Modifier.fillMaxWidth())
        }
        Text(video.name, fontSize = 16.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val flags = (if (video.favorite) "  ★" else "") + (if (video.watched) "  Watched" else "")
        val place = if (video.volume == Rules.INTERNAL) "Internal" else "External"
        Text("${Rules.formatDuration(video.duration)}  $place$flags", fontSize = 13.sp, color = Color.Gray)
    }
}

/** Icon over a short label. The primary action is filled amber. */
@Composable
fun ActionButton(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    active: Boolean = false,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    val ring = when {
        !focused -> Color.Transparent
        primary -> Color.White
        else -> Accent
    }
    val fill = when {
        primary -> Accent
        focused -> Focused
        else -> Color.Transparent
    }
    val tint = when {
        primary -> Backdrop
        active -> Accent
        else -> Color.White
    }
    Column(
        modifier.onFocusChanged { focused = it.isFocused }
            .border(BorderStroke(3.dp, ring), shape)
            .clip(shape)
            .background(fill)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(28.dp))
        Text(label, color = tint, fontSize = 13.sp, maxLines = 1)
    }
}

/** Round icon-only control. [onFocus] reports focus so the screen can show a label and restore it. */
@Composable
fun IconControl(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    enabled: Boolean = true,
    primary: Boolean = false,
    onFocus: () -> Unit = {},
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val tint = when {
        primary -> Backdrop
        active -> Accent
        enabled -> Color(0xFFE4E5E9)
        else -> Color(0xFF6B6E77)
    }
    Box(
        modifier.size(if (primary) 76.dp else 52.dp)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocus()
            }
            .border(BorderStroke(3.dp, if (focused) Accent else Color.Transparent), CircleShape)
            .padding(if (primary) 6.dp else 0.dp)
            .clip(CircleShape)
            .background(if (primary) Accent else if (focused) Focused else Color.Transparent)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(if (primary) 40.dp else 28.dp))
    }
}
