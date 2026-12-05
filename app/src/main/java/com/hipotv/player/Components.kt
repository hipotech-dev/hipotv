package com.hipotv.player

import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.LinearEasing
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.LocalConfiguration
import java.io.File
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest

val Accent = Color(0xFFFFB020)
val Backdrop = Color(0xFF090D16)
val Secondary = Color(0xFF101827)
val NavBackground = Color(0xFF111A2A)
val Panel = Color(0xFF182338)
val Focused = Color(0xFF24324D)
val Muted = Color(0xFFA7B1C2)
val Faint = Color(0xFF718096)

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

/** Makes the remote's focus position obvious on a TV: gold outline and a slight lift. */
@Composable
fun Modifier.tvClickable(scale: Float = 1f, fill: Color = Panel, onClick: () -> Unit): Modifier {
    var focused by remember { mutableStateOf(false) }
    val size by animateFloatAsState(if (focused) scale else 1f, label = "focus")
    val shape = RoundedCornerShape(12.dp)
    return onFocusChanged { focused = it.isFocused }
        .graphicsLayer {
            scaleX = size
            scaleY = size
        }
        .border(BorderStroke(2.dp, if (focused) Accent else Color.Transparent), shape)
        .clip(shape)
        .background(if (focused) Focused else fill)
        .clickable(onClick = onClick)
}

@Composable
fun Chip(text: String, modifier: Modifier = Modifier, active: Boolean = false, onClick: () -> Unit) {
    Text(
        text,
        color = if (active) Accent else Color.White,
        fontSize = 14.sp,
        modifier = modifier.tvClickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp),
    )
}

/** Phones held upright. TVs and landscape screens get the wide layout. */
@Composable
fun isCompact(): Boolean = LocalConfiguration.current.screenWidthDp < 600

/** A light band that sweeps across a placeholder while something loads. */
@Composable
fun Modifier.shimmer(): Modifier {
    val transition = rememberInfiniteTransition(label = "shimmer")
    val at by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1100, easing = LinearEasing)),
        label = "shimmer",
    )
    // The value is read while drawing, so the animation does not recompose anything.
    return drawBehind {
        val start = -size.width + 2 * size.width * at
        drawRect(Brush.horizontalGradient(listOf(Panel, Focused, Panel), start, start + size.width))
    }
}

/** A frame from the middle of the video, over a placeholder or fallback artwork. */
@Composable
fun Thumbnail(video: Video, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var picture by remember(video.id, video.size) { mutableStateOf<File?>(null) }
    var failed by remember(video.id, video.size) { mutableStateOf(false) }
    LaunchedEffect(video.id, video.size) {
        val made = ThumbnailStore.get(context, video)
        if (made == null) failed = true else picture = made
    }
    Box(
        modifier.background(Brush.linearGradient(listOf(Focused, Secondary))),
        contentAlignment = Alignment.Center,
    ) {
        if (picture == null && !failed) {
            Box(Modifier.fillMaxSize().shimmer())
        } else {
            Icon(Icons.Filled.Movie, contentDescription = null, tint = Faint, modifier = Modifier.size(32.dp))
        }
        picture?.let {
            AsyncImage(
                model = ImageRequest.Builder(context).data(it).crossfade(true).build(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** Card-shaped placeholders shown while the library is being read. */
@Composable
fun SkeletonGrid() {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(if (isCompact()) 150.dp else 196.dp),
        contentPadding = PaddingValues(8.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        items(8) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp)).shimmer())
                Box(Modifier.fillMaxWidth(0.8f).height(14.dp).clip(RoundedCornerShape(4.dp)).shimmer())
                Box(Modifier.fillMaxWidth(0.5f).height(12.dp).clip(RoundedCornerShape(4.dp)).shimmer())
            }
        }
    }
}

private fun storageLabel(video: Video) = if (video.volume == Rules.INTERNAL) "Internal" else "External"

private fun detail(video: Video): String {
    val progress = when {
        video.position > 0 && video.duration > video.position ->
            "${Rules.formatDuration(video.duration - video.position)} left"
        video.watched -> "Watched"
        else -> ""
    }
    return listOf(storageLabel(video), progress).filter { it.isNotEmpty() }.joinToString("  •  ")
}

@Composable
private fun Progress(video: Video, modifier: Modifier) {
    if (video.position <= 0 || video.duration <= 0) return
    val fraction = (video.position.toFloat() / video.duration).coerceIn(0f, 1f)
    Box(modifier.height(4.dp).background(Color(0x99000000))) {
        Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(Accent))
    }
}

@Composable
fun VideoCard(video: Video, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Column(modifier.tvClickable(scale = 1.05f, onClick = onClick)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
            Thumbnail(video, Modifier.fillMaxSize())
            if (video.favorite) {
                Icon(
                    Icons.Filled.Favorite,
                    contentDescription = "Favorite",
                    tint = Accent,
                    modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).size(18.dp),
                )
            }
            if (video.duration > 0) {
                Text(
                    Rules.formatDuration(video.duration),
                    color = Color.White,
                    fontSize = 12.sp,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp)
                        .background(Color(0xCC000000), RoundedCornerShape(4.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
            Progress(video, Modifier.align(Alignment.BottomStart).fillMaxWidth())
        }
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Text(
                video.name.substringBeforeLast('.'),
                fontSize = 14.sp,
                lineHeight = 18.sp,
                fontWeight = FontWeight.Medium,
                color = Color.White,
                minLines = 2,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(detail(video), fontSize = 12.sp, color = Faint, maxLines = 1)
        }
    }
}

/** The list-view form of a video. */
@Composable
fun VideoRow(video: Video, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(
        modifier.fillMaxWidth().tvClickable(onClick = onClick).padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.width(128.dp).height(72.dp).clip(RoundedCornerShape(8.dp))) {
            Thumbnail(video, Modifier.fillMaxSize())
            Progress(video, Modifier.align(Alignment.BottomStart).fillMaxWidth())
        }
        Column(Modifier.weight(1f)) {
            Text(video.name, color = Color.White, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${detail(video)}  •  /${video.folder}", color = Faint, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(Rules.formatDuration(video.duration), color = Muted, fontSize = 13.sp)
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
