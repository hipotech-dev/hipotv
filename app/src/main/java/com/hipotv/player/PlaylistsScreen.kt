package com.hipotv.player

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

private enum class Edit { NONE, ORDER, RENAME, DELETE, ADD }

/** Videos of a custom playlist in its stored order, skipping disconnected ones. */
private fun videosOf(id: Long, entries: List<PlaylistVideo>, byId: Map<String, Video>) =
    entries.filter { it.playlistId == id }.sortedBy { it.position }.mapNotNull { byId[it.videoId] }

@Composable
internal fun PlaylistsScreen(
    model: MainViewModel,
    all: List<Video>,
    playlists: List<Playlist>,
    entries: List<PlaylistVideo>,
    customId: Long?,
    autoTitle: String?,
    onOpenCustom: (Long?) -> Unit,
    onOpenAuto: (String?) -> Unit,
    memory: FocusMemory,
    open: (List<Video>, Video) -> Unit,
    preview: HoverPreview? = null,
    onPlayAll: (List<Video>, Boolean) -> Unit,
) {
    val byId = remember(all) { all.associateBy { it.id } }
    val automatic = remember(all) { Library.playlists(all) }
    val custom = playlists.firstOrNull { it.id == customId }
    val auto = automatic.firstOrNull { it.title == autoTitle }

    if (custom != null) {
        val videos = videosOf(custom.id, entries, byId)
        var edit by remember(custom.id) { mutableStateOf(Edit.NONE) }
        var name by remember(custom.id, edit) { mutableStateOf(custom.name) }
        Heading("${custom.name} (${videos.size})")
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Chip(if (edit == Edit.ADD) "Done adding" else "Add videos", active = edit == Edit.ADD) {
                edit = if (edit == Edit.ADD) Edit.NONE else Edit.ADD
            }
            if (videos.isNotEmpty()) {
                Chip("Play all") { onPlayAll(videos, false) }
                Chip("Shuffle") { onPlayAll(videos, true) }
                Chip(if (edit == Edit.ORDER) "Done" else "Reorder / remove", active = edit == Edit.ORDER) {
                    edit = if (edit == Edit.ORDER) Edit.NONE else Edit.ORDER
                }
            }
            Chip("Rename") { edit = Edit.RENAME }
            Chip("Delete") { edit = Edit.DELETE }
        }
        Spacer(Modifier.height(8.dp))
        when (edit) {
            Edit.RENAME -> Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(name, { name = it }, singleLine = true, modifier = Modifier.weight(1f))
                Chip("Save") {
                    model.renamePlaylist(custom.id, name)
                    edit = Edit.NONE
                }
            }
            Edit.DELETE -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Delete this playlist? Video files are kept.", color = Color.White)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Chip("Cancel") { edit = Edit.NONE }
                    Chip("Delete playlist") {
                        model.deletePlaylist(custom.id)
                        onOpenCustom(null)
                    }
                }
            }
            Edit.ORDER -> LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                itemsIndexed(videos, key = { _, v -> v.id }) { i, v ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(v.name, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Chip("Up") { model.reorder(custom.id, Rules.moved(videos, i, -1).map { it.id }) }
                        Chip("Down") { model.reorder(custom.id, Rules.moved(videos, i, 1).map { it.id }) }
                        Chip("Remove") { model.setInPlaylist(custom.id, v.id, false) }
                    }
                }
            }
            Edit.ADD -> PlaylistPicker(
                all = all,
                inPlaylist = remember(entries, custom.id) {
                    entries.filter { it.playlistId == custom.id }.map { it.videoId }.toSet()
                },
                onSet = { video, included -> model.setInPlaylist(custom.id, video.id, included) },
                onAddAll = { picked -> model.addAllToPlaylist(custom.id, picked.map { it.id }) },
                onDone = { edit = Edit.NONE },
            )
            Edit.NONE -> if (videos.isEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("This playlist is empty. Add videos from your folders or by search.", color = Color.White)
                    Chip("Add videos") { edit = Edit.ADD }
                }
            } else {
                Grid(videos, "my-${custom.id}", memory, open, preview) { model.toggleFavorite(it.id) }
            }
        }
    } else if (auto != null) {
        Heading("${auto.title} (${auto.videos.size})")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip("Play all") { onPlayAll(auto.videos, false) }
            Chip("Shuffle") { onPlayAll(auto.videos, true) }
        }
        Spacer(Modifier.height(8.dp))
        Grid(auto.videos, "list", memory, open, preview) { model.toggleFavorite(it.id) }
    } else {
        var name by remember { mutableStateOf("") }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(if (isCompact()) 150.dp else 240.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    Heading("My playlists")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = name,
                            onValueChange = { name = it },
                            label = { Text("New playlist name") },
                            singleLine = true,
                            modifier = Modifier.weight(1f).padding(end = 8.dp),
                        )
                        Chip("Create") {
                            model.createPlaylist(name)
                            name = ""
                        }
                    }
                }
            }
            items(playlists, key = { "custom-${it.id}" }) { list ->
                PlaylistCard(
                    list.name,
                    "${videosOf(list.id, entries, byId).size} videos",
                    Modifier.remembered(memory, "my/${list.id}"),
                    videosOf(list.id, entries, byId).firstOrNull(),
                ) { onOpenCustom(list.id) }
            }
            item(span = { GridItemSpan(maxLineSpan) }) { Heading("Automatic playlists") }
            items(automatic, key = { it.title }) { list ->
                PlaylistCard(
                    list.title,
                    "${list.videos.size} videos",
                    Modifier.remembered(memory, "pl/${list.title}"),
                    list.videos.firstOrNull(),
                ) { onOpenAuto(list.title) }
            }
        }
    }
}
