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
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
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
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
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

/** The HipoTV accent. Gold by default; Settings can change it, so this is read, not stored. */
val Accent: Color get() = HipoSettings.accentColor
val Backdrop = Color(0xFF070B14)
val Secondary = Color(0xFF0D1524)
val NavBackground = Color(0xFF0A111E)
val Panel = Color(0xFF121D32)
val Focused = Color(0xFF1E2E4C)
val Muted = Color(0xFFA9B4C8)
val Faint = Color(0xFF74839B)

/** One corner radius for cards, buttons and panels keeps the whole app feeling like one product. */
val CardShape = RoundedCornerShape(14.dp)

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

/** Makes the remote's focus position obvious on a TV: gold outline, a slight lift and a soft glow. */
@Composable
fun Modifier.tvClickable(scale: Float = 1f, fill: Color = Panel, onClick: () -> Unit): Modifier {
    var focused by remember { mutableStateOf(false) }
    val ms = HipoSettings.animMs(160)
    val size by animateFloatAsState(if (focused) scale else 1f, tween(ms, easing = FastOutSlowInEasing), label = "focus")
    val glow by animateDpAsState(if (focused && scale > 1f) 16.dp else 0.dp, tween(ms), label = "glow")
    return onFocusChanged { focused = it.isFocused }
        .graphicsLayer {
            scaleX = size
            scaleY = size
        }
        .shadow(glow, CardShape, ambientColor = Accent, spotColor = Accent)
        .border(BorderStroke(2.dp, if (focused) Accent else Color.Transparent), CardShape)
        .clip(CardShape)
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

/** Width of a card in a horizontal row. Compact cards fit more on screen; spacious ones read from further away. */
@Composable
fun rowCardWidth(): Dp = when {
    isCompact() -> 172.dp
    HipoSettings.compactCards.value -> 196.dp
    else -> 244.dp
}

/** Smallest card width in a grid, which decides how many columns fit. */
@Composable
fun gridCardMin(): Dp = when {
    isCompact() -> 150.dp
    HipoSettings.compactCards.value -> 176.dp
    else -> 216.dp
}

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

/**
 * A sharper frame for big artwork such as the hero banner. It draws nothing until the picture is
 * ready, so it can sit over [Thumbnail], which appears at once, and fade in on top of it.
 */
@Composable
fun LargeThumbnail(video: Video, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var picture by remember(video.id, video.size) { mutableStateOf<File?>(null) }
    LaunchedEffect(video.id, video.size) { picture = ThumbnailStore.get(context, video, large = true) }
    picture?.let {
        AsyncImage(
            model = ImageRequest.Builder(context).data(it).crossfade(HipoSettings.animMs(500)).build(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier,
        )
    }
}

/** Card-shaped placeholders shown while the library is being read. */
@Composable
fun SkeletonGrid() {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(gridCardMin()),
        contentPadding = PaddingValues(8.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        items(8) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(CardShape).shimmer())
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

/**
 * A video in a row or grid. On focus it lifts, glows and shows more detail; after a short pause a
 * muted preview starts in place of the still, if [preview] is given and the device can play it.
 * [onFocusVideo] lets a screen react to what the remote is resting on, for example the hero banner.
 */
@Composable
fun VideoCard(
    video: Video,
    modifier: Modifier = Modifier,
    preview: HoverPreview? = null,
    onFocusVideo: ((Video) -> Unit)? = null,
    onFavorite: ((Video) -> Unit)? = null,
    /** Smaller text and padding, for dense lists such as search results. */
    dense: Boolean = false,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val hold = remember { OkHoldGesture() }
    val ms = HipoSettings.animMs(180)
    val lift by animateFloatAsState(if (focused) 1.08f else 1f, tween(ms, easing = FastOutSlowInEasing), label = "lift")
    val glow by animateDpAsState(if (focused) 20.dp else 0.dp, tween(ms), label = "glow")
    // A card that scrolls away while focused must not leave its preview running.
    DisposableEffect(video.id, preview) { onDispose { preview?.onBlur(video.id) } }
    val previewing = preview != null && preview.activeId == video.id
    val previewShown = previewing && preview != null && preview.ready
    // When no real preview can play, a slow zoom on the still stands in for it.
    val zoomOn = focused && !previewShown && HipoSettings.previewAutoplay.value && !HipoSettings.reducedMotion.value
    val zoom by animateFloatAsState(
        if (zoomOn) 1.1f else 1f,
        tween(if (zoomOn) 7000 else 300, easing = LinearEasing),
        label = "zoom",
    )
    Column(
        modifier
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) {
                    preview?.onFocus(video)
                    onFocusVideo?.invoke(video)
                } else {
                    preview?.onBlur(video.id)
                }
            }
            .onPreviewKeyEvent { e ->
                // A remote has no hover or right-click: holding OK is the favorite shortcut.
                val ok = e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter
                if (onFavorite == null || !ok) return@onPreviewKeyEvent false
                if (e.type == KeyEventType.KeyDown) {
                    val native = e.nativeKeyEvent
                    when (hold.onDown(native.repeatCount, native.eventTime - native.downTime)) {
                        HoldResult.TRIGGER -> { onFavorite(video); true }
                        HoldResult.CONSUME -> true
                        HoldResult.PASS -> false
                    }
                } else {
                    e.type == KeyEventType.KeyUp && hold.onUp()
                }
            }
            .graphicsLayer {
                scaleX = lift
                scaleY = lift
            }
            .shadow(glow, CardShape, ambientColor = Accent, spotColor = Accent)
            .border(BorderStroke(2.5.dp, if (focused) Accent else Color.Transparent), CardShape)
            .clip(CardShape)
            .background(if (focused) Focused else Panel)
            .clickable {
                // The preview, its timers and its audio end before the player or popup opens.
                preview?.onOpen(video.id)
                onClick()
            },
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
            Thumbnail(
                video,
                Modifier.fillMaxSize().graphicsLayer {
                    scaleX = zoom
                    scaleY = zoom
                },
            )
            if (previewing && preview != null) PreviewSurface(preview, Modifier.fillMaxSize())
            // Keeps the title legible over any picture.
            Box(
                Modifier.align(Alignment.BottomStart).fillMaxWidth().height(44.dp)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xB3000000)))),
            )
            if (focused && !previewShown) {
                Icon(
                    Icons.Filled.PlayArrow,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.align(Alignment.Center).size(44.dp)
                        .background(Color(0x99000000), CircleShape).padding(8.dp),
                )
            }
            // Always drawn, last of the overlays, so no gradient or picture can cover it: outline when it
            // is not a favorite, filled when it is. It sits inside the card, so the card's clip never cuts it.
            FavoriteBadge(video.favorite, focused, Modifier.align(Alignment.TopEnd).padding(8.dp))
            if (video.duration > 0) {
                Text(
                    Rules.formatDuration(video.duration),
                    color = Color.White,
                    fontSize = 12.sp,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(horizontal = 8.dp, vertical = 8.dp)
                        .background(Color(0xCC000000), RoundedCornerShape(4.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
            Progress(video, Modifier.align(Alignment.BottomStart).fillMaxWidth())
        }
        Column(Modifier.padding(horizontal = if (dense) 8.dp else 10.dp, vertical = if (dense) 6.dp else 8.dp)) {
            Text(
                video.name.substringBeforeLast('.'),
                fontSize = if (dense) 12.sp else 14.sp,
                lineHeight = if (dense) 15.sp else 18.sp,
                fontWeight = FontWeight.Medium,
                color = Color.White,
                minLines = 2,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                // The hint is only shown on the focused card, where it is actionable.
                if (focused && onFavorite != null) {
                    if (video.favorite) "Hold OK to remove favorite" else "Hold OK to add favorite"
                } else {
                    detail(video)
                },
                fontSize = if (dense) 10.sp else 12.sp,
                color = if (focused) Muted else Faint,
                maxLines = 1,
            )
        }
    }
}

/**
 * The favorite heart on a video. It is a state display that is always visible: an outline on a dark disc
 * when the video is not a favorite, a filled heart on the accent color when it is. A focused card gets a
 * brighter ring. Toggling is done on the card itself (hold OK) or in the details popup.
 */
@Composable
internal fun FavoriteBadge(favorite: Boolean, cardFocused: Boolean, modifier: Modifier = Modifier, size: Dp = 32.dp) {
    val ring = when {
        favorite -> Color.White
        cardFocused -> Accent
        else -> Color(0x99FFFFFF)
    }
    Box(
        modifier.size(size)
            .background(if (favorite) Accent else Color(if (cardFocused) 0xF2000000 else 0xB3000000), CircleShape)
            .border(BorderStroke(if (cardFocused) 2.dp else 1.dp, ring), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            if (favorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
            contentDescription = if (favorite) "In favorites" else "Not a favorite",
            tint = if (favorite) Backdrop else Color.White,
            modifier = Modifier.size(size * 0.62f),
        )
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
            FavoriteBadge(video.favorite, false, Modifier.align(Alignment.TopEnd).padding(4.dp), size = 24.dp)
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
