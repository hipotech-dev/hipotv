package com.hipotv.player

import android.content.Context
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private enum class Section(val title: String) {
    HOME("Home"), SEARCH("Search"), ALL("All Videos"), PLAYLISTS("Playlists"),
    INTERNAL("Internal Storage"), EXTERNAL("External Storage"), RECENT("Recently Added"),
    CONTINUE("Continue Watching"), FAVORITES("Favorites"), HISTORY("History"),
}

private enum class Sort(val title: String) { NAME("Name"), DATE("Date added"), SIZE("Size"), DURATION("Duration") }

private fun sorted(videos: List<Video>, sort: Sort) = when (sort) {
    Sort.NAME -> videos.sortedBy { it.name.lowercase() }
    Sort.DATE -> videos.sortedByDescending { it.dateAdded }
    Sort.SIZE -> videos.sortedByDescending { it.size }
    Sort.DURATION -> videos.sortedByDescending { it.duration }
}

/** Remembers the focused card so focus returns to it after the player or a dialog closes. */
private class FocusMemory {
    var last: String? = null
    var pending by mutableStateOf<String?>(null)
    fun restore() {
        pending = last
    }
}

@Composable
private fun Modifier.remembered(memory: FocusMemory, key: String): Modifier {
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
    resumeCount: Int,
    onPlay: (List<Video>, Video, Boolean) -> Unit,
    onGrant: () -> Unit,
    onAddFolder: () -> Unit,
) {
    val stored by model.videos.collectAsStateWithLifecycle()
    val scanning by model.scanning.collectAsStateWithLifecycle()
    val message by model.message.collectAsStateWithLifecycle()
    val all = remember(stored) { stored.filter { it.available } }
    var section by rememberSaveable { mutableStateOf(Section.HOME) }
    var playlist by rememberSaveable { mutableStateOf<String?>(null) }
    var sort by rememberSaveable { mutableStateOf(Sort.NAME) }
    var query by rememberSaveable { mutableStateOf("") }
    var selected by remember { mutableStateOf<Pair<List<Video>, Video>?>(null) }
    val memory = remember { FocusMemory() }
    val homeButton = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { homeButton.requestFocus() }
    }
    LaunchedEffect(resumeCount) { memory.restore() }
    BackHandler(enabled = section != Section.HOME || playlist != null) {
        if (playlist != null) {
            playlist = null
        } else {
            section = Section.HOME
            runCatching { homeButton.requestFocus() }
        }
    }

    val open: (List<Video>, Video) -> Unit = { list, video -> selected = list to video }

    HipoTheme {
        Surface(Modifier.fillMaxSize(), color = Backdrop) {
            Row(Modifier.padding(24.dp)) {
                LazyColumn(Modifier.width(210.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    item {
                        Image(
                            painter = painterResource(R.drawable.logo),
                            contentDescription = "HipoTV",
                            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        )
                    }
                    items(Section.entries) { s ->
                        val base = if (s == Section.HOME) Modifier.focusRequester(homeButton) else Modifier
                        Chip(s.title, base.fillMaxWidth(), active = s == section) {
                            section = s
                            playlist = null
                        }
                    }
                }
                Column(Modifier.weight(1f).padding(start = 24.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (scanning) Chip("Cancel scan") { model.cancelScan() }
                        else Chip("Scan storage") { model.scan() }
                        Chip("Add folder") { onAddFolder() }
                        if (!model.scanner.hasPermission()) Chip("Grant access") { onGrant() }
                    }
                    if (scanning) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                    Text(message, color = Color.Gray, modifier = Modifier.padding(vertical = 8.dp))

                    when (section) {
                        Section.HOME -> Home(all, scanning, memory, open)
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
                        Section.PLAYLISTS -> {
                            val lists = remember(all) { Library.playlists(all) }
                            val current = lists.firstOrNull { it.title == playlist }
                            if (current == null) {
                                Heading("Automatic playlists")
                                LazyVerticalGrid(
                                    columns = GridCells.Adaptive(240.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    items(lists, key = { it.title }) { list ->
                                        PlaylistCard(list, Modifier.remembered(memory, "pl/${list.title}")) {
                                            playlist = list.title
                                        }
                                    }
                                }
                            } else {
                                Heading("${current.title} (${current.videos.size})")
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Chip("Play all") { onPlay(current.videos, current.videos.first(), false) }
                                    Chip("Shuffle") { onPlay(current.videos, current.videos.random(), true) }
                                }
                                Spacer(Modifier.height(8.dp))
                                Grid(current.videos, "list", memory, open)
                            }
                        }
                        else -> {
                            val natural = section == Section.RECENT || section == Section.CONTINUE ||
                                section == Section.HISTORY
                            val shown = remember(all, section, sort) {
                                when (section) {
                                    Section.INTERNAL -> sorted(Library.internal(all), sort)
                                    Section.EXTERNAL -> sorted(Library.external(all), sort)
                                    Section.FAVORITES -> sorted(Library.favorites(all), sort)
                                    Section.RECENT -> Library.recentlyAdded(all)
                                    Section.CONTINUE -> Library.continueWatching(all)
                                    Section.HISTORY -> Library.history(all)
                                    else -> sorted(all, sort)
                                }
                            }
                            Heading("${section.title} (${shown.size})")
                            if (!natural) {
                                Chip("Sort: ${sort.title}") { sort = Sort.entries[(sort.ordinal + 1) % Sort.entries.size] }
                                Spacer(Modifier.height(8.dp))
                            }
                            Grid(shown, section.name, memory, open)
                        }
                    }
                }
            }
        }

        selected?.let { (list, v) ->
            val close = {
                selected = null
                memory.restore()
            }
            AlertDialog(
                onDismissRequest = close,
                title = { Text(v.name) },
                text = {
                    val size = Formatter.formatFileSize(LocalContext.current, v.size)
                    Text("Folder: ${v.folder.ifEmpty { "/" }}\nStorage: ${v.volume}\nSize: $size")
                },
                confirmButton = {
                    Chip("Play") {
                        close()
                        onPlay(list, v, false)
                    }
                },
                dismissButton = {
                    Chip(if (v.favorite) "Remove favorite" else "Add favorite") {
                        model.toggleFavorite(v.id)
                        close()
                    }
                },
            )
        }
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, fontSize = 22.sp, color = Color.White, modifier = Modifier.padding(vertical = 10.dp))
}

@Composable
private fun Home(all: List<Video>, scanning: Boolean, memory: FocusMemory, open: (List<Video>, Video) -> Unit) {
    val context = LocalContext.current
    val drives = remember(all, scanning) { removableDrives(context) }
    val rows = remember(all) {
        listOf(
            "Continue Watching" to Library.continueWatching(all),
            "Recently Added" to Library.recentlyAdded(all),
            "Favorites" to Library.favorites(all),
            "Internal Storage" to Library.internal(all),
            "External Storage" to Library.external(all),
        ).filter { it.second.isNotEmpty() }
    }
    val playlists = remember(all) { Library.playlists(all) }

    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            val usb = when {
                drives == null -> "USB status is not reported by this Android version"
                drives.isEmpty() -> "No USB or SD storage detected"
                else -> "Connected: ${drives.joinToString()}"
            }
            Text("${Library.internal(all).size} internal  •  ${Library.external(all).size} external videos", fontSize = 18.sp)
            Text(usb, color = Accent, fontSize = 16.sp)
        }
        if (all.isEmpty()) {
            item {
                Text(
                    "No videos yet. Connect a USB drive and choose Scan storage, " +
                        "or choose Add folder to authorize a location.",
                    fontSize = 18.sp,
                )
            }
        }
        items(rows, key = { it.first }) { (title, videos) ->
            Column {
                Heading(title)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(videos.take(20), key = { it.id }) { v ->
                        VideoCard(v, Modifier.remembered(memory, "$title/${v.id}").width(240.dp)) { open(videos, v) }
                    }
                }
            }
        }
        if (playlists.isNotEmpty()) {
            item {
                Heading("Playlists")
                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(playlists, key = { it.title }) { list ->
                        PlaylistCard(list, Modifier.remembered(memory, "home-pl/${list.title}").width(240.dp)) {
                            open(list.videos, list.videos.first())
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaylistCard(list: AutoPlaylist, modifier: Modifier, onClick: () -> Unit) {
    Column(modifier.tvClickable(onClick).padding(16.dp)) {
        Text(list.title, fontSize = 18.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text("${list.videos.size} videos", color = Color.Gray)
    }
}

@Composable
private fun Grid(videos: List<Video>, tag: String, memory: FocusMemory, open: (List<Video>, Video) -> Unit) {
    if (videos.isEmpty()) {
        Text("Nothing here yet.", color = Color.Gray)
        return
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(220.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(videos, key = { it.id }) { v ->
            VideoCard(v, Modifier.remembered(memory, "$tag/${v.id}")) { open(videos, v) }
        }
    }
}
