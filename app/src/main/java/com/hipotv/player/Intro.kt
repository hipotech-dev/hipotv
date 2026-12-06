package com.hipotv.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.sin

/** Remembers, for this process, that the intro has had its turn, so it never replays on navigation or rotation. */
object Startup {
    @Volatile
    var consumed = false
}

private const val ICON_FRACTION = 0.31f

private fun seg(t: Float, from: Float, to: Float) = ((t - from) / (to - from)).coerceIn(0f, 1f)

private fun easeOut(x: Float) = 1f - (1f - x) * (1f - x) * (1f - x)

/**
 * The HipoTV intro: a glow wakes behind the icon, the icon pops in, the wordmark wipes out beside it,
 * a band of light sweeps across, and a thin line fills as the app hands over to the home screen.
 *
 * The home screen is already being built underneath, so nothing waits for this. Any button press
 * skips it. [onFinished] receives true when it was skipped.
 */
@Composable
fun StartupIntro(onFinished: (skipped: Boolean) -> Unit) {
    val total = if (HipoSettings.reducedMotion.value) 900 else 2700
    val t = remember { Animatable(0f) }
    var finished by remember { mutableStateOf(false) }
    val done by rememberUpdatedState(onFinished)
    val finish: (Boolean) -> Unit = { skipped ->
        if (!finished) {
            finished = true
            done(skipped)
        }
    }
    LaunchedEffect(Unit) {
        t.animateTo(1f, tween(total, easing = LinearEasing))
        finish(false)
    }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val logoWidth = (LocalConfiguration.current.screenWidthDp * 0.42f).coerceIn(220f, 560f).dp

    Box(
        Modifier.fillMaxSize()
            .graphicsLayer { alpha = 1f - seg(t.value, 0.93f, 1f) }
            .background(Backdrop)
            .drawBehind {
                val wake = seg(t.value, 0.04f, 0.4f)
                val breathe = 0.8f + 0.2f * sin(t.value * 14f)
                val radius = size.minDimension * 0.62f
                drawRect(
                    Brush.radialGradient(
                        listOf(Accent.copy(alpha = 0.26f * wake * breathe), Color.Transparent),
                        center = center,
                        radius = radius,
                    ),
                )
            }
            .focusRequester(focus)
            .onPreviewKeyEvent {
                if (it.type == KeyEventType.KeyDown) {
                    finish(true)
                    true
                } else {
                    false
                }
            }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { finish(true) },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Image(
                painter = painterResource(R.drawable.logo),
                contentDescription = "HipoTV",
                contentScale = ContentScale.FillWidth,
                modifier = Modifier.width(logoWidth)
                    .graphicsLayer {
                        val pop = easeOut(seg(t.value, 0.08f, 0.38f))
                        val s = 0.84f + 0.16f * pop
                        scaleX = s
                        scaleY = s
                        alpha = seg(t.value, 0.06f, 0.24f)
                        // Needed so the light sweep below paints only on the logo, not around it.
                        compositingStrategy = CompositingStrategy.Offscreen
                    }
                    .drawWithContent {
                        val reveal = ICON_FRACTION + (1f - ICON_FRACTION) * easeOut(seg(t.value, 0.34f, 0.64f))
                        clipRect(right = size.width * reveal) { this@drawWithContent.drawContent() }
                        val sweep = seg(t.value, 0.52f, 0.86f)
                        if (sweep > 0f && sweep < 1f) {
                            val band = size.width * 0.35f
                            val x = -band + (size.width + 2 * band) * sweep
                            drawRect(
                                Brush.linearGradient(
                                    listOf(Color.Transparent, Color.White.copy(alpha = 0.85f), Color.Transparent),
                                    start = Offset(x, 0f),
                                    end = Offset(x + band, size.height * 0.6f),
                                ),
                                blendMode = BlendMode.SrcAtop,
                            )
                        }
                    },
            )
            Spacer(Modifier.height(30.dp))
            Box(
                Modifier.width(180.dp).height(3.dp).drawBehind {
                    val shown = seg(t.value, 0.45f, 0.6f)
                    val round = CornerRadius(size.height / 2)
                    drawRoundRect(Color.White.copy(alpha = 0.12f * shown), cornerRadius = round)
                    drawRoundRect(
                        Accent.copy(alpha = shown),
                        size = Size(size.width * seg(t.value, 0.5f, 0.92f), size.height),
                        cornerRadius = round,
                    )
                },
            )
        }
        Text(
            "Press any button to skip",
            color = Faint,
            fontSize = 12.sp,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 28.dp)
                .graphicsLayer { alpha = seg(t.value, 0.2f, 0.4f) * (1f - seg(t.value, 0.8f, 0.92f)) },
        )
    }
}
