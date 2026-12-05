package com.hipotv.player

import android.text.format.DateFormat
import android.text.format.Formatter
import android.webkit.MimeTypeMap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Date

private sealed interface Prompt {
    data object NewFolder : Prompt
    data object Search : Prompt
    data class Actions(val file: File) : Prompt
    data class Rename(val file: File) : Prompt
    data class Delete(val files: List<File>) : Prompt
    data class Details(val file: File) : Prompt
}

@Composable
internal fun FilesScreen(
    model: FilesViewModel,
    resumeCount: Int,
    scanning: Boolean,
    onGrant: () -> Unit,
    onPlay: (List<Video>, Video) -> Unit,
) {
    val context = LocalContext.current
    val granted = remember(resumeCount) { StorageAccess.granted(context) }
    if (!granted) {
        AccessNeeded(onGrant)
        return
    }
    val state by model.state.collectAsStateWithLifecycle()
    val progress by model.progress.collectAsStateWithLifecycle()
    var prompt by remember { mutableStateOf<Prompt?>(null) }
    val list = rememberLazyListState()
    val target = remember { FocusRequester() }
    val upButton = remember { FocusRequester() }
    val firstSerial = remember { state.focusSerial }

    // A scan follows a drive being connected or removed, so read storage again.
    LaunchedEffect(resumeCount, scanning) { model.refresh() }
    BackHandler(enabled = state.folder != null) {
        if (state.selecting) model.setSelecting(false) else model.up()
    }

    val view = LocalView.current
    val busy = progress != null
    DisposableEffect(busy) {
        view.keepScreenOn = busy
        onDispose { view.keepScreenOn = false }
    }

    val paths = if (state.folder == null) state.roots.map { it.dir.path } else state.items.map { it.file.path }
    val focusIndex = paths.indexOf(state.focusPath).coerceAtLeast(0)
    LaunchedEffect(state.focusSerial) {
        if (state.focusSerial != firstSerial) {
            if (paths.isNotEmpty()) list.scrollToItem(focusIndex)
            withFrameNanos { }
            // An empty folder has no row to focus, so the remote lands on Up.
            runCatching { (if (paths.isEmpty()) upButton else target).requestFocus() }
        }
    }
    fun focusAt(index: Int) = if (index == focusIndex) Modifier.focusRequester(target) else Modifier

    val folder = state.folder
    val root = state.root
    Column(Modifier.fillMaxSize()) {
        if (folder != null && root != null) {
            val below = FileSystem.relativePath(folder, root.dir)
            val crumbs = listOf(root.title) + below.orEmpty().split('/').filter { it.isNotEmpty() }
            Text(
                crumbs.joinToString("  ›  ") +
                    "    ${Formatter.formatFileSize(context, root.free)} free",
                color = Muted,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            LazyRow(
                contentPadding = PaddingValues(vertical = 6.dp, horizontal = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (state.selecting) {
                    val chosen = state.selected.toList()
                    item { Chip("Done") { model.setSelecting(false) } }
                    item { Chip("Select all") { model.selectAll() } }
                    if (chosen.isNotEmpty()) {
                        item { Chip("Copy (${chosen.size})") { model.toClipboard(chosen, move = false) } }
                        item { Chip("Move (${chosen.size})") { model.toClipboard(chosen, move = true) } }
                        item { Chip("Delete (${chosen.size})") { prompt = Prompt.Delete(chosen) } }
                    }
                    if (chosen.size == 1) {
                        item { Chip("Rename") { prompt = Prompt.Rename(chosen.first()) } }
                        item { Chip("Details") { prompt = Prompt.Details(chosen.first()) } }
                    }
                } else {
                    item { Chip("Up", Modifier.focusRequester(upButton)) { model.up() } }
                    item { Chip("Drives") { model.showDrives() } }
                    if (state.query.isEmpty()) item { Chip("New folder") { prompt = Prompt.NewFolder } }
                    item { Chip("Select") { model.setSelecting(true) } }
                    item { Chip("Search") { prompt = Prompt.Search } }
                    item {
                        Chip("Sort: ${state.sort.title}") {
                            model.setSort(FileSort.entries[(state.sort.ordinal + 1) % FileSort.entries.size])
                        }
                    }
                    item { Chip(if (state.showHidden) "Hide hidden" else "Show hidden") { model.toggleHidden() } }
                    item { Chip("Refresh") { model.refresh() } }
                }
            }
        }

        state.clipboard?.let { clipboard ->
            Row(
                Modifier.fillMaxWidth().background(Secondary, RoundedCornerShape(10.dp)).padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val what = clipboard.files.singleOrNull()?.name ?: "${clipboard.files.size} items"
                Text(
                    "${if (clipboard.move) "Move" else "Copy"} $what: open the destination folder",
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (folder != null && state.query.isEmpty() && progress == null) {
                    Chip("Paste here", active = true) { model.paste() }
                }
                Chip("Cancel") { model.clearClipboard() }
            }
        }

        progress?.let { now ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.padding(vertical = 6.dp),
            ) {
                Column(Modifier.weight(1f)) {
                    Text(now.label, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val fraction = if (now.total > 0) (now.done.toFloat() / now.total).coerceIn(0f, 1f) else 0f
                    LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                }
                Chip("Cancel") { model.cancelOperation() }
            }
        }
        if (state.message.isNotEmpty()) Text(state.message, color = Accent, fontSize = 13.sp)
        if (state.query.isNotEmpty()) Text("Results for \"${state.query}\" (${state.items.size})", color = Muted)
        if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())

        LazyColumn(
            state = list,
            contentPadding = PaddingValues(vertical = 8.dp, horizontal = 4.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (folder == null) {
                items(state.roots.size) { i ->
                    val drive = state.roots[i]
                    DriveRow(drive, focusAt(i)) { model.openRoot(drive) }
                }
            } else {
                if (state.loading && state.items.isEmpty()) {
                    items(6) { Box(Modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(12.dp)).shimmer()) }
                }
                items(state.items.size, key = { state.items[it].file.path }) { i ->
                    val entry = state.items[i]
                    FileRow(
                        entry = entry,
                        selecting = state.selecting,
                        selected = entry.file in state.selected,
                        showPath = if (state.query.isEmpty()) null
                        else FileSystem.relativePath(entry.file, folder),
                        modifier = focusAt(i),
                        onMore = { prompt = Prompt.Actions(entry.file) },
                    ) {
                        when {
                            state.selecting -> model.toggleSelected(entry.file)
                            entry.isFolder -> model.openFolder(entry.file)
                            Rules.isVideo(entry.file.name) -> model.play(entry.file, onPlay)
                            else -> prompt = Prompt.Actions(entry.file)
                        }
                    }
                }
                if (state.items.isEmpty() && !state.loading) {
                    item {
                        Text(
                            state.error.ifEmpty { if (state.query.isEmpty()) "This folder is empty." else "No matches." },
                            color = Muted,
                        )
                    }
                }
            }
        }
    }

    val close = { prompt = null }
    when (val open = prompt) {
        null -> Unit
        Prompt.NewFolder -> NameDialog("New folder", "", "Create", close) {
            close()
            model.createFolder(it)
        }
        Prompt.Search -> NameDialog("Search this folder and its subfolders", state.query, "Search", close) {
            close()
            model.search(it)
        }
        is Prompt.Rename -> NameDialog("Rename", open.file.name, "Rename", close) {
            close()
            model.rename(open.file, it)
        }
        is Prompt.Actions -> ActionDialog(open.file.name, close) { first ->
            Chip("Copy", first) {
                close()
                model.toClipboard(listOf(open.file), move = false)
            }
            Chip("Move") {
                close()
                model.toClipboard(listOf(open.file), move = true)
            }
            Chip("Rename") { prompt = Prompt.Rename(open.file) }
            Chip("Delete") { prompt = Prompt.Delete(listOf(open.file)) }
            Chip("Details") { prompt = Prompt.Details(open.file) }
        }
        is Prompt.Delete -> {
            val what = open.files.singleOrNull()?.name ?: "${open.files.size} items"
            ActionDialog("Delete $what?", close) { first ->
                Text("Folders are deleted with everything in them. This cannot be undone.", color = Color.White)
                Chip("Cancel", first, onClick = close)
                Chip("Delete permanently") {
                    close()
                    model.delete(open.files)
                }
            }
        }
        is Prompt.Details -> ActionDialog("Details", close) { first ->
            Details(open.file, root?.title.orEmpty())
            Chip("Close", first, onClick = close)
        }
    }
}

@Composable
private fun AccessNeeded(onGrant: () -> Unit) {
    Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(
            "The file manager needs access to all files on this TV, so it can browse, copy, move and delete them.",
            color = Color.White,
            fontSize = 16.sp,
        )
        Chip("Allow file access", active = true, onClick = onGrant)
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            Text(
                "If no settings screen opens, this TV hides it. From a computer connected with adb, run:\n" +
                    "adb shell appops set com.hipotv.player MANAGE_EXTERNAL_STORAGE allow",
                color = Muted,
                fontSize = 13.sp,
            )
        }
    }
}

@Composable
private fun DriveRow(drive: StorageRoot, modifier: Modifier, onClick: () -> Unit) {
    val context = LocalContext.current
    Row(
        modifier.fillMaxWidth().tvClickable(onClick = onClick).padding(18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Icon(Icons.Filled.Storage, contentDescription = null, tint = Accent, modifier = Modifier.size(36.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(drive.title, color = Color.White, fontSize = 18.sp)
            if (drive.total > 0) {
                val used = ((drive.total - drive.free).toFloat() / drive.total).coerceIn(0f, 1f)
                LinearProgressIndicator(progress = { used }, modifier = Modifier.fillMaxWidth())
                Text(
                    "${Formatter.formatFileSize(context, drive.free)} free of " +
                        Formatter.formatFileSize(context, drive.total),
                    color = Muted,
                    fontSize = 13.sp,
                )
            }
        }
    }
}

@Composable
private fun FileRow(
    entry: FileItem,
    selecting: Boolean,
    selected: Boolean,
    showPath: String?,
    modifier: Modifier,
    onMore: () -> Unit,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val icon = when {
        selecting && selected -> Icons.Filled.CheckBox
        selecting -> Icons.Filled.CheckBoxOutlineBlank
        entry.isFolder -> Icons.Filled.Folder
        Rules.isVideo(entry.file.name) -> Icons.Filled.Movie
        else -> Icons.AutoMirrored.Filled.InsertDriveFile
    }
    val date = DateFormat.getMediumDateFormat(context).format(Date(entry.modified))
    val info = listOfNotNull(
        showPath,
        if (entry.isFolder) "Folder" else Formatter.formatFileSize(context, entry.size),
        date,
    ).joinToString("  •  ")
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier.weight(1f).tvClickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            val tint = if (entry.isFolder || selected) Accent else Muted
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(28.dp))
            Column {
                Text(entry.file.name, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(info, color = Faint, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (!selecting) {
            Box(Modifier.tvClickable(onClick = onMore).padding(14.dp)) {
                Icon(Icons.Filled.MoreHoriz, contentDescription = "Actions for ${entry.file.name}", tint = Color.White)
            }
        }
    }
}

/** A dialog whose [content] gives the passed modifier to the control that should start focused. */
@Composable
private fun ActionDialog(title: String, onDismiss: () -> Unit, content: @Composable ColumnScope.(Modifier) -> Unit) {
    Dialog(onDismissRequest = onDismiss) {
        val first = remember(title) { FocusRequester() }
        LaunchedEffect(title) {
            withFrameNanos { }
            runCatching { first.requestFocus() }
        }
        Column(
            Modifier.clip(RoundedCornerShape(16.dp)).background(Panel).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(title, color = Color.White, fontSize = 20.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            content(Modifier.focusRequester(first))
        }
    }
}

@Composable
private fun NameDialog(
    title: String,
    initial: String,
    action: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit,
) {
    var text by remember { mutableStateOf(initial) }
    ActionDialog(title, onDismiss) { first ->
        OutlinedTextField(text, { text = it }, singleLine = true, modifier = first.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip("Cancel", onClick = onDismiss)
            Chip(action) { if (text.isNotBlank()) onConfirm(text) }
        }
    }
}

@Composable
private fun Details(file: File, storage: String) {
    val context = LocalContext.current
    var size by remember(file) { mutableStateOf<Long?>(null) }
    LaunchedEffect(file) { size = withContext(Dispatchers.IO) { FileSystem.size(file) } }
    val folder = file.isDirectory
    val extension = if (folder) "" else file.extension.lowercase()
    val type = when {
        folder -> "Folder"
        else -> MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension) ?: "Unknown"
    }
    val modified = DateFormat.getMediumDateFormat(context).format(Date(file.lastModified()))
    Text(
        "Name: ${file.name}\n" +
            "Extension: ${extension.ifEmpty { "None" }}\n" +
            "Type: $type\n" +
            "Size: ${size?.let { Formatter.formatFileSize(context, it) } ?: "Calculating..."}\n" +
            "Location: ${file.parent}\n" +
            "Storage: $storage\n" +
            "Modified: $modified",
        color = Color.White,
    )
}
