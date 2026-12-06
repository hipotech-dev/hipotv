package com.hipotv.player

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.Color
import kotlin.random.Random

/** Names of mounted removable drives, or null where Android cannot report them. */
internal fun removableDrives(context: Context): List<String>? {
    if (Build.VERSION.SDK_INT < 24) return null
    val manager = context.getSystemService(Context.STORAGE_SERVICE) as StorageManager
    return manager.storageVolumes
        .filter { it.isRemovable && it.state.startsWith(Environment.MEDIA_MOUNTED) }
        .map { it.getDescription(context) }
}

private class HomeRow(val key: String, val title: String, val section: Section?, val videos: List<Video>)

/**
 * The home page: an optional hero block, then rows of cards. Rows with nothing in them are left out,
 * so a new install is not a wall of empty headings.
 */
@Composable
internal fun Home(
    view: LibraryView,
    scanning: Boolean,
    listState: LazyListState,
    seed: Long,
    hero: Video?,
    heroLabel: String,
    memory: FocusMemory,
    preview: HoverPreview,
    onFollow: (Video) -> Unit,
    onHeroPlay: (Video, StartMode) -> Unit,
    onFavorite: (String) -> Unit,
    open: (List<Video>, Video) -> Unit,
    custom: List<Playlist>,
    entries: List<PlaylistVideo>,
    seeAll: (Section) -> Unit,
    openCustom: (Long) -> Unit,
    openAuto: (String) -> Unit,
) {
    val all = view.all
    val context = LocalContext.current
    val compact = isCompact()
    val cardWidth = rowCardWidth()
    val heroHeight = (LocalConfiguration.current.screenHeightDp * if (compact) 0.34f else 0.40f).dp
    // A storage-manager query: ask when a scan starts or ends or the count changes, not on every progress write.
    val drives = remember(scanning, all.size) { removableDrives(context) }
    val rows = remember(view, seed) {
        val resuming = view.continueWatching
        val resumingIds = resuming.map { it.id }.toSet()
        listOf(
            HomeRow("continue", "Continue Watching", Section.CONTINUE, resuming),
            HomeRow(
                "featured",
                "Featured For You",
                null,
                Library.featured(all.filter { it.id !in resumingIds }, Random(seed)),
            ),
            HomeRow("history", "Recently Played", Section.HISTORY, view.history),
            HomeRow("recent", "Recently Added", Section.RECENT, view.recentlyAdded),
            HomeRow("favorites", "Favorites", Section.FAVORITES, view.favorites),
            HomeRow("internal", "Internal Storage", Section.INTERNAL, view.internal),
            HomeRow("external", "External Storage", Section.EXTERNAL, view.external),
        ).filter { it.videos.isNotEmpty() }
    }
    val playlists = view.playlists
    val byId = view.byId
    val usb = when {
        drives == null -> "USB status unavailable"
        drives.isEmpty() -> "No USB or SD storage"
        else -> "Connected: ${drives.joinToString()}"
    }

    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (hero != null) {
            item(key = "hero") {
                HeroContent(
                    video = hero,
                    label = heroLabel,
                    height = heroHeight,
                    compact = compact,
                    memory = memory,
                    onPlay = { mode -> onHeroPlay(hero, mode) },
                    onFavorite = { onFavorite(hero.id) },
                )
            }
        }
        if (all.isEmpty()) {
            item(key = "empty") {
                Text(
                    "No videos yet. Connect a USB drive and choose Scan, " +
                        "or choose Add folder to authorize a location.",
                    color = Color.White,
                    fontSize = 16.sp,
                    modifier = Modifier.padding(8.dp),
                )
            }
        }
        items(rows, key = { it.key }) { row ->
            CardRow(row, cardWidth, memory, preview, onFollow, { onFavorite(it.id) }, seeAll, open)
        }
        if (playlists.isNotEmpty() || custom.isNotEmpty()) {
            item(key = "playlists") {
                Column {
                    Heading("Playlists")
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        items(custom, key = { "custom-${it.id}" }) { list ->
                            val first = entries.filter { it.playlistId == list.id }
                                .sortedBy { it.position }
                                .firstNotNullOfOrNull { byId[it.videoId] }
                            PlaylistCard(
                                list.name,
                                "My playlist",
                                Modifier.remembered(memory, "home-my/${list.id}").width(cardWidth),
                                first,
                            ) { openCustom(list.id) }
                        }
                        items(playlists, key = { it.title }) { list ->
                            PlaylistCard(
                                list.title,
                                "${list.videos.size} videos",
                                Modifier.remembered(memory, "home-pl/${list.title}").width(cardWidth),
                                list.videos.firstOrNull(),
                            ) { openAuto(list.title) }
                        }
                    }
                }
            }
        }
        // Technical details stay at the very bottom, out of the way of the pictures.
        item(key = "status") {
            Text(
                "${all.size} videos  •  ${view.internal.size} internal  •  " +
                    "${view.external.size} external  •  $usb",
                color = Faint,
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 12.dp)
                    .background(Secondary, RoundedCornerShape(8.dp))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
    }
}

@Composable
private fun CardRow(
    row: HomeRow,
    cardWidth: Dp,
    memory: FocusMemory,
    preview: HoverPreview,
    onFollow: (Video) -> Unit,
    onFavorite: (Video) -> Unit,
    seeAll: (Section) -> Unit,
    open: (List<Video>, Video) -> Unit,
) {
    Column {
        Row(Modifier.padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { Heading(row.title) }
            row.section?.let { target -> Chip("See all") { seeAll(target) } }
        }
        // Vertical padding leaves room for a focused card to grow and glow without being clipped.
        LazyRow(
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            items(row.videos.take(20), key = { it.id }) { v ->
                VideoCard(
                    v,
                    Modifier.remembered(memory, "${row.key}/${v.id}").width(cardWidth),
                    preview = preview,
                    onFocusVideo = onFollow,
                    onFavorite = onFavorite,
                ) { open(row.videos, v) }
            }
        }
    }
}
