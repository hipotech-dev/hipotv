package com.hipotv.player

import android.net.Uri
import android.text.format.Formatter
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage

private val Accent = Color(0xFFFFB020)
private val Backdrop = Color(0xFF121317)
private val Panel = Color(0xFF1C1E24)

private enum class Section(val title: String) {
    ALL("All Videos"), INTERNAL("Internal Storage"), EXTERNAL("External Storage"),
    RECENT("Recently Added"), CONTINUE("Continue Watching"), FAVORITES("Favorites"),
    HISTORY("History"),
}

private enum class Sort(val title: String) { NAME("Name"), DATE("Date added"), SIZE("Size"), DURATION("Duration") }

private fun select(all: List<Video>, section: Section, sort: Sort, query: String): List<Video> {
    val base = all.filter { it.available && (it.name.contains(query, true) || it.folder.contains(query, true)) }
    // Sections with their own natural order ignore the sort choice.
    return when (section) {
        Section.RECENT -> base.sortedByDescending { it.dateAdded }.take(50)
        Section.CONTINUE -> base.filter { it.position > 0 }.sortedByDescending { it.lastPlayed }
        Section.HISTORY -> base.filter { it.lastPlayed > 0 }.sortedByDescending { it.lastPlayed }
        else -> {
            val filtered = when (section) {
                Section.INTERNAL -> base.filter { it.volume == Rules.INTERNAL }
                Section.EXTERNAL -> base.filter { it.volume != Rules.INTERNAL }
                Section.FAVORITES -> base.filter { it.favorite }
                else -> base
            }
            when (sort) {
                Sort.NAME -> filtered.sortedBy { it.name.lowercase() }
                Sort.DATE -> filtered.sortedByDescending { it.dateAdded }
                Sort.SIZE -> filtered.sortedByDescending { it.size }
                Sort.DURATION -> filtered.sortedByDescending { it.duration }
            }
        }
    }
}

/** Makes the remote's focus position obvious on a TV. */
@Composable
private fun Modifier.tvClickable(onClick: () -> Unit): Modifier {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(10.dp)
    return onFocusChanged { focused = it.isFocused }
        .border(BorderStroke(3.dp, if (focused) Accent else Color.Transparent), shape)
        .clip(shape)
        .background(if (focused) Color(0xFF2E313A) else Panel)
        .clickable(onClick = onClick)
}

@Composable
private fun Chip(text: String, onClick: () -> Unit) {
    Text(text, Modifier.tvClickable(onClick).padding(horizontal = 16.dp, vertical = 10.dp))
}

@Composable
fun HipoScreen(
    model: MainViewModel,
    onPlay: (List<Video>, Video) -> Unit,
    onGrant: () -> Unit,
    onAddFolder: () -> Unit,
) {
    val all by model.videos.collectAsStateWithLifecycle()
    val scanning by model.scanning.collectAsStateWithLifecycle()
    val message by model.message.collectAsStateWithLifecycle()
    var section by rememberSaveable { mutableStateOf(Section.ALL) }
    var sort by rememberSaveable { mutableStateOf(Sort.NAME) }
    var query by rememberSaveable { mutableStateOf("") }
    var selected by remember { mutableStateOf<Video?>(null) }
    val shown = remember(all, section, sort, query) { select(all, section, sort, query) }

    MaterialTheme(colorScheme = darkColorScheme(primary = Accent, background = Backdrop, surface = Panel)) {
        Surface(Modifier.fillMaxSize(), color = Backdrop) {
            Row(Modifier.padding(24.dp)) {
                LazyColumn(Modifier.width(200.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    item { Text("HipoTV", color = Accent, fontSize = 26.sp, modifier = Modifier.padding(8.dp)) }
                    items(Section.entries) { s ->
                        Text(
                            s.title,
                            color = if (s == section) Accent else Color.White,
                            modifier = Modifier.fillMaxWidth().tvClickable { section = s }.padding(10.dp),
                        )
                    }
                }
                Column(Modifier.weight(1f).padding(start = 24.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (scanning) Chip("Cancel scan") { model.cancelScan() }
                        else Chip("Scan storage") { model.scan() }
                        Chip("Add folder") { onAddFolder() }
                        if (!model.scanner.hasPermission()) Chip("Grant access") { onGrant() }
                        Chip("Sort: ${sort.title}") { sort = Sort.entries[(sort.ordinal + 1) % Sort.entries.size] }
                    }
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text("Search videos and folders") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    )
                    if (scanning) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                    Text(
                        "${section.title} (${shown.size})  $message",
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                    if (shown.isEmpty()) {
                        Text(
                            "No videos here. Connect a USB drive and choose Scan storage, " +
                                "or choose Add folder to authorize a location.",
                        )
                    } else {
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(200.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(shown, key = { it.id }) { v -> VideoCard(v) { selected = v } }
                        }
                    }
                }
            }
        }
        selected?.let { v ->
            AlertDialog(
                onDismissRequest = { selected = null },
                title = { Text(v.name) },
                text = {
                    val size = Formatter.formatFileSize(LocalContext.current, v.size)
                    Text("Folder: ${v.folder.ifEmpty { "/" }}\nStorage: ${v.volume}\nSize: $size")
                },
                confirmButton = { Chip("Play") { selected = null; onPlay(shown, v) } },
                dismissButton = {
                    Chip(if (v.favorite) "Remove favorite" else "Add favorite") {
                        model.toggleFavorite(v.id)
                        selected = null
                    }
                },
            )
        }
    }
}

@Composable
private fun VideoCard(video: Video, onClick: () -> Unit) {
    Column(Modifier.tvClickable(onClick).padding(6.dp)) {
        AsyncImage(
            model = Uri.parse(video.uri),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color.Black),
        )
        Text(video.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val flags = (if (video.favorite) "  ★" else "") + (if (video.watched) "  Watched" else "")
        val place = if (video.volume == Rules.INTERNAL) "Internal" else "External"
        Text("${Rules.formatDuration(video.duration)}  $place$flags", fontSize = 12.sp, color = Color.Gray)
    }
}
