@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.hipotv.player

import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import android.view.MotionEvent
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val aspects = listOf(
    "Fit" to AspectRatioFrameLayout.RESIZE_MODE_FIT,
    "Fill" to AspectRatioFrameLayout.RESIZE_MODE_FILL,
    "Zoom" to AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
)
private val speeds = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)
private val seekChoices = listOf(5, 10, 15, 30)
/** How playback of the first video begins. */
enum class StartMode { ASK, RESUME, BEGINNING }

private class ResumePrompt(val name: String, val position: Long, val begin: (Long) -> Unit)

private val repeatModes = listOf(Player.REPEAT_MODE_OFF, Player.REPEAT_MODE_ONE, Player.REPEAT_MODE_ALL)

class PlayerActivity : ComponentActivity() {
    private lateinit var player: ExoPlayer
    private lateinit var view: PlayerView
    private var ready = false
    private var videos: List<Video> = emptyList()
    private val durations = HashMap<String, Long>()
    private var swallowedKey = 0

    private var ui by mutableStateOf(PlayerUi())
    private var controls by mutableStateOf(false)
    private var panel by mutableStateOf(PlayerPanel.NONE)
    private var interaction by mutableIntStateOf(0)
    private var aspect by mutableIntStateOf(0)
    private var seekSeconds by mutableIntStateOf(10)
    private var resumePrompt by mutableStateOf<ResumePrompt?>(null)

    // Where Back goes from a panel, and which control regains focus afterwards.
    private var parentPanel = PlayerPanel.NONE
    private var lastControl = PLAY_CONTROL

    private val prefs by lazy { getSharedPreferences("player", Context.MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        aspect = prefs.getInt("aspect", 0).coerceIn(0, aspects.lastIndex)
        seekSeconds = prefs.getInt("seek", 10)

        player = ExoPlayer.Builder(this).build()
        player.setPlaybackSpeed(prefs.getFloat("speed", 1f))
        player.repeatMode = prefs.getInt("repeat", Player.REPEAT_MODE_OFF)
        player.shuffleModeEnabled = intent.getBooleanExtra(EXTRA_SHUFFLE, false) || prefs.getBoolean("shuffle", false)

        view = PlayerView(this).apply {
            this.player = this@PlayerActivity.player
            useController = false
            resizeMode = aspects[aspect].second
            isFocusable = false
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
        player.addListener(listener)
        setContent { HipoTheme { Screen() } }
        load()
    }

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = refresh()

        override fun onPlayerError(error: PlaybackException) {
            controls = true
            Toast.makeText(
                this@PlayerActivity,
                "Cannot play this video. The TV may not support its codec, " +
                    "or the file is unavailable (${error.errorCodeName}).",
                Toast.LENGTH_LONG,
            ).show()
        }

        // Save the video being left when playback moves on.
        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            val id = oldPosition.mediaItem?.mediaId ?: return
            if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
                save(id, oldPosition.positionMs, oldPosition.positionMs)
            } else if (oldPosition.mediaItemIndex != newPosition.mediaItemIndex) {
                save(id, oldPosition.positionMs, durations[id] ?: 0)
            }
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_ENDED) {
                saveCurrent()
                controls = true
            }
        }
    }

    private fun load() {
        val startId = intent.getStringExtra(EXTRA_ID) ?: return finish()
        val dao = (application as HipoApp).db.videos()
        lifecycleScope.launch {
            val ids = queue.takeIf { startId in it } ?: listOf(startId)
            val byId = dao.all().associateBy { it.id }
            videos = ids.mapNotNull { byId[it] }
            val index = videos.indexOfFirst { it.id == startId }
            if (index < 0) return@launch finish()
            val items = videos.map {
                MediaItem.Builder().setMediaId(it.id).setUri(Uri.parse(it.uri)).build()
            }
            val position = videos[index].position
            fun begin(from: Long) {
                player.setMediaItems(items, index, from)
                player.prepare()
                player.play()
                ready = true
                controls = true
            }
            val mode = StartMode.valueOf(intent.getStringExtra(EXTRA_START) ?: StartMode.ASK.name)
            when {
                mode == StartMode.BEGINNING || position <= 0 -> begin(0)
                mode == StartMode.RESUME -> begin(position)
                else -> resumePrompt = ResumePrompt(videos[index].name, position) {
                    resumePrompt = null
                    begin(it)
                }
            }
        }
    }

    private fun refresh() {
        val duration = player.duration.takeIf { it > 0 } ?: 0
        val id = player.currentMediaItem?.mediaId
        if (id != null && duration > 0 && durations.put(id, duration) == null) {
            val app = application as HipoApp
            app.scope.launch { app.db.videos().fillDuration(id, duration) }
        }
        val format = player.videoFormat
        ui = PlayerUi(
            index = player.currentMediaItemIndex,
            playing = player.playWhenReady && player.playbackState != Player.STATE_ENDED,
            position = player.currentPosition.coerceAtLeast(0),
            duration = duration,
            repeat = player.repeatMode,
            shuffle = player.shuffleModeEnabled,
            hasNext = player.hasNextMediaItem(),
            speed = player.playbackParameters.speed,
            format = if (format == null) "" else
                "Resolution: ${format.width}x${format.height}\nVideo type: ${format.sampleMimeType}",
        )
    }

    @Composable
    private fun Screen() {
        // Keeps the timeline current and saves progress about every ten seconds.
        LaunchedEffect(Unit) {
            var ticks = 0
            while (true) {
                delay(500)
                refresh()
                if (player.isPlaying && ++ticks % 20 == 0) saveCurrent()
            }
        }
        LaunchedEffect(controls, panel, interaction, ui.playing) {
            if (controls && panel == PlayerPanel.NONE && ui.playing) {
                delay(5000)
                hideControls()
            }
        }
        BackHandler {
            when {
                panel != PlayerPanel.NONE -> closePanel()
                controls -> hideControls()
                else -> finish()
            }
        }
        val video = videos.getOrNull(ui.index)
        Box(Modifier.fillMaxSize()) {
            AndroidView(factory = { view }, modifier = Modifier.fillMaxSize())
            // Touch screens: a tap on the picture shows or hides the controls.
            Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { tapped() } })
            Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                if (controls && panel == PlayerPanel.NONE) {
                    IconControl(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        "Back",
                        Modifier.align(Alignment.TopStart).padding(24.dp),
                    ) { finish() }
                    ControlBar(
                        ui = ui,
                        title = video?.name.orEmpty(),
                        seekSeconds = seekSeconds,
                        initialControl = lastControl,
                        onFocus = { lastControl = it },
                        onPrevious = { previous() },
                        onSeek = { seek(it) },
                        onSeekTo = { seekTo(it) },
                        onPlayPause = { playPause() },
                        onNext = { next() },
                        onRepeat = { cycleRepeat() },
                        onShuffle = { toggleShuffle() },
                        onPanel = { openPanel(it) },
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }
                val side = Modifier.align(Alignment.CenterEnd)
                if (panel == PlayerPanel.INFO && video != null) {
                    InfoPanel(video, ui, side) { closePanel() }
                } else if (panel != PlayerPanel.NONE) {
                    ChoicePanel(panel.title, choices(panel), side)
                }
            }
        }
        resumePrompt?.let { prompt ->
            ResumeDialog(
                prompt.name,
                prompt.position,
                onResume = { prompt.begin(prompt.position) },
                onRestart = { prompt.begin(0) },
                onCancel = { finish() },
            )
        }
    }

    private fun openPanel(next: PlayerPanel) {
        parentPanel = if (panel == PlayerPanel.SETTINGS) PlayerPanel.SETTINGS else PlayerPanel.NONE
        panel = next
    }

    private fun closePanel() {
        panel = parentPanel
        parentPanel = PlayerPanel.NONE
    }

    private fun hideControls() {
        controls = false
        lastControl = PLAY_CONTROL
    }

    private fun choices(which: PlayerPanel): List<Choice> = when (which) {
        PlayerPanel.SETTINGS -> listOf(
            Choice("Playback speed: ${ui.speed}x", false) { openPanel(PlayerPanel.SPEED) },
            Choice("Aspect ratio: ${aspects[aspect].first}", false) { openPanel(PlayerPanel.ASPECT) },
            Choice("Subtitle tracks", false) { openPanel(PlayerPanel.SUBTITLES) },
            Choice("Audio tracks", false) { openPanel(PlayerPanel.AUDIO) },
            Choice(repeatLabel(ui.repeat), false) { cycleRepeat() },
            Choice(if (ui.shuffle) "Shuffle: On" else "Shuffle: Off", false) { toggleShuffle() },
            Choice("Seek interval: ${seekSeconds}s", false) { openPanel(PlayerPanel.SEEK) },
            Choice("Video and player information", false) { openPanel(PlayerPanel.INFO) },
        )
        PlayerPanel.SPEED -> speeds.map { speed ->
            Choice("${speed}x", speed == ui.speed) {
                player.setPlaybackSpeed(speed)
                prefs.edit().putFloat("speed", speed).apply()
                closePanel()
            }
        }
        PlayerPanel.ASPECT -> aspects.mapIndexed { i, (name, mode) ->
            Choice(name, i == aspect) {
                aspect = i
                view.resizeMode = mode
                prefs.edit().putInt("aspect", i).apply()
                closePanel()
            }
        }
        PlayerPanel.SEEK -> seekChoices.map { seconds ->
            Choice("$seconds seconds", seconds == seekSeconds) {
                seekSeconds = seconds
                prefs.edit().putInt("seek", seconds).apply()
                closePanel()
            }
        }
        PlayerPanel.SUBTITLES -> trackChoices(C.TRACK_TYPE_TEXT)
        PlayerPanel.AUDIO -> trackChoices(C.TRACK_TYPE_AUDIO)
        PlayerPanel.PLAYLIST -> videos.mapIndexed { i, v ->
            Choice(v.name, i == ui.index) {
                player.seekTo(i, 0)
                player.prepare()
                player.play()
                closePanel()
            }
        }
        else -> emptyList()
    }

    private fun trackChoices(type: Int): List<Choice> {
        val list = mutableListOf<Choice>()
        val disabled = type in player.trackSelectionParameters.disabledTrackTypes
        for (group in player.currentTracks.groups) {
            if (group.type != type) continue
            for (i in 0 until group.length) {
                if (!group.isTrackSupported(i)) continue
                val format = group.getTrackFormat(i)
                val label = listOfNotNull(format.label, format.language)
                    .joinToString(" - ")
                    .ifEmpty { "Track ${list.size + 1}" }
                list.add(
                    Choice(label, !disabled && group.isTrackSelected(i)) {
                        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                            .setTrackTypeDisabled(type, false)
                            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, i))
                            .build()
                        closePanel()
                    },
                )
            }
        }
        if (type == C.TRACK_TYPE_TEXT && list.isNotEmpty()) {
            list.add(
                0,
                Choice("Off", disabled) {
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                        .setTrackTypeDisabled(type, true)
                        .build()
                    closePanel()
                },
            )
        }
        return list
    }

    private fun playPause() {
        if (player.playbackState == Player.STATE_ENDED) {
            player.seekTo(0)
            player.play()
        } else if (player.playWhenReady && player.playerError == null) {
            player.pause()
        } else {
            player.prepare()
            player.play()
        }
    }

    private fun seek(direction: Int) {
        player.seekTo(Rules.seekTarget(player.currentPosition, direction * seekSeconds * 1000L, player.duration))
        interaction++
        refresh()
    }

    private fun seekTo(fraction: Float) {
        if (player.duration <= 0) return
        player.seekTo((player.duration * fraction).toLong())
        interaction++
        refresh()
    }

    private fun tapped() {
        if (!ready) return
        when {
            panel != PlayerPanel.NONE -> closePanel()
            controls -> hideControls()
            else -> controls = true
        }
    }

    private fun next() {
        if (!player.hasNextMediaItem()) return
        player.seekToNextMediaItem()
        player.prepare()
    }

    /** Goes to the previous video; on the first one, restarts it. */
    private fun previous() {
        if (player.hasPreviousMediaItem()) player.seekToPreviousMediaItem() else player.seekTo(0)
        player.prepare()
    }

    private fun cycleRepeat() {
        player.repeatMode = repeatModes[(repeatModes.indexOf(player.repeatMode) + 1) % repeatModes.size]
        prefs.edit().putInt("repeat", player.repeatMode).apply()
        refresh()
    }

    private fun toggleShuffle() {
        player.shuffleModeEnabled = !player.shuffleModeEnabled
        prefs.edit().putBoolean("shuffle", player.shuffleModeEnabled).apply()
        refresh()
    }

    private fun save(id: String, position: Long, duration: Long) {
        val app = application as HipoApp
        app.scope.launch {
            val total = if (duration > 0) duration else app.db.videos().get(id)?.duration ?: 0
            // Skipping past a video must not erase where the viewer had got to.
            if (position < 5_000 && !Rules.isWatched(position, total)) return@launch
            app.db.videos().saveProgress(
                id,
                Rules.resumePosition(position, total),
                Rules.isWatched(position, total),
                System.currentTimeMillis(),
            )
        }
    }

    private fun saveCurrent() {
        // A failed or unprepared player must not overwrite the stored position.
        if (!ready || player.playerError != null || player.duration <= 0) return
        val id = player.currentMediaItem?.mediaId ?: return
        save(id, player.currentPosition, player.duration)
    }

    /** Remote keys that act on the player. Returns false to let focus navigation handle the key. */
    private fun handleKey(code: Int): Boolean {
        when (code) {
            KeyEvent.KEYCODE_MENU -> {
                parentPanel = PlayerPanel.NONE
                panel = if (panel == PlayerPanel.SETTINGS) PlayerPanel.NONE else PlayerPanel.SETTINGS
            }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> playPause()
            KeyEvent.KEYCODE_MEDIA_PLAY -> player.play()
            KeyEvent.KEYCODE_MEDIA_PAUSE -> player.pause()
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> seek(1)
            KeyEvent.KEYCODE_MEDIA_REWIND -> seek(-1)
            KeyEvent.KEYCODE_MEDIA_NEXT -> next()
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> previous()
            else -> {
                if (controls || panel != PlayerPanel.NONE) return false
                when (code) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> seek(-1)
                    KeyEvent.KEYCODE_DPAD_RIGHT -> seek(1)
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> Unit
                    else -> return false
                }
            }
        }
        controls = true
        return true
    }

    // Lint false positive: overriding Activity.dispatchKeyEvent is public Android API.
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        interaction++
        if (event.action == KeyEvent.ACTION_DOWN && ready && handleKey(event.keyCode)) {
            swallowedKey = event.keyCode
            return true
        }
        // The release of a handled key must not click the control that just gained focus.
        if (event.action == KeyEvent.ACTION_UP && event.keyCode == swallowedKey) {
            swallowedKey = 0
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    // Touching a control restarts the countdown that hides them, as a remote key does.
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_DOWN) interaction++
        return super.dispatchTouchEvent(event)
    }

    override fun onStop() {
        saveCurrent()
        player.pause()
        super.onStop()
    }

    override fun onDestroy() {
        player.release()
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_ID = "id"
        private const val EXTRA_SHUFFLE = "shuffle"
        private const val EXTRA_START = "start"

        // Held in memory: large playlists exceed the size limit of an Intent.
        private var queue: List<String> = emptyList()

        fun start(context: Context, list: List<Video>, video: Video, shuffle: Boolean, mode: StartMode) {
            queue = list.map { it.id }
            context.startActivity(
                Intent(context, PlayerActivity::class.java)
                    .putExtra(EXTRA_ID, video.id)
                    .putExtra(EXTRA_SHUFFLE, shuffle)
                    .putExtra(EXTRA_START, mode.name),
            )
        }
    }
}
