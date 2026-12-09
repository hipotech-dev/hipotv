package com.hipotv.player

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val keyRows = listOf("ABCDEF", "GHIJKL", "MNOPQR", "STUVWX", "YZ0123", "456789")

/**
 * Search built for a remote: a large on-screen keyboard that works with the D-pad, results that
 * update with every letter, title suggestions, and the last few searches. On a phone the system
 * keyboard is used instead, because it is faster there.
 */
@Composable
internal fun SearchScreen(
    all: List<Video>,
    query: String,
    onQuery: (String) -> Unit,
    memory: FocusMemory,
    open: (List<Video>, Video) -> Unit,
    preview: HoverPreview? = null,
    onFavorite: ((Video) -> Unit)? = null,
) {
    val context = LocalContext.current
    val history = remember { SearchHistory(context) }
    val results = remember(all, query) { Library.search(all, query) }
    val suggestions = remember(all, query) { Library.suggestions(all, query) }
    // A search is worth keeping once it led somewhere.
    val openResult: (List<Video>, Video) -> Unit = { list, video ->
        history.add(query)
        open(list, video)
    }
    val panel: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier) {
            if (query.isBlank()) {
                if (history.items.isEmpty()) {
                    Text(
                        "Search by title, file name, folder, format or quality such as 1080p.",
                        color = Muted,
                        fontSize = 16.sp,
                        modifier = Modifier.padding(vertical = 24.dp),
                    )
                } else {
                    Heading("Recent searches")
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        for (item in history.items) Chip(item) { onQuery(item) }
                        Chip("Clear history") { history.clear() }
                    }
                }
            } else {
                if (suggestions.isNotEmpty()) {
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        for (item in suggestions) Chip(item) { onQuery(item) }
                    }
                }
                Heading("Results (${results.size})")
                Grid(results, "search", memory, openResult, preview, minCard = if (isCompact()) 120.dp else 150.dp, dense = true, onFavorite = onFavorite)
            }
        }
    }

    if (isCompact()) {
        Column {
            OutlinedTextField(
                value = query,
                onValueChange = onQuery,
                label = { Text("Search titles, files and folders") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            panel(Modifier.fillMaxSize())
        }
    } else {
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.width(300.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Box(
                    Modifier.fillMaxWidth().height(48.dp).background(Secondary, RoundedCornerShape(14.dp))
                        .padding(horizontal = 18.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        query.ifEmpty { "Type to search" },
                        color = if (query.isEmpty()) Faint else Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                for (row in keyRows) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (ch in row) KeyButton(ch.toString(), Modifier.weight(1f)) { onQuery(query + ch.lowercaseChar()) }
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    KeyButton("Space", Modifier.weight(2f)) { if (query.isNotEmpty() && !query.endsWith(' ')) onQuery("$query ") }
                    KeyButton("Delete", Modifier.weight(2f)) { onQuery(query.dropLast(1)) }
                    KeyButton("Clear", Modifier.weight(2f)) { onQuery("") }
                }
            }
            panel(Modifier.weight(1f).fillMaxSize())
        }
    }
}

@Composable
private fun KeyButton(label: String, modifier: Modifier, onClick: () -> Unit) {
    Box(
        modifier.height(40.dp).tvClickable(scale = 1.08f, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontSize = if (label.length > 1) 12.sp else 16.sp, color = Color.White, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}
