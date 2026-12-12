package com.hipotv.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private enum class PickMode { FOLDERS, SEARCH }

/**
 * Adds videos to a playlist, from a folder or from a search. Each row toggles one video; a folder can be added
 * whole. [inPlaylist] holds the ids already in the playlist, so the rows show what is added and nothing is added twice.
 */
@Composable
internal fun PlaylistPicker(
    all: List<Video>,
    inPlaylist: Set<String>,
    onSet: (Video, Boolean) -> Unit,
    onAddAll: (List<Video>) -> Unit,
    onDone: () -> Unit,
) {
    var mode by remember { mutableStateOf(PickMode.FOLDERS) }
    var openFolder by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    val folders = remember(all) { PlaylistPicks.folders(all) }

    Column(Modifier.fillMaxWidth()) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip("From folders", active = mode == PickMode.FOLDERS) { mode = PickMode.FOLDERS }
            Chip("Search", active = mode == PickMode.SEARCH) { mode = PickMode.SEARCH }
            Chip("Done") { onDone() }
        }
        Spacer(Modifier.height(8.dp))
        when (mode) {
            PickMode.FOLDERS -> {
                val folder = folders.firstOrNull { it.key == openFolder }
                if (folder == null) {
                    if (folders.isEmpty()) {
                        Text("No videos in the library yet. Scan or add a folder first.", color = Color.White)
                    } else {
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            items(folders, key = { it.key }) { f ->
                                val missing = PlaylistPicks.missing(f.videos, inPlaylist)
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Chip("${f.label} (${f.videos.size})", Modifier.weight(1f)) { openFolder = f.key }
                                    if (missing.isNotEmpty()) Chip("Add all (${missing.size})") { onAddAll(missing) }
                                    else Text("All added", color = Muted, fontSize = 14.sp)
                                }
                            }
                        }
                    }
                } else {
                    val missing = PlaylistPicks.missing(folder.videos, inPlaylist)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Chip("Back to folders") { openFolder = null }
                        if (missing.isNotEmpty()) Chip("Add all (${missing.size})") { onAddAll(missing) }
                    }
                    Text(folder.label, color = Muted, fontSize = 13.sp)
                    PickList(folder.videos, inPlaylist, onSet)
                }
            }
            PickMode.SEARCH -> {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    label = { Text("Search titles, files and folders") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                val results = remember(all, query) { PlaylistPicks.search(all, query) }
                when {
                    query.isBlank() -> Text("Type to find videos to add.", color = Muted)
                    results.isEmpty() -> Text("No videos match.", color = Muted)
                    else -> PickList(results, inPlaylist, onSet)
                }
            }
        }
    }
}

@Composable
private fun PickList(videos: List<Video>, inPlaylist: Set<String>, onSet: (Video, Boolean) -> Unit) {
    LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        items(videos, key = { it.id }) { v ->
            val added = v.id in inPlaylist
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    v.name.substringBeforeLast('.'),
                    color = Color.White,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Chip(if (added) "Added - remove" else "Add", active = added) { onSet(v, !added) }
            }
        }
    }
}
