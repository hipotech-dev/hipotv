@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.hipotv.player

import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import android.view.MotionEvent
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.app.PictureInPictureParams
import android.os.Build
import android.util.Rational
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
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
import androidx.media3.common.Tracks
import androidx.lifecycle.repeatOnLifecycle
import androidx.core.content.ContextCompat
import androidx.core.util.Consumer
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.media3.session.MediaController
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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
    /** The shared player lives in HipoPlaybackService; this is only a remote control for it. */
    private var controller: MediaController? = null
    /**
     * Commands go to the manager's live controller when there is one: after a reconnect this screen's own handle can
     * be a dead one for a moment, and a command sent to it would be lost without a sound.
     */
    private val player: Player
        get() = manager.controller?.takeIf { it.isConnected } ?: checkNotNull(controller) { "Player not connected" }

    /** Only the newest request to open a video may change the session. See [LoadGate]. */
    private val loadGate = LoadGate()
    private var loadJob: kotlinx.coroutines.Job? = null

    /** Remote-control logging: every command this screen sends is recorded with its source. */
    private fun cmd(what: String, detail: String = "") = PlaybackLog.command("PlayerActivity", what, detail)
    private val manager get() = (application as HipoApp).playback
    private lateinit var view: PlayerView
    private var ready = false
    private var videos: List<Video> = emptyList()
    private var pip by mutableStateOf(false)
    private var continueBackground by mutableStateOf(true)
    private var swallowedKey = 0
    /** True when Android rebuilt this activity: the player already holds the queue, so only attach to it. */
    private var recreated = false
    private var warnedAudioOnly: String? = null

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
        recreated = savedInstanceState != null
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        aspect = prefs.getInt("aspect", 0).coerceIn(0, aspects.lastIndex)
        seekSeconds = prefs.getInt("seek", 10)

        continueBackground = PlaybackSettings.continueInBackground(this)

        val layout = if (HipoSettings.directVideo.value) R.layout.hipo_player_surface else R.layout.hipo_player_texture
        view = (layoutInflater.inflate(layout, null) as PlayerView).apply {
            // PlayerView keeps a black "shutter" over the picture until it hears the first rendered frame. A
            // view that joins a session already playing may never hear it, which shows black with sound.
            // A transparent shutter lets the decoded picture show whether or not that event arrives.
            setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
            resizeMode = aspects[aspect].second
            setKeepContentOnPlayerReset(true)
            isFocusable = false
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
        // The surface is created only once this view is on screen, which can be after the player was bound to it.
        // Whenever a new surface appears, make sure the player draws on it.
        (view.videoSurfaceView as? SurfaceView)?.holder?.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) = manager.onSurfaceReady(view)
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
            override fun surfaceDestroyed(holder: SurfaceHolder) = Unit
        })
        addOnPictureInPictureModeChangedListener(pipListener)
        setContent { HipoTheme { Screen() } }
        askNotificationPermissionOnce()
        manager.withController(onFailure = {
            if (!isDestroyed) {
                Toast.makeText(this, "Cannot start the player. Please try again.", Toast.LENGTH_LONG).show()
                finish()
            }
        }) { c ->
            // The user may have left before the connection finished: do not listen from a dead screen.
            if (isDestroyed || isFinishing) return@withController
            controller = c
            c.addListener(listener)
            load(c, attachOnly = recreated)
        }
    }

    private val pipListener = Consumer<PictureInPictureModeChangedInfo> { info ->
        pip = info.isInPictureInPictureMode
        if (pip) {
            controls = false
            panel = PlayerPanel.NONE
        } else if (lifecycle.currentState == Lifecycle.State.CREATED) {
            // The PiP window was closed with its X button: that means stop watching.
            manager.pause("PlayerActivity.pipClosed")
            finish()
        }
    }

    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    /** Needed on Android 13+ for the playback notification; Android TV has no such prompt. */
    private fun askNotificationPermissionOnce() {
        if (Build.VERSION.SDK_INT < 33 || packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) return
        if (prefs.getBoolean("asked_notifications", false)) return
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) return
        prefs.edit().putBoolean("asked_notifications", true).apply()
        askNotifications.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Home pressed. With "continue", a supported device keeps the video in a floating window;
        // otherwise audio carries on in the service and the video returns when the app does.
        if (Build.VERSION.SDK_INT >= 26 && continueBackground && ready && controller?.isPlaying == true &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
        ) {
            runCatching {
                enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build())
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        controller?.let { load(it, attachOnly = false) }
    }

    override fun onStart() {
        super.onStart()
        manager.attach(view)
    }

    override fun onResume() {
        super.onResume()
        // Idempotent: does nothing when this view already owns the surface and is bound.
        manager.attach(view)
        view.postDelayed({ if (!isDestroyed) manager.ensurePicture(view) }, PICTURE_CHECK_MS)
    }

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = refresh()

        override fun onPlayerError(error: PlaybackException) {
            controls = true
            val current = videos.getOrNull(player.currentMediaItemIndex)
            val failure = PlaybackFailure.classify(
                error.errorCode,
                knownUnsupportedCodec = current?.status() == Validation.UNSUPPORTED_CODEC,
            )
            val message = failure.message(error.errorCodeName)
            Toast.makeText(this@PlayerActivity, message, Toast.LENGTH_LONG).show()
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_ENDED) {
                controls = true
            }
        }

        // A video track the device cannot decode is dropped without an error. Say so, once per video.
        override fun onTracksChanged(tracks: Tracks) {
            val video = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
            val id = controller?.currentMediaItem?.mediaId
            if (video.isNotEmpty() && video.none { it.isSelected || it.isSupported } && id != null && id != warnedAudioOnly) {
                warnedAudioOnly = id
                Toast.makeText(
                    this@PlayerActivity,
                    "This device cannot decode the picture of this video. Only the sound will play.",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    private fun load(c: MediaController, attachOnly: Boolean) {
        val startId = if (attachOnly) null else intent.getStringExtra(EXTRA_ID)
        val dao = (application as HipoApp).db.videos()
        // A newer request makes every older one stale: a slow database read or thumbnail wait of video A must not
        // finish after video B was chosen and replace it. A resume question for A must not outlive the request either.
        val ticket = loadGate.begin()
        loadJob?.cancel()
        resumePrompt = null
        loadJob = lifecycleScope.launch {
            val liveIds = manager.queueIds(c)
            if (!loadGate.isCurrent(ticket)) return@launch
            val requested = if (startId == null) emptyList() else queue.takeIf { startId in it } ?: listOf(startId)
            val mode = StartMode.valueOf(intent.getStringExtra(EXTRA_START) ?: StartMode.ASK.name)
            val action = PlayerStartPolicy.decide(
                playingId = c.currentMediaItem?.mediaId,
                playingQueue = liveIds,
                requestedId = startId,
                requestedQueue = requested,
                fromBeginning = mode == StartMode.BEGINNING,
                sessionHealthy = !manager.isUnhealthy(c),
            )
            PlaybackLog.ui(
                "PlayerActivity", "load",
                "action=$action requested=$startId playing=${c.currentMediaItem?.mediaId} pos=${c.currentPosition} items=${liveIds.size}",
            )
            if (action == StartAction.ATTACH) {
                // Expanding the mini-player or the notification, or choosing the video that is already
                // playing: show the live session. Nothing is prepared, sought or replaced, so the position
                // and queue are exactly what they were. The stored resume position is older and never wins.
                if (liveIds.isEmpty()) return@launch finish()
                // Only the rows of the queue are read, not the whole library, and in chunks SQLite accepts.
                val byId = dao.getMany(liveIds).associateBy { it.id }
                if (!loadGate.isCurrent(ticket)) return@launch
                videos = liveIds.map { byId[it] ?: Video(it, it, "", "", "", 0, 0, 0) }
                ready = true
                controls = true
                return@launch
            }
            val ids = requested
            val byId = dao.getMany(ids).associateBy { it.id }
            if (!loadGate.isCurrent(ticket)) return@launch
            // Verification gate: a rejected file can never enter the queue, whoever built the list.
            val candidates = ids.mapNotNull { byId[it] }.filter { it.status().usable }
            val index = candidates.indexOfFirst { it.id == startId }
            if (index < 0) {
                Toast.makeText(this@PlayerActivity, "This file is not a playable video.", Toast.LENGTH_LONG).show()
                return@launch finish()
            }
            // A queue can hold thousands of videos; building their items is not work for the main thread.
            // Subtitle files next to the videos around the starting one are found here too: it lists folders.
            val items = withContext(Dispatchers.IO) {
                SidecarSubtitles.attach(
                    applicationContext, candidates, index, candidates.map(HipoPlaybackService::mediaItem),
                )
            }
            // A thumbnail frame being decoded holds a hardware decoder and the drive. Let it finish (at most 2.5 s)
            // before the player asks for the same things.
            kotlinx.coroutines.withTimeoutOrNull(2_500) { ThumbnailStore.awaitIdle() }
            // A drive that was pulled is reported now, before the session is touched: the queue and position that
            // are playing stay exactly as they were instead of being replaced by a video that cannot open.
            if (MediaAvailability.check(this@PlayerActivity, candidates[index].uri) == MediaAvailability.Result.UNAVAILABLE) {
                if (loadGate.isCurrent(ticket)) {
                    Toast.makeText(
                        this@PlayerActivity,
                        "This video is not available. If it is on a USB drive, reconnect the drive and try again.",
                        Toast.LENGTH_LONG,
                    ).show()
                    // Back to the screen it was chosen from; whatever was playing carries on in the mini-player.
                    finish()
                }
                return@launch
            }
            if (!loadGate.isCurrent(ticket)) return@launch
            videos = candidates
            val position = candidates[index].position
            fun begin(from: Long) {
                // Also guards the resume question: answering it for a request that was replaced does nothing.
                if (!loadGate.isCurrent(ticket)) return
                c.shuffleModeEnabled = intent.getBooleanExtra(EXTRA_SHUFFLE, false) || prefs.getBoolean("shuffle", false)
                // Safety net: a picture needs a surface held by this view before the first frame is decoded. After an
                // Exit the service is brand new, so make sure this view is bound to the current player first.
                if (view.player == null) {
                    PlaybackLog.ui("PlayerActivity", "begin without a bound player, attaching")
                    manager.attach(view)
                }
                // Start the decoder first, then give it the screen (see PlaybackManager.holdPicture).
                manager.holdPicture()
                cmd("setMediaItems", "count=${items.size} index=$index from=$from")
                c.setMediaItems(items, index, from)
                cmd("prepare")
                c.prepare()
                c.play()
                ready = true
                controls = true
                view.postDelayed({ if (!isDestroyed) manager.ensurePicture(view) }, PICTURE_CHECK_MS)
            }
            when {
                mode == StartMode.BEGINNING || position <= 0 -> begin(0)
                mode == StartMode.RESUME -> begin(position)
                else -> resumePrompt = ResumePrompt(candidates[index].name, position) {
                    resumePrompt = null
                    begin(it)
                }
            }
        }
    }

    /** The manager reconnected to the same session with a new controller: follow it, so commands do not go to a dead one. */
    private fun rebindIfReconnected() {
        val live = manager.controller?.takeIf { it.isConnected } ?: return
        val old = controller ?: return
        if (live === old) return
        PlaybackLog.ui("PlayerActivity", "rebind controller")
        old.removeListener(listener)
        controller = live
        live.addListener(listener)
    }

    private fun refresh() {
        val p = controller ?: return
        // Playing, paused and loading come from the shared state that the mini-player also shows. The manager's
        // listener on the same controller runs before this screen's, and the half-second loop refreshes it first.
        val shared = manager.state.value
        val duration = p.duration.takeIf { it > 0 } ?: 0
        // Selected video format, read from the track list: the controller has no ExoPlayer.videoFormat.
        val format = p.currentTracks.groups
            .firstOrNull { it.type == C.TRACK_TYPE_VIDEO && it.isSelected }
            ?.let { g -> (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { g.getTrackFormat(it) } }
        ui = PlayerUi(
            index = p.currentMediaItemIndex,
            playing = shared.showsPlaying,
            position = p.currentPosition.coerceAtLeast(0),
            duration = duration,
            repeat = p.repeatMode,
            shuffle = p.shuffleModeEnabled,
            hasNext = p.hasNextMediaItem(),
            speed = p.playbackParameters.speed,
            format = if (format == null) "" else
                "Resolution: ${format.width}x${format.height}\nVideo type: ${format.sampleMimeType}",
        )
    }

    @Composable
    private fun Screen() {
        // Keeps the timeline current. It only runs while the screen is visible.
        LaunchedEffect(Unit) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    delay(500)
                    rebindIfReconnected()
                    manager.refresh()
                    refresh()
                }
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
        val shared by manager.state.collectAsStateWithLifecycle()
        Box(Modifier.fillMaxSize()) {
            AndroidView(factory = { view }, modifier = Modifier.fillMaxSize())
            // Touch screens: a tap on the picture shows or hides the controls.
            Box(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures { tapped() } })
            // A broken video says so, and stays on screen: sound alone is never shown as a working video.
            shared.problem?.let { message ->
                if (!pip) {
                    Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                        Text(
                            message,
                            color = Color.White,
                            fontSize = 18.sp,
                            modifier = Modifier.align(Alignment.TopCenter).padding(top = 24.dp)
                                .background(Color(0xE6000000), RoundedCornerShape(12.dp)).padding(horizontal = 20.dp, vertical = 12.dp),
                        )
                    }
                }
            }
            Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                if (controls && panel == PlayerPanel.NONE && !pip) {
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
            Choice(
                if (continueBackground) "When leaving the player: keep playing" else "When leaving the player: stop",
                false,
            ) {
                continueBackground = !continueBackground
                PlaybackSettings.setContinueInBackground(this, continueBackground)
            },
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
                cmd("seekTo", "playlist index=$i pos=0")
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
            cmd("seekTo", "0 (restart after end)")
            player.seekTo(0)
            player.play()
        } else if (player.playerError != null || manager.state.value.loadingStalled || manager.state.value.pictureMissing) {
            manager.retry("PlayerActivity")
        } else if (player.playWhenReady) {
            cmd("pause", "user toggle")
            player.pause()
        } else {
            // Also the retry for an error or a stalled load.
            cmd("play", "prepare+play")
            player.prepare()
            player.play()
        }
    }

    private fun seek(direction: Int) {
        cmd("seekTo", "relative ${direction * seekSeconds}s from ${player.currentPosition}")
        player.seekTo(Rules.seekTarget(player.currentPosition, direction * seekSeconds * 1000L, player.duration))
        interaction++
        refresh()
    }

    private fun seekTo(fraction: Float) {
        if (player.duration <= 0) return
        cmd("seekTo", "bar fraction=$fraction")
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
        cmd("seekToNextMediaItem")
        player.seekToNextMediaItem()
        player.prepare()
    }

    /** Goes to the previous video; on the first one, restarts it. */
    private fun previous() {
        cmd(if (player.hasPreviousMediaItem()) "seekToPreviousMediaItem" else "seekTo", "0")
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

    /** Remote keys that act on the player. Returns false to let focus navigation handle the key. */
    private fun handleKey(code: Int): Boolean {
        when (code) {
            KeyEvent.KEYCODE_MENU -> {
                parentPanel = PlayerPanel.NONE
                panel = if (panel == PlayerPanel.SETTINGS) PlayerPanel.NONE else PlayerPanel.SETTINGS
            }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> playPause()
            KeyEvent.KEYCODE_MEDIA_PLAY -> { cmd("play", "media key"); player.play() }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> { cmd("pause", "media key"); player.pause() }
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
        // The video surface goes back to the mini-player; playback itself is not touched.
        manager.detach(view)
        // The user's own setting "When leaving the player: stop" ends playback on Back or Home from the
        // player. With it on (the default) nothing is stopped. A rotation or PiP change never stops it.
        if (!continueBackground && !isChangingConfigurations && !pip) {
            PlaybackLog.command("PlayerActivity", "stop", "leaving player with 'stop when leaving' setting")
            manager.stop()
        }
        super.onStop()
    }

    override fun onDestroy() {
        loadGate.invalidate()
        removeOnPictureInPictureModeChangedListener(pipListener)
        controller?.removeListener(listener)
        controller = null
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_ID = "id"
        private const val EXTRA_SHUFFLE = "shuffle"
        private const val EXTRA_START = "start"
        private const val PICTURE_CHECK_MS = 1_500L

        // Held in memory: large playlists exceed the size limit of an Intent.
        private var queue: List<String> = emptyList()

        fun expandIntent(context: Context): Intent =
            Intent(context, PlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)

        /** Opens the full-screen player on whatever is already playing. */
        fun expand(context: Context) = context.startActivity(expandIntent(context))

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
