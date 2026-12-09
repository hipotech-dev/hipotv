package com.hipotv.player

import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusGroup
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.random.Random

internal enum class Section(val title: String, val icon: ImageVector) {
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
    SETTINGS("Settings", Icons.Filled.Settings),
    ABOUT("About HipoTV", Icons.Filled.Info),
}

private enum class Sort(val title: String) {
    NAME("Name"), DATE("Date added"), SIZE("Size"), DURATION("Duration"), LOCATION("Location")
}

private enum class Filter(val title: String) { ALL("All"), UNWATCHED("Unwatched"), WATCHED("Watched") }

/**
 * Case-insensitive without allocating: the old comparators built a new lowercase string for every comparison,
 * which is what made sorting a large library visibly slow. The input is already in name order from the
 * database, so the sort runs close to linear time for the default order.
 */
private val byNameIgnoringCase: Comparator<Video> = compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }

private fun sorted(videos: List<Video>, sort: Sort) = when (sort) {
    Sort.NAME -> videos.sortedWith(byNameIgnoringCase)
    Sort.DATE -> videos.sortedByDescending { it.dateAdded }
    Sort.SIZE -> videos.sortedByDescending { it.size }
    Sort.DURATION -> videos.sortedByDescending { it.duration }
    Sort.LOCATION -> videos.sortedWith(
        compareBy<Video> { it.volume }
            .thenBy(String.CASE_INSENSITIVE_ORDER) { it.folder }
            .then(byNameIgnoringCase),
    )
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

@Composable
fun HipoScreen(
    model: MainViewModel,
    files: FilesViewModel,
    resumeCount: Int,
    launchCount: Int,
    onPlay: (List<Video>, Video, Boolean, StartMode) -> Unit,
    onRename: (Video, String) -> Unit,
    onDelete: (Video) -> Unit,
    onGrant: () -> Unit,
    onAddFolder: () -> Unit,
    onGrantFiles: () -> Unit,
    /** Settings > Exit: stops playback and closes everything. */
    onExit: () -> Unit,
    /** Back twice on Home: leaves the app and follows the "keep playing" setting. Never the same as Exit. */
    onLeave: () -> Unit,
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val libraryView by model.library.collectAsStateWithLifecycle()
    val scanning by model.scanning.collectAsStateWithLifecycle()
    val message by model.message.collectAsStateWithLifecycle()
    val playlists by model.playlists.collectAsStateWithLifecycle()
    val entries by model.entries.collectAsStateWithLifecycle()
    val fileChanges by files.libraryChanges.collectAsStateWithLifecycle()
    // Derived off the main thread by the view model; a progress write during playback no longer re-sorts the library here.
    val view = libraryView ?: LibraryView.EMPTY
    val all = view.all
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
    val loading = libraryView == null || (scanning && all.isEmpty())
    val memory = remember { FocusMemory() }
    val homeButton = remember { FocusRequester() }
    val railCurrent = remember { FocusRequester() }
    val scope = rememberCoroutineScope()

    // --- Startup intro: it overlays a home screen that is already being built. ---
    val showIntro = remember { !Startup.consumed && HipoSettings.startupAnimation.value }
    var introDone by remember { mutableStateOf(!showIntro) }
    LaunchedEffect(Unit) {
        if (!Startup.consumed) {
            Startup.consumed = true
            if (HipoSettings.startupSound.value) StartupSound.play(context, HipoSettings.volume)
        }
    }

    // --- Card previews: one coordinator and one reusable preview player for every grid and row. ---
    val manager = remember { (context.applicationContext as HipoApp).playback }
    val preview = remember {
        HoverPreview(
            context.applicationContext,
            mainShowsPicture = { manager.isPlayingVideoPicture() },
            mainIsPlaying = { manager.state.value.playing },
        )
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, preview) {
        // Leaving the screen or the app ends the preview and frees its decoder. The playback session is not touched.
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) preview.shutdown("app stopped") }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            preview.shutdown("screen disposed")
        }
    }
    LaunchedEffect(selected, introDone) {
        if (selected != null || !introDone) preview.stop("popup or intro")
    }
    // A page change ends the preview of the card that was on the old page.
    LaunchedEffect(section, playlist, customId) { preview.stop("page changed") }
    // Turning previews off, or changing their sound, reaches a running clip at once.
    LaunchedEffect(HipoSettings.previewAutoplay.value, HipoSettings.previewSound.value) { preview.onSettingsChanged() }

    // Opening the player ends any preview first, so its audio and decoder are gone before the player starts.
    val play: (List<Video>, Video, Boolean, StartMode) -> Unit = { list, video, shuffle, mode ->
        // Release the preview player completely, so its decoder is free before the real player opens.
        preview.onOpen(video.id)
        preview.shutdown("player opening")
        onPlay(list, video, shuffle, mode)
    }

    // --- Hero banner ---
    val seed = rememberSaveable { Random.nextLong() }
    val hero = remember { HeroState(scope) }
    val homeList = rememberLazyListState()
    val byId = view.byId
    val heroPick = remember(all, seed) { Library.heroPick(all, Random(seed)) }
    val followed = hero.followedId?.let { byId[it] }
    val heroVideo = followed ?: heroPick?.video
    val heroFollowing = followed != null && followed.id != heroPick?.video?.id
    val heroOn = HipoSettings.heroBanner.value && section == Section.HOME && heroVideo != null && !loading
    val scrolledPast by remember { derivedStateOf { homeList.firstVisibleItemIndex > 0 } }

    // --- Sidebar ---
    val autoHide = HipoSettings.sidebarAutoHide.value
    val pinned = HipoSettings.sidebarPinned.value
    val delayStep = HipoSettings.sidebarDelay.value
    var railFocused by remember { mutableStateOf(false) }
    var railOpen by remember { mutableStateOf(!autoHide || pinned) }
    // Set when a destination is chosen in the sidebar; cleared once focus has left it. Without it the
    // sidebar stayed open because focus was still on the item that had just been pressed.
    var selectionDismissed by remember { mutableStateOf(false) }
    val contentFocus = remember { FocusRequester() }
    LaunchedEffect(railFocused) { if (!railFocused) selectionDismissed = false }
    LaunchedEffect(railFocused, pinned, autoHide, delayStep, selectionDismissed) {
        when (SidebarPolicy.next(railFocused, pinned, autoHide, selectionDismissed)) {
            SidebarAction.OPEN -> railOpen = true
            SidebarAction.CLOSE_NOW -> railOpen = false
            SidebarAction.CLOSE_AFTER_DELAY -> {
                if (railOpen) delay(HipoSettings.collapseDelayMs)
                railOpen = false
            }
        }
    }
    /** Moves the remote from the sidebar into the page, waiting for the new page to be laid out. */
    val focusContent: () -> Unit = {
        scope.launch {
            repeat(2) { withFrameNanos { } }
            runCatching { contentFocus.requestFocus() }
            withFrameNanos { }
            // If the request did not take focus out of the sidebar, step out of it to the right.
            if (railFocused) focusManager.moveFocus(FocusDirection.Right)
        }
    }
    val shifted = pinned || !autoHide
    val contentStart by animateDpAsState(
        if (shifted) RAIL_OPEN else RAIL_CLOSED,
        if (HipoSettings.sidebarAnimation.value && !HipoSettings.reducedMotion.value) tween(240) else tween(0),
        label = "contentStart",
    )

    // A remote needs a starting point; on a phone a focus outline would only be noise.
    var startFocusDone by remember { mutableStateOf(false) }
    LaunchedEffect(introDone, loading, heroOn) {
        if (!introDone || startFocusDone || compact || loading) return@LaunchedEffect
        withFrameNanos { }
        if (heroOn) {
            memory.last = HERO_PLAY
            memory.restore()
        } else {
            runCatching { homeButton.requestFocus() }
        }
        startFocusDone = true
    }
    LaunchedEffect(resumeCount) { memory.restore() }
    // The file manager changed videos on storage.
    LaunchedEffect(fileChanges) { if (fileChanges > 0) model.scan() }
    // Lowest priority: Back on a bare Home page. Popups, players and the sidebar are handled before it.
    val exitPolicy = remember { DoubleBackExit() }
    BackHandler(enabled = section == Section.HOME && playlist == null && customId == null) {
        if (exitPolicy.onBack(SystemClock.elapsedRealtime())) {
            onLeave()
        } else {
            Toast.makeText(context, "Press Back again to exit", Toast.LENGTH_SHORT).show()
        }
    }
    BackHandler(enabled = section != Section.HOME || playlist != null || customId != null) {
        if (playlist != null || customId != null) {
            playlist = null
            customId = null
        } else {
            section = Section.HOME
            runCatching { homeButton.requestFocus() }
        }
    }

    // Back with the sidebar open closes it first.
    BackHandler(enabled = !compact && railFocused && railOpen && !pinned && autoHide) {
        selectionDismissed = true
        focusContent()
    }
    // Launching from the launcher again starts from a clean Home: no stale popup, sidebar or page.
    LaunchedEffect(launchCount) {
        if (launchCount == 0) return@LaunchedEffect
        section = Section.HOME
        playlist = null
        customId = null
        selected = null
        more = false
        query = ""
        selectionDismissed = false
        railOpen = !autoHide || pinned
        exitPolicy.reset()
        memory.last = if (heroOn) HERO_PLAY else null
        memory.restore()
        if (!heroOn && !compact) {
            withFrameNanos { }
            runCatching { homeButton.requestFocus() }
        }
    }

    val open: (List<Video>, Video) -> Unit = { list, video -> selected = list to video }

    val go: (Section) -> Unit = {
        section = it
        playlist = null
        customId = null
        more = false
        // A remembered card from the page we just left would pull focus back later.
        memory.pending = null
        if (!compact) {
            if (railFocused) selectionDismissed = true
            focusContent()
        }
    }

    val header: @Composable (String?) -> Unit = { title ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (title != null) {
                Text(
                    title,
                    color = Color.White,
                    fontSize = if (compact) 20.sp else 28.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            } else {
                Spacer(Modifier.weight(1f))
            }
            HeaderButton(Icons.Filled.Search, "Search", !compact) { go(Section.SEARCH) }
            if (scanning) HeaderButton(Icons.Filled.Close, "Cancel scan", !compact) { model.cancelScan() }
            else HeaderButton(Icons.Filled.Refresh, "Scan", !compact) { model.scan() }
            HeaderButton(Icons.Filled.CreateNewFolder, "Add folder", !compact) { onAddFolder() }
            if (!model.scanner.hasPermission()) {
                HeaderButton(Icons.Filled.LockOpen, "Grant access", !compact) { onGrant() }
            }
            HeaderButton(Icons.Filled.Settings, "Settings", !compact) { go(Section.SETTINGS) }
        }
    }

    val page: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier.padding(horizontal = if (compact) 12.dp else 20.dp).padding(top = if (compact) 8.dp else 14.dp)) {
            header(if (section == Section.HOME) null else section.title)
            if (scanning) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp), color = Accent)
            // The home page stays quiet unless something is happening.
            if (scanning || section != Section.HOME) {
                Text(
                    message,
                    color = Faint,
                    fontSize = 12.sp,
                    maxLines = 1,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
            }

            PageTransition(Triple(section, playlist, customId)) {
                if (loading && section != Section.FILES && section != Section.PLAYLISTS &&
                    section != Section.SETTINGS && section != Section.ABOUT
                ) {
                    SkeletonGrid()
                } else when (section) {
                    Section.HOME -> Home(
                        view = view,
                        scanning = scanning,
                        listState = homeList,
                        seed = seed,
                        hero = if (heroOn) heroVideo else null,
                        heroLabel = heroLabel(heroPick?.reason, heroFollowing),
                        memory = memory,
                        preview = preview,
                        onFollow = { if (HipoSettings.heroBanner.value) hero.follow(it) },
                        onHeroPlay = { video, mode -> play(all, video, false, mode) },
                        onFavorite = { model.toggleFavorite(it) },
                        open = open,
                        custom = playlists,
                        entries = entries,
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
                    Section.SEARCH -> SearchScreen(all, query, { query = it }, memory, open, preview) { model.toggleFavorite(it.id) }
                    Section.SETTINGS -> SettingsScreen(model, scanning, onAddFolder, onGrant, onExit)
                    Section.ABOUT -> AboutScreen(all)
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
                        preview = preview,
                        onPlayAll = { list, shuffle ->
                            val first = if (shuffle) list.random() else list.first()
                            play(list, first, shuffle, StartMode.ASK)
                        },
                    )
                    Section.FILES -> FilesScreen(
                        model = files,
                        resumeCount = resumeCount,
                        scanning = scanning,
                        onGrant = onGrantFiles,
                        onPlay = { list, video -> play(list, video, false, StartMode.ASK) },
                    )
                    else -> {
                        val natural = section == Section.RECENT || section == Section.CONTINUE ||
                            section == Section.HISTORY
                        val shown = remember(view, section, sort, filter) {
                            val base = when (section) {
                                Section.INTERNAL -> view.internal
                                Section.EXTERNAL -> view.external
                                Section.FAVORITES -> view.favorites
                                Section.RECENT -> view.recentlyAdded
                                Section.CONTINUE -> view.continueWatching
                                Section.HISTORY -> view.history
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
                            Grid(shown, section.name, memory, open, preview) { model.toggleFavorite(it.id) }
                        }
                    }
                }
            }
        }
    }

    HipoTheme {
        Surface(Modifier.fillMaxSize(), color = Backdrop) {
            // Keeps content clear of a phone's status and navigation bars; TVs have none.
            Box(
                Modifier.safeDrawingPadding().onPreviewKeyEvent { e ->
                    // Menu opens the sidebar from anywhere.
                    if (!compact && e.type == KeyEventType.KeyUp && e.key == Key.Menu) {
                        runCatching { (if (section == Section.HOME) homeButton else railCurrent).requestFocus() }
                        true
                    } else {
                        false
                    }
                },
            ) {
                if (compact) {
                    Column {
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            if (heroOn) HeroBackdrop(heroVideo, if (scrolledPast) 0.35f else 1f, Modifier.fillMaxWidth().fillMaxHeight(0.7f))
                            page(Modifier.fillMaxSize())
                        }
                        // Above the bottom bar, so neither covers the other.
                        MiniPlayer()
                        BottomBar(section, Modifier.focusRequester(homeButton), go) { more = true }
                    }
                } else {
                    Column {
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            if (heroOn) HeroBackdrop(heroVideo, if (scrolledPast) 0.35f else 1f, Modifier.fillMaxWidth().fillMaxHeight(0.78f))
                            page(
                                Modifier.fillMaxSize().padding(start = contentStart)
                                    .focusRequester(contentFocus).focusGroup(),
                            )
                            NavRail(
                                current = section,
                                expanded = railOpen,
                                pinned = shifted,
                                modifier = Modifier.align(Alignment.CenterStart),
                                homeButton = homeButton,
                                currentItem = railCurrent,
                                onFocusChange = { railFocused = it },
                                onNavigate = { if (selectionDismissed) selectionDismissed = false },
                                onTogglePin = { HipoSettings.toggle(HipoSettings.sidebarPinned) },
                                onSelect = go,
                            )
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
            val video = byId[chosen.id]
            if (video == null) {
                LaunchedEffect(chosen.id) { close() }
            } else {
                val related = remember(all, video.id) {
                    all.filter { it.id != video.id && it.volume == video.volume && it.folder == video.folder }.take(12)
                }
                MediaDialog(
                    video = video,
                    playlists = playlists,
                    entries = entries,
                    onDismiss = close,
                    onPlay = { mode ->
                        close()
                        play(list, video, false, mode)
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
                    related = related,
                    onOpenRelated = { other -> selected = (listOf(video) + related) to other },
                )
            }
        }

        // The update card opens only once the intro is over, and never on top of the full-screen player.
        if (introDone) UpdatePromptHost(remember { (context.applicationContext as HipoApp).updates })

        if (!introDone) {
            StartupIntro { skipped ->
                if (skipped) StartupSound.stop()
                introDone = true
            }
        }
    }
}

@Composable
internal fun Heading(text: String) {
    Text(
        text,
        fontSize = 20.sp,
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
        Modifier.tvClickable(fill = Color.Transparent, onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp),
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

/** A short fade and rise whenever the page changes, unless transitions are off or motion is reduced. */
@Composable
private fun PageTransition(key: Any, content: @Composable ColumnScope.() -> Unit) {
    val animate = HipoSettings.interfaceTransitions.value && !HipoSettings.reducedMotion.value
    val shown = remember(key) { Animatable(if (animate) 0f else 1f) }
    LaunchedEffect(key, animate) { if (animate) shown.animateTo(1f, tween(220)) else shown.snapTo(1f) }
    Column(
        Modifier.fillMaxSize().graphicsLayer {
            alpha = shown.value
            translationY = (1f - shown.value) * 24f
        },
        content = content,
    )
}

@Composable
internal fun PlaylistCard(title: String, subtitle: String, modifier: Modifier, cover: Video?, onClick: () -> Unit) {
    Column(modifier.tvClickable(scale = 1.06f, onClick = onClick)) {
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
internal fun Grid(
    videos: List<Video>,
    tag: String,
    memory: FocusMemory,
    open: (List<Video>, Video) -> Unit,
    preview: HoverPreview? = null,
    minCard: Dp? = null,
    dense: Boolean = false,
    onFavorite: ((Video) -> Unit)? = null,
) {
    if (videos.isEmpty()) {
        Text("Nothing here yet.", color = Muted, modifier = Modifier.padding(vertical = 24.dp))
        return
    }
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minCard ?: gridCardMin()),
        contentPadding = PaddingValues(8.dp),
        horizontalArrangement = Arrangement.spacedBy(if (dense) 10.dp else 16.dp),
        verticalArrangement = Arrangement.spacedBy(if (dense) 10.dp else 16.dp),
    ) {
        items(videos, key = { it.id }) { v ->
            VideoCard(v, Modifier.remembered(memory, "$tag/${v.id}"), preview = preview, onFavorite = onFavorite, dense = dense) { open(videos, v) }
        }
    }
}
