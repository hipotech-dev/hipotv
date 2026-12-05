package com.hipotv.player

import androidx.compose.material.icons.filled.Menu
import androidx.compose.ui.draw.clip
import androidx.compose.ui.window.Dialog
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.Animatable
import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private enum class Section(val title: String, val icon: ImageVector) {
    HOME("Home", Icons.Filled.Home),
    SEARCH("Search", Icons.Filled.Search),
    ALL("All Videos", Icons.Filled.VideoLibrary),
    PLAYLISTS("Playlists", Icons.AutoMirrored.Filled.PlaylistPlay),
    INTERNAL("Internal Storage", Icons.Filled.Storage),
    EXTERNAL("External Storage", Icons.Filled.Usb),
    FILES("File Manager", Icons.Filled.Folder),
    RECENT("Recently Added", Icons.Filled.Schedule),
    CONTINUE("Continue Watching", Icons.Filled.PlayCircle),
    FAVORITES("Favorites", Icons.Filled.Favorite),
    HISTORY("Recently Played", Icons.Filled.History),
}

private enum class Sort(val title: String) {
    NAME("Name"), DATE("Date added"), SIZE("Size"), DURATION("Duration"), LOCATION("Location")
}

private enum class Filter(val title: String) { ALL("All"), UNWATCHED("Unwatched"), WATCHED("Watched") }

private fun sorted(videos: List<Video>, sort: Sort) = when (sort) {
    Sort.NAME -> videos.sortedBy { it.name.lowercase() }
    Sort.DATE -> videos.sortedByDescending { it.dateAdded }
    Sort.SIZE -> videos.sortedByDescending { it.size }
    Sort.DURATION -> videos.sortedByDescending { it.duration }
    Sort.LOCATION -> videos.sortedWith(compareBy<Video>({ it.volume }, { it.folder.lowercase() }, { it.name.lowercase() }))
}

/** Remembers the focused card so focus returns to it after the player or a dialog closes. */
internal class FocusMemory {
    var last: String? = null
    var pending by mutableStateOf<String?>(null)
    fun restore() {
        pending = last
    }
}

@Composable
internal fun Modifier.remembered(memory: FocusMemory, key: String): Modifier {
    val requester = remember { FocusRequester() }
    if (memory.pending == key) {
        LaunchedEffect(key) {
            withFrameNanos { }
            runCatching { requester.requestFocus() }
            memory.pending = null
        }
    }
    return focusRequester(requester).onFocusChanged { if (it.hasFocus) memory.last = key }
}

/** Names of mounted removable drives, or null where Android cannot report them. */
private fun removableDrives(context: Context): List<String>? {
    if (Build.VERSION.SDK_INT < 24) return null
    val manager = context.getSystemService(Context.STORAGE_SERVICE) as StorageManager
    return manager.storageVolumes
        .filter { it.isRemovable && it.state.startsWith(Environment.MEDIA_MOUNTED) }
        .map { it.getDescription(context) }
}

@Composable
fun HipoScreen(
    model: MainViewModel,
    files: FilesViewModel,
    resumeCount: Int,
    onPlay: (List<Video>, Video, Boolean, StartMode) -> Unit,
    onRename: (Video, String) -> Unit,
    onDelete: (Video) -> Unit,
    onGrant: () -> Unit,
    onAddFolder: () -> Unit,
    onGrantFiles: () -> Unit,
) {
    val stored by model.videos.collectAsStateWithLifecycle()
    val scanning by model.scanning.collectAsStateWithLifecycle()
    val message by model.message.collectAsStateWithLifecycle()
    val playlists by model.playlists.collectAsStateWithLifecycle()
    val entries by model.entries.collectAsStateWithLifecycle()
    val fileChanges by files.libraryChanges.collectAsStateWithLifecycle()
    val all = remember(stored) { Library.active(stored.orEmpty()) }
    var section by rememberSaveable { mutableStateOf(Section.HOME) }
    var playlist by rememberSaveable { mutableStateOf<String?>(null) }
    var customId by rememberSaveable { mutableStateOf<Long?>(null) }
    var sort by rememberSaveable { mutableStateOf(Sort.NAME) }
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(Filter.ALL) }
    var listView by rememberSaveable { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Pair<List<Video>, Video>?>(null) }
    var more by remember { mutableStateOf(false) }
    val compact = isCompact()
    val loading = stored == null || (scanning && all.isEmpty())
    val memory = remember { FocusMemory() }
    val homeButton = remember { FocusRequester() }

    // A remote needs a starting point; on a phone a focus outline would only be noise.
    LaunchedEffect(Unit) {
        withFrameNanos { }
        if (!compact) runCatching { homeButton.requestFocus() }
    }
    LaunchedEffect(resumeCount) { memory.restore() }
    // The file manager changed videos on storage.
    LaunchedEffect(fileChanges) { if (fileChanges > 0) model.scan() }
    BackHandler(enabled = section != Section.HOME || playlist != null || customId != null) {
        if (playlist != null || customId != null) {
            playlist = null
            customId = null
        } else {
            section = Section.HOME
            runCatching { homeButton.requestFocus() }
        }
    }

    val open: (List<Video>, Video) -> Unit = { list, video -> selected = list to video }

    val go: (Section) -> Unit = {
        section = it
        playlist = null
        customId = null
        more = false
    }

    val page: @Composable (Modifier) -> Unit = { modifier ->
                Column(modifier.padding(horizontal = if (compact) 12.dp else 20.dp).padding(top = if (compact) 8.dp else 14.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            section.title,
                            color = Color.White,
                            fontSize = if (compact) 20.sp else 26.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        HeaderButton(Icons.Filled.Search, "Search", !compact) { section = Section.SEARCH }
                        if (scanning) HeaderButton(Icons.Filled.Close, "Cancel scan", !compact) { model.cancelScan() }
                        else HeaderButton(Icons.Filled.Refresh, "Scan", !compact) { model.scan() }
                        HeaderButton(Icons.Filled.CreateNewFolder, "Add folder", !compact) { onAddFolder() }
                        if (!model.scanner.hasPermission()) {
                            HeaderButton(Icons.Filled.LockOpen, "Grant access", !compact) { onGrant() }
                        }
                    }
                    if (scanning) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp))
                    Text(
                        message,
                        color = Faint,
                        fontSize = 12.sp,
                        maxLines = 1,
                        modifier = Modifier.padding(vertical = 4.dp),
                    )

                    PageTransition(Triple(section, playlist, customId)) {
                    if (loading && section != Section.FILES && section != Section.PLAYLISTS) SkeletonGrid()
                    else when (section) {
                        Section.HOME -> Home(
                            all,
                            scanning,
                            memory,
                            open,
                            playlists,
                            entries,
                            seeAll = { section = it },
                            openCustom = {
                                customId = it
                                section = Section.PLAYLISTS
                            },
                            openAuto = {
                                playlist = it
                                section = Section.PLAYLISTS
                            },
                        )
                        Section.SEARCH -> {
                            OutlinedTextField(
                                value = query,
                                onValueChange = { query = it },
                                label = { Text("Search names, folders and extensions") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            val results = remember(all, query) { Library.search(all, query) }
                            Heading("Results (${results.size})")
                            Grid(results, "search", memory, open)
                        }
                        Section.PLAYLISTS -> PlaylistsScreen(
                            model = model,
                            all = all,
                            playlists = playlists,
                            entries = entries,
                            customId = customId,
                            autoTitle = playlist,
                            onOpenCustom = { customId = it },
                            onOpenAuto = { playlist = it },
                            memory = memory,
                            open = open,
                            onPlayAll = { list, shuffle ->
                                val first = if (shuffle) list.random() else list.first()
                                onPlay(list, first, shuffle, StartMode.ASK)
                            },
                        )
                        Section.FILES -> FilesScreen(
                            model = files,
                            resumeCount = resumeCount,
                            scanning = scanning,
                            onGrant = onGrantFiles,
                            onPlay = { list, video -> onPlay(list, video, false, StartMode.ASK) },
                        )
                        else -> {
                            val natural = section == Section.RECENT || section == Section.CONTINUE ||
                                section == Section.HISTORY
                            val shown = remember(all, section, sort, filter) {
                                val base = when (section) {
                                    Section.INTERNAL -> Library.internal(all)
                                    Section.EXTERNAL -> Library.external(all)
                                    Section.FAVORITES -> Library.favorites(all)
                                    Section.RECENT -> Library.recentlyAdded(all)
                                    Section.CONTINUE -> Library.continueWatching(all)
                                    Section.HISTORY -> Library.history(all)
                                    else -> all
                                }
                                if (natural) {
                                    base
                                } else {
                                    sorted(
                                        when (filter) {
                                            Filter.ALL -> base
                                            Filter.UNWATCHED -> base.filter { !it.watched }
                                            Filter.WATCHED -> base.filter { it.watched }
                                        },
                                        sort,
                                    )
                                }
                            }
                            val choices: @Composable RowScope.() -> Unit = {
                                if (!natural) {
                                    Chip("Sort: ${sort.title}") { sort = Sort.entries[(sort.ordinal + 1) % Sort.entries.size] }
                                    Chip("Show: ${filter.title}") {
                                        filter = Filter.entries[(filter.ordinal + 1) % Filter.entries.size]
                                    }
                                }
                                Chip(if (listView) "Grid view" else "List view") { listView = !listView }
                            }
                            if (compact) {
                                Text("${shown.size} videos", color = Muted)
                                Row(
                                    Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    content = choices,
                                )
                            } else {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text("${shown.size} videos", color = Muted, modifier = Modifier.weight(1f))
                                    choices()
                                }
                            }
                            Spacer(Modifier.height(4.dp))
                            if (listView && shown.isNotEmpty()) {
                                LazyColumn(
                                    contentPadding = PaddingValues(vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    items(shown, key = { it.id }) { v ->
                                        VideoRow(v, Modifier.remembered(memory, "${section.name}/${v.id}")) { open(shown, v) }
                                    }
                                }
                            } else {
                                Grid(shown, section.name, memory, open)
                            }
                        }
                    }
                    }
                }
    }

    HipoTheme {
        Surface(Modifier.fillMaxSize(), color = Backdrop) {
            // Keeps content clear of a phone's status and navigation bars; TVs have none.
            Box(Modifier.safeDrawingPadding()) {
                if (compact) {
                    Column {
                        page(Modifier.weight(1f).fillMaxWidth())
                        // Above the bottom bar, so neither covers the other.
                        MiniPlayer()
                        BottomBar(section, Modifier.focusRequester(homeButton), go) { more = true }
                    }
                } else {
                    Column {
                    Row(Modifier.weight(1f)) {
                        LazyColumn(
                            Modifier.width(196.dp).fillMaxHeight().background(NavBackground),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            item {
                                Image(
                                    painter = painterResource(R.drawable.logo),
                                    contentDescription = "HipoTV",
                                    modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp),
                                )
                            }
                            items(Section.entries) { s ->
                                val base = if (s == Section.HOME) Modifier.focusRequester(homeButton) else Modifier
                                NavItem(s, s == section, base) { go(s) }
                            }
                        }
                        page(Modifier.weight(1f))
                    }
                    // Docked below the content, so it never covers a row or button.
                    MiniPlayer()
                    }
                }
            }
        }

        if (more) {
            Dialog(onDismissRequest = { more = false }) {
                LazyColumn(
                    Modifier.clip(RoundedCornerShape(16.dp)).background(Panel),
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(Section.entries.filter { it !in barSections }) { s ->
                        NavItem(s, s == section, Modifier) { go(s) }
                    }
                }
            }
        }

        selected?.let { (list, chosen) ->
            val close = {
                selected = null
                memory.restore()
            }
            // Read the live record so favorite changes show immediately.
            val video = all.firstOrNull { it.id == chosen.id }
            if (video == null) {
                LaunchedEffect(chosen.id) { close() }
            } else {
                MediaDialog(
                    video = video,
                    playlists = playlists,
                    entries = entries,
                    onDismiss = close,
                    onPlay = { mode ->
                        close()
                        onPlay(list, video, false, mode)
                    },
                    onFavorite = { model.toggleFavorite(video.id) },
                    onSetInPlaylist = { id, included -> model.setInPlaylist(id, video.id, included) },
                    onCreatePlaylist = { model.createPlaylist(it, video.id) },
                    onOpenFolder = {
                        close()
                        query = video.folder
                        section = Section.SEARCH
                    },
                    onRename = {
                        close()
                        onRename(video, it)
                    },
                    onDelete = {
                        close()
                        onDelete(video)
                    },
                )
            }
        }
    }
}

@Composable
internal fun Heading(text: String) {
    Text(
        text,
        fontSize = 18.sp,
        fontWeight = FontWeight.SemiBold,
        color = Color.White,
        modifier = Modifier.padding(vertical = 8.dp),
    )
}

@Composable
private fun NavItem(section: Section, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Row(
        modifier.fillMaxWidth()
            .tvClickable(fill = if (selected) Accent.copy(alpha = 0.14f) else Color.Transparent, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val tint = if (selected) Accent else Muted
        Icon(section.icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
        Text(section.title, color = if (selected) Accent else Color.White, fontSize = 13.sp, maxLines = 1)
    }
}

@Composable
private fun HeaderButton(icon: ImageVector, label: String, showLabel: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.tvClickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            icon,
            contentDescription = if (showLabel) null else label,
            tint = Accent,
            modifier = Modifier.size(if (showLabel) 18.dp else 22.dp),
        )
        if (showLabel) Text(label, color = Color.White, fontSize = 13.sp)
    }
}

private val barSections = listOf(Section.HOME, Section.ALL, Section.PLAYLISTS, Section.FILES)

private val Section.shortTitle: String
    get() = when (this) {
        Section.ALL -> "Videos"
        Section.FILES -> "Files"
        else -> title
    }

/** Phone navigation: four main places and everything else under More. */
@Composable
private fun BottomBar(current: Section, home: Modifier, onSelect: (Section) -> Unit, onMore: () -> Unit) {
    Row(Modifier.fillMaxWidth().background(NavBackground).padding(4.dp)) {
        for (s in barSections) {
            val base = if (s == Section.HOME) home else Modifier
            BarItem(s.icon, s.shortTitle, s == current, base.weight(1f)) { onSelect(s) }
        }
        BarItem(Icons.Filled.Menu, "More", current !in barSections, Modifier.weight(1f), onMore)
    }
}

@Composable
private fun BarItem(icon: ImageVector, label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier.tvClickable(fill = Color.Transparent, onClick = onClick).padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val tint = if (selected) Accent else Muted
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        Text(label, color = tint, fontSize = 11.sp, maxLines = 1)
    }
}

/** A short fade and rise whenever the page changes. */
@Composable
private fun PageTransition(key: Any, content: @Composable ColumnScope.() -> Unit) {
    val shown = remember(key) { Animatable(0f) }
    LaunchedEffect(key) { shown.animateTo(1f, tween(220)) }
    Column(
        Modifier.fillMaxSize().graphicsLayer {
            alpha = shown.value
            translationY = (1f - shown.value) * 24f
        },
        content = content,
    )
}

@Composable
private fun Home(
    all: List<Video>,
    scanning: Boolean,
    memory: FocusMemory,
    open: (List<Video>, Video) -> Unit,
    custom: List<Playlist>,
    entries: List<PlaylistVideo>,
    seeAll: (Section) -> Unit,
    openCustom: (Long) -> Unit,
    openAuto: (String) -> Unit,
) {
    val context = LocalContext.current
    val cardWidth = if (isCompact()) 172.dp else 216.dp
    val drives = remember(all, scanning) { removableDrives(context) }
    val rows = remember(all) {
        listOf(
            Section.CONTINUE to Library.continueWatching(all),
            Section.RECENT to Library.recentlyAdded(all),
            Section.INTERNAL to Library.internal(all),
            Section.EXTERNAL to Library.external(all),
            Section.FAVORITES to Library.favorites(all),
            Section.HISTORY to Library.history(all),
        ).filter { it.second.isNotEmpty() }
    }
    val playlists = remember(all) { Library.playlists(all) }
    val byId = remember(all) { all.associateBy { it.id } }
    val usb = when {
        drives == null -> "USB status unavailable"
        drives.isEmpty() -> "No USB or SD storage"
        else -> "Connected: ${drives.joinToString()}"
    }

    LazyColumn(
        contentPadding = PaddingValues(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Text(
                "${all.size} videos  •  ${Library.internal(all).size} internal  •  " +
                    "${Library.external(all).size} external  •  $usb",
                color = Muted,
                fontSize = 12.sp,
                modifier = Modifier.background(Secondary, RoundedCornerShape(8.dp))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
        if (all.isEmpty()) {
            item {
                Text(
                    "No videos yet. Connect a USB drive and choose Scan, " +
                        "or choose Add folder to authorize a location.",
                    color = Color.White,
                    fontSize = 16.sp,
                )
            }
        }
        items(rows, key = { it.first.name }) { (section, videos) ->
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { Heading(section.title) }
                    Chip("See all") { seeAll(section) }
                }
                LazyRow(
                    contentPadding = PaddingValues(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    items(videos.take(20), key = { it.id }) { v ->
                        VideoCard(v, Modifier.remembered(memory, "${section.name}/${v.id}").width(cardWidth)) {
                            open(videos, v)
                        }
                    }
                }
            }
        }
        if (playlists.isNotEmpty()) {
            item {
                Heading("Playlists")
                LazyRow(
                    contentPadding = PaddingValues(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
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
}

@Composable
internal fun PlaylistCard(title: String, subtitle: String, modifier: Modifier, cover: Video?, onClick: () -> Unit) {
    Column(modifier.tvClickable(scale = 1.05f, onClick = onClick)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Secondary), contentAlignment = Alignment.Center) {
            if (cover != null) Thumbnail(cover, Modifier.fillMaxSize())
            Icon(
                Icons.AutoMirrored.Filled.PlaylistPlay,
                contentDescription = null,
                tint = Accent,
                modifier = Modifier.align(Alignment.BottomStart).padding(8.dp).size(28.dp),
            )
        }
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Text(title, fontSize = 14.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, color = Faint, fontSize = 12.sp)
        }
    }
}

@Composable
internal fun Grid(videos: List<Video>, tag: String, memory: FocusMemory, open: (List<Video>, Video) -> Unit) {
    if (videos.isEmpty()) {
        Text("Nothing here yet.", color = Muted, modifier = Modifier.padding(vertical = 24.dp))
        return
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(if (isCompact()) 150.dp else 196.dp),
        contentPadding = PaddingValues(8.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        items(videos, key = { it.id }) { v ->
            VideoCard(v, Modifier.remembered(memory, "$tag/${v.id}")) { open(videos, v) }
        }
    }
}
