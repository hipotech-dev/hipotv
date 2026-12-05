package com.hipotv.player

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.text.format.DateFormat
import android.text.format.Formatter
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class Page { MAIN, PLAYLIST, DETAILS, MORE, RENAME, DELETE }

private data class MediaInfo(val resolution: String = "", val duration: Long = 0, val mime: String = "")

/** Reads real metadata from the file; fields stay empty when Android cannot provide them. */
private fun readInfo(context: Context, uri: Uri): MediaInfo {
    var info = MediaInfo()
    val retriever = MediaMetadataRetriever()
    try {
        info = info.copy(mime = context.contentResolver.getType(uri).orEmpty())
        retriever.setDataSource(context, uri)
        fun read(key: Int) = retriever.extractMetadata(key)
        val width = read(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
        val height = read(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
        info = info.copy(
            resolution = if (width != null && height != null) "${width}x$height" else "",
            duration = read(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0,
        )
    } catch (e: Exception) {
        Log.w("HipoTV", "Cannot read metadata", e)
    } finally {
        retriever.release()
    }
    return info
}

@Composable
fun MediaDialog(
    video: Video,
    playlists: List<Playlist>,
    entries: List<PlaylistVideo>,
    onDismiss: () -> Unit,
    onPlay: (StartMode) -> Unit,
    onFavorite: () -> Unit,
    onSetInPlaylist: (Long, Boolean) -> Unit,
    onCreatePlaylist: (String) -> Unit,
    onOpenFolder: () -> Unit,
    onRename: (String) -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    var page by remember { mutableStateOf(Page.MAIN) }
    var origin by remember { mutableStateOf(Page.MAIN) }
    var info by remember(video.uri) { mutableStateOf(MediaInfo()) }
    LaunchedEffect(video.uri) {
        info = withContext(Dispatchers.IO) { readInfo(context, Uri.parse(video.uri)) }
    }
    val duration = if (video.duration > 0) video.duration else info.duration
    val format = video.name.substringAfterLast('.', "").uppercase()
    val size = Formatter.formatFileSize(context, video.size)
    val storage = if (video.volume == Rules.INTERNAL) "Internal storage" else "External: ${video.volume.uppercase()}"

    Dialog(
        onDismissRequest = {
            when (page) {
                Page.MAIN -> onDismiss()
                Page.RENAME, Page.DELETE -> page = Page.MORE
                else -> page = Page.MAIN
            }
        },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val compact = isCompact()
        Column(
            Modifier.padding(12.dp).widthIn(max = 720.dp).fillMaxWidth()
                .clip(RoundedCornerShape(20.dp)).background(Panel)
                .verticalScroll(rememberScrollState())
                .padding(if (compact) 14.dp else 24.dp),
        ) {
            val facts: @Composable () -> Unit = {
                Column {
                    Text(video.name, color = Color.White, fontSize = 20.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val summary = listOf(format, info.resolution, Rules.formatDuration(duration), size)
                        .filter { it.isNotEmpty() }
                    Text(summary.joinToString("  •  "), color = Muted)
                    Text(storage, color = Muted)
                    Text("/${video.folder}", color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (video.position > 0) {
                        Text("Play resumes at ${Rules.formatDuration(video.position)}", color = Accent)
                    }
                }
            }
            if (compact) {
                Thumbnail(video, Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(12.dp)))
                Spacer(Modifier.height(10.dp))
                facts()
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    Thumbnail(video, Modifier.width(240.dp).height(135.dp).clip(RoundedCornerShape(12.dp)))
                    facts()
                }
            }
            Spacer(Modifier.height(16.dp))

            // The button that opened a sub-page gets focus again on return.
            val restore = remember { FocusRequester() }
            when (page) {
                Page.MAIN -> {
                    LaunchedEffect(Unit) {
                        withFrameNanos { }
                        runCatching { restore.requestFocus() }
                    }
                    fun at(target: Page) = if (origin == target) Modifier.focusRequester(restore) else Modifier
                    fun go(target: Page) {
                        origin = target
                        page = target
                    }
                    val play: @Composable (Modifier) -> Unit = { m ->
                        ActionButton(Icons.Filled.PlayCircle, "PLAY", m.then(at(Page.MAIN)), primary = true) {
                            onPlay(StartMode.RESUME)
                        }
                    }
                    val favorite: @Composable (Modifier) -> Unit = { m ->
                        ActionButton(
                            if (video.favorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                            if (video.favorite) "UNFAVORITE" else "FAVORITE",
                            m,
                            active = video.favorite,
                            onClick = onFavorite,
                        )
                    }
                    val playlist: @Composable (Modifier) -> Unit = { m ->
                        ActionButton(Icons.AutoMirrored.Filled.PlaylistAdd, "PLAYLIST", m.then(at(Page.PLAYLIST))) {
                            go(Page.PLAYLIST)
                        }
                    }
                    val details: @Composable (Modifier) -> Unit = { m ->
                        ActionButton(Icons.Filled.Info, "DETAILS", m.then(at(Page.DETAILS))) { go(Page.DETAILS) }
                    }
                    val moreActions: @Composable (Modifier) -> Unit = { m ->
                        ActionButton(Icons.Filled.MoreHoriz, "MORE", m.then(at(Page.MORE))) { go(Page.MORE) }
                    }
                    // Five buttons do not fit across a phone, so they wrap in the same order.
                    val rows = if (compact) {
                        listOf(listOf(play, favorite, playlist), listOf(details, moreActions))
                    } else {
                        listOf(listOf(play, favorite, playlist, details, moreActions))
                    }
                    for (row in rows) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            for (button in row) button(Modifier.weight(1f))
                        }
                    }
                }
                Page.PLAYLIST -> PlaylistPicker(video, playlists, entries, onSetInPlaylist, onCreatePlaylist) {
                    page = Page.MAIN
                }
                Page.DETAILS -> {
                    fun date(time: Long) =
                        if (time > 0) DateFormat.getMediumDateFormat(context).format(java.util.Date(time)) else "Never"
                    Column(Modifier.heightIn(max = 220.dp).verticalScroll(rememberScrollState())) {
                        Text(
                            "Name: ${video.name}\nFormat: $format\nMIME type: ${info.mime.ifEmpty { "Unknown" }}\n" +
                                "Resolution: ${info.resolution.ifEmpty { "Unknown" }}\n" +
                                "Duration: ${Rules.formatDuration(duration)}\nSize: $size\n" +
                                "Storage: $storage\nFolder: /${video.folder}\n" +
                                "Date added: ${date(video.dateAdded)}\nLast played: ${date(video.lastPlayed)}\n" +
                                "Watched: ${if (video.watched) "Yes" else "No"}",
                            color = Color.White,
                        )
                    }
                    FocusedChip("Back") { page = Page.MAIN }
                }
                Page.MORE -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FocusedChip("Play from beginning") { onPlay(StartMode.BEGINNING) }
                    if (video.folder.isNotEmpty()) Chip("Show videos in this folder", onClick = onOpenFolder)
                    Chip("Rename file") { page = Page.RENAME }
                    Chip("Delete file") { page = Page.DELETE }
                }
                Page.RENAME -> {
                    var name by remember { mutableStateOf(video.name.substringBeforeLast('.')) }
                    OutlinedTextField(name, { name = it }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    val result = Rules.renamed(video.name, name)
                    Text(result?.let { "New name: $it" } ?: "That name is not allowed.", color = Muted)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FocusedChip("Cancel") { page = Page.MORE }
                        Chip("Rename") { if (result != null && result != video.name) onRename(result) }
                    }
                }
                Page.DELETE -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Permanently delete this file from storage? This cannot be undone.", color = Color.White)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FocusedChip("Cancel") { page = Page.MORE }
                        Chip("Delete file", onClick = onDelete)
                    }
                }
            }
        }
    }
}

/** A chip that takes focus when it appears, so the remote is never left without a target. */
@Composable
private fun FocusedChip(text: String, onClick: () -> Unit) {
    val requester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runCatching { requester.requestFocus() }
    }
    Chip(text, Modifier.focusRequester(requester), onClick = onClick)
}

@Composable
private fun PlaylistPicker(
    video: Video,
    playlists: List<Playlist>,
    entries: List<PlaylistVideo>,
    onSet: (Long, Boolean) -> Unit,
    onCreate: (String) -> Unit,
    onDone: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    val containing = entries.filter { it.videoId == video.id }.map { it.playlistId }.toSet()
    FocusedChip("Done", onDone)
    LazyColumn(Modifier.heightIn(max = 150.dp).padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        items(playlists, key = { it.id }) { list ->
            val included = list.id in containing
            Chip((if (included) "✓ " else "+ ") + list.name, Modifier.fillMaxWidth(), active = included) {
                onSet(list.id, !included)
            }
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            label = { Text("New playlist name") },
            singleLine = true,
            modifier = Modifier.weight(1f).padding(end = 8.dp),
        )
        Chip("Create and add") {
            onCreate(name)
            name = ""
        }
    }
}
