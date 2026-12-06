package com.hipotv.player

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal const val HERO_PLAY = "hero/play"
internal const val HERO_BEGIN = "hero/begin"
internal const val HERO_FAVORITE = "hero/favorite"

/**
 * Which video the banner follows. The automatic pick is the starting point; once the remote rests
 * on a card for a moment the banner switches to it. The short wait keeps fast scrolling smooth.
 */
@Stable
internal class HeroState(private val scope: CoroutineScope) {
    /** Id of the card the banner has switched to, or null while the automatic pick is shown. */
    var followedId by mutableStateOf<String?>(null)
        private set
    private var job: Job? = null

    fun follow(video: Video) {
        job?.cancel()
        job = scope.launch {
            delay(FOLLOW_DELAY_MS)
            followedId = video.id
        }
    }

    companion object {
        const val FOLLOW_DELAY_MS = 380L
    }
}

/** The heading above the title, which says why this video is featured. */
internal fun heroLabel(reason: HeroReason?, following: Boolean) = when {
    following -> "HIGHLIGHTED"
    reason == HeroReason.RESUME -> "CONTINUE WATCHING"
    reason == HeroReason.LAST_PLAYED -> "RECENTLY PLAYED"
    reason == HeroReason.NEW -> "NEW IN YOUR LIBRARY"
    else -> "RECOMMENDED FOR YOU"
}

private val Ink = Color(0xFF070B14)

/**
 * Full-bleed artwork behind the top of the page: the video's frame with a slow zoom, a gradient
 * from the left for the text and a gradient into the page colour below. [dim] lowers it once rows
 * scroll over it. Switching videos cross-fades.
 */
@Composable
internal fun HeroBackdrop(video: Video?, dim: Float, modifier: Modifier = Modifier) {
    val shade by animateFloatAsState(dim, tween(HipoSettings.animMs(400)), label = "heroDim")
    Box(modifier.graphicsLayer { alpha = shade }) {
        Crossfade(targetState = video, animationSpec = tween(HipoSettings.animMs(450)), label = "heroArt") { v ->
            if (v != null) HeroArtwork(v, zoom = !HipoSettings.reducedMotion.value)
        }
        Box(
            Modifier.fillMaxSize().background(
                Brush.horizontalGradient(0f to Ink.copy(alpha = 0.92f), 0.5f to Ink.copy(alpha = 0.55f), 1f to Color.Transparent),
            ),
        )
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(0f to Ink.copy(alpha = 0.35f), 0.55f to Ink.copy(alpha = 0.25f), 1f to Ink),
            ),
        )
    }
}

@Composable
private fun HeroArtwork(video: Video, zoom: Boolean) {
    val scale = remember(video.id) { Animatable(1f) }
    // A very slow push-in. It is a graphics-layer transform, so it costs the GPU, not layout.
    LaunchedEffect(video.id, zoom) {
        if (zoom) scale.animateTo(1.07f, tween(16_000, easing = LinearEasing)) else scale.snapTo(1f)
    }
    Box(
        Modifier.fillMaxSize().graphicsLayer {
            scaleX = scale.value
            scaleY = scale.value
        },
    ) {
        // The small picture is usually cached and shows at once; the sharp one fades in over it.
        Thumbnail(video, Modifier.fillMaxSize())
        LargeThumbnail(video, Modifier.fillMaxSize())
    }
}

/** Text of the banner, kept apart from the buttons so a cross-fade can never take focus from a button. */
private data class HeroText(val label: String, val title: String, val meta: String, val progress: Float, val resume: String)

private fun heroText(video: Video, label: String): HeroText {
    val storage = if (video.volume == Rules.INTERNAL) "Internal storage" else "External: ${video.volume.uppercase()}"
    val meta = listOf(
        Rules.formatDuration(video.duration).takeIf { video.duration > 0 },
        Rules.resolutionLabel(video.width, video.height).takeIf { it.isNotEmpty() },
        storage,
    ).filterNotNull().joinToString("   •   ")
    val progress = if (video.position > 0 && video.duration > 0) {
        (video.position.toFloat() / video.duration).coerceIn(0f, 1f)
    } else {
        0f
    }
    val resume = if (progress > 0f) {
        "Resume at ${Rules.formatDuration(video.position)}  •  ${Rules.formatDuration(video.duration - video.position)} left"
    } else {
        ""
    }
    return HeroText(label, video.name.substringBeforeLast('.'), meta, progress, resume)
}

/** The banner's text and buttons, sitting at the bottom of a block [height] tall. */
@Composable
internal fun HeroContent(
    video: Video,
    label: String,
    height: Dp,
    compact: Boolean,
    memory: FocusMemory,
    onPlay: (StartMode) -> Unit,
    onFavorite: () -> Unit,
) {
    val resumable = video.position > 0
    // [height] is a minimum, not a fixed size. A fixed box was shorter than its own text and
    // buttons on a 1080p TV, so the buttons spilled out of it and sat under the next row.
    Box(Modifier.fillMaxWidth().heightIn(min = height)) {
        Column(
            Modifier.align(Alignment.BottomStart)
                .fillMaxWidth(if (compact) 1f else 0.58f)
                .padding(start = 8.dp, end = 8.dp, top = 12.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Crossfade(
                targetState = heroText(video, label),
                animationSpec = tween(HipoSettings.animMs(300)),
                label = "heroText",
            ) { text ->
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(text.label, color = Accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 2.sp)
                    Text(
                        text.title,
                        color = Color.White,
                        fontSize = if (compact) 24.sp else 38.sp,
                        lineHeight = if (compact) 28.sp else 44.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (text.meta.isNotEmpty()) Text(text.meta, color = Muted, fontSize = 14.sp, maxLines = 1)
                    if (text.progress > 0f) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Box(Modifier.width(180.dp).height(4.dp).clip(CircleShape).background(Color(0x33FFFFFF))) {
                                Box(Modifier.fillMaxWidth(text.progress).fillMaxHeight().background(Accent))
                            }
                            Text(text.resume, color = Muted, fontSize = 13.sp, maxLines = 1)
                        }
                    }
                }
            }
            // The three buttons are wider than the 58% text column. Without unbounded width the last one was
            // squeezed to a thin empty pill. The row now takes its natural width and may extend past the column.
            Row(
                Modifier.padding(top = 6.dp).wrapContentWidth(Alignment.Start, unbounded = true),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                HeroButton(
                    if (resumable) "Resume Watching" else "Play",
                    Icons.Filled.PlayArrow,
                    primary = true,
                    modifier = Modifier.remembered(memory, HERO_PLAY),
                ) { onPlay(StartMode.RESUME) }
                if (resumable && !compact) {
                    HeroButton(
                        "Play from Beginning",
                        Icons.Filled.Replay,
                        modifier = Modifier.remembered(memory, HERO_BEGIN),
                    ) { onPlay(StartMode.BEGINNING) }
                }
                HeroButton(
                    when {
                        compact -> "Favorite"
                        video.favorite -> "In Favorites"
                        else -> "Add to Favorites"
                    },
                    if (video.favorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                    active = video.favorite,
                    // Next to two wide buttons there is no room for a label; the heart alone always fits.
                    iconOnly = resumable && !compact,
                    modifier = Modifier.remembered(memory, HERO_FAVORITE),
                    onClick = onFavorite,
                )
            }
        }
    }
}

/** A pill button. The main one is filled with the accent; the rest are frosted. */
@Composable
private fun HeroButton(
    label: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    active: Boolean = false,
    iconOnly: Boolean = false,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        if (focused) 1.04f else 1f,
        tween(HipoSettings.animMs(150), easing = FastOutSlowInEasing),
        label = "heroButton",
    )
    val shape = CircleShape
    val fill = when {
        primary -> Accent
        // Solid dark fills keep the buttons readable over any artwork, bright or dark.
        focused -> Focused
        else -> Color(0xE60A111E)
    }
    val tint = when {
        primary -> Ink
        active -> Accent
        else -> Color.White
    }
    Row(
        modifier.onFocusChanged { focused = it.isFocused }
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .border(BorderStroke(2.5.dp, if (focused) (if (primary) Color.White else Accent) else Color.Transparent), shape)
            .clip(shape)
            .background(fill)
            .clickable(onClick = onClick)
            .padding(horizontal = if (iconOnly) 14.dp else 20.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(icon, contentDescription = if (iconOnly) label else null, tint = tint, modifier = Modifier.size(22.dp))
        if (!iconOnly) Text(label, color = tint, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}
