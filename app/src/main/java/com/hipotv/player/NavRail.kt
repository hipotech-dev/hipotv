package com.hipotv.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Width of the rail when only icons show, and when labels are showing. */
internal val RAIL_CLOSED = 76.dp
internal val RAIL_OPEN = 252.dp

internal enum class NavGroup(val title: String) {
    HOME("HOME"),
    LIBRARY("LIBRARY"),
    STORAGE("STORAGE"),
    SYSTEM("SYSTEM"),
}

/**
 * What the sidebar offers, in order. Only places the app can really open appear here: Movies, Music
 * Videos and Series are left out because the library has no way to tell them apart yet.
 */
internal val railLayout: List<Pair<NavGroup, List<Section>>> = listOf(
    NavGroup.HOME to listOf(
        Section.HOME, Section.SEARCH, Section.ALL, Section.CONTINUE, Section.HISTORY, Section.RECENT, Section.FAVORITES,
    ),
    NavGroup.LIBRARY to listOf(Section.PLAYLISTS),
    NavGroup.STORAGE to listOf(Section.INTERNAL, Section.EXTERNAL, Section.FILES),
    NavGroup.SYSTEM to listOf(Section.SETTINGS, Section.ABOUT),
)

private sealed interface RailEntry {
    data class Header(val group: NavGroup) : RailEntry
    data class Item(val section: Section) : RailEntry
}

private val railEntries: List<RailEntry> = buildList {
    for ((group, sections) in railLayout) {
        add(RailEntry.Header(group))
        sections.forEach { add(RailEntry.Item(it)) }
    }
}

/**
 * The left navigation. It floats over the content: collapsed it is a thin strip of icons, and while
 * the remote is on it, it opens to show labels. The page does not reflow when it opens, unless it is
 * pinned, in which case the page is moved aside by [RAIL_OPEN].
 *
 * [homeButton] is attached to the Home entry and [currentItem] to the entry of the open page, so the
 * screen can send focus to either.
 */
@Composable
internal fun NavRail(
    current: Section,
    expanded: Boolean,
    pinned: Boolean,
    modifier: Modifier,
    homeButton: FocusRequester,
    currentItem: FocusRequester,
    onFocusChange: (Boolean) -> Unit,
    onNavigate: () -> Unit,
    onTogglePin: () -> Unit,
    onSelect: (Section) -> Unit,
) {
    val spec: AnimationSpec<Dp> = if (HipoSettings.sidebarAnimation.value && !HipoSettings.reducedMotion.value) {
        tween(240, easing = FastOutSlowInEasing)
    } else {
        snap()
    }
    val width by animateDpAsState(if (expanded) RAIL_OPEN else RAIL_CLOSED, spec, label = "railWidth")
    // Over the page the open rail fades out at its edge; pinned it is a plain panel.
    val panel = if (expanded && !pinned) {
        Brush.horizontalGradient(
            0f to NavBackground,
            0.88f to NavBackground.copy(alpha = 0.97f),
            1f to Color.Transparent,
        )
    } else {
        Brush.horizontalGradient(listOf(NavBackground.copy(alpha = 0.94f), NavBackground.copy(alpha = 0.94f)))
    }
    Column(
        modifier.width(width).fillMaxHeight().background(panel)
            .onFocusChanged { onFocusChange(it.hasFocus) }
            .onPreviewKeyEvent { e ->
                // Moving inside a closed rail opens it again, after a destination was chosen.
                if (e.type == KeyEventType.KeyDown && (e.key == Key.DirectionUp || e.key == Key.DirectionDown)) onNavigate()
                false
            },
    ) {
        Box(Modifier.fillMaxWidth().height(72.dp).padding(horizontal = 14.dp), contentAlignment = Alignment.CenterStart) {
            if (expanded) {
                Image(
                    painterResource(R.drawable.logo),
                    contentDescription = "HipoTV",
                    contentScale = ContentScale.FillWidth,
                    modifier = Modifier.width(170.dp),
                )
            } else {
                Image(
                    painterResource(R.drawable.ic_foreground),
                    contentDescription = "HipoTV",
                    modifier = Modifier.size(48.dp),
                )
            }
        }
        LazyColumn(
            Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            items(railEntries, key = {
                when (it) {
                    is RailEntry.Header -> "g-${it.group.name}"
                    is RailEntry.Item -> "s-${it.section.name}"
                }
            }) { entry ->
                when (entry) {
                    is RailEntry.Header -> GroupHeader(entry.group, expanded)
                    is RailEntry.Item -> {
                        val s = entry.section
                        val requester = when {
                            s == Section.HOME -> Modifier.focusRequester(homeButton)
                            s == current -> Modifier.focusRequester(currentItem)
                            else -> Modifier
                        }
                        RailItem(s.icon, s.title, s == current, expanded, requester) { onSelect(s) }
                    }
                }
            }
        }
        Box(Modifier.padding(horizontal = 10.dp, vertical = 10.dp)) {
            RailItem(
                Icons.Filled.PushPin,
                if (pinned) "Sidebar pinned" else "Pin sidebar",
                selected = pinned,
                expanded = expanded,
                modifier = Modifier,
                onClick = onTogglePin,
            )
        }
    }
}

@Composable
private fun GroupHeader(group: NavGroup, expanded: Boolean) {
    if (expanded) {
        Text(
            group.title,
            color = Faint,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 1.8.sp,
            modifier = Modifier.padding(start = 16.dp, top = 14.dp, bottom = 4.dp),
        )
    } else {
        // Folded: a hairline keeps the groups apart without any text.
        Box(Modifier.fillMaxWidth().padding(vertical = 8.dp, horizontal = 14.dp).height(1.dp).background(Color(0x1FFFFFFF)))
    }
}

@Composable
private fun RailItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    selected: Boolean,
    expanded: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    // The gold bar grows from the middle of the entry when it becomes the open page.
    val bar by animateFloatAsState(
        if (selected) 1f else 0f,
        tween(HipoSettings.animMs(220), easing = FastOutSlowInEasing),
        label = "railBar",
    )
    val tint = if (selected) Accent else Muted
    Row(
        modifier.fillMaxWidth().height(44.dp)
            .tvClickable(fill = if (selected) Accent.copy(alpha = 0.12f) else Color.Transparent, onClick = onClick)
            .drawBehind {
                if (bar > 0f) {
                    val h = size.height * 0.55f * bar
                    drawRoundRect(
                        Accent,
                        topLeft = Offset(0f, (size.height - h) / 2f),
                        size = Size(3.dp.toPx(), h),
                        cornerRadius = CornerRadius(2.dp.toPx()),
                    )
                }
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The icon sits at the same place folded and open, so it does not jump while the rail moves.
        Box(Modifier.width(RAIL_CLOSED - 20.dp).fillMaxHeight(), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = if (expanded) null else label, tint = tint, modifier = Modifier.size(22.dp))
        }
        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(tween(HipoSettings.animMs(200))) + expandHorizontally(tween(HipoSettings.animMs(200))),
            exit = fadeOut(tween(HipoSettings.animMs(120))) + shrinkHorizontally(tween(HipoSettings.animMs(120))),
        ) {
            Text(
                label,
                color = if (selected) Accent else Color.White,
                fontSize = 15.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                modifier = Modifier.padding(end = 12.dp),
            )
        }
    }
}
