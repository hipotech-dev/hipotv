@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.hipotv.player

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Bundle
import android.os.SystemClock
import androidx.core.app.ServiceCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.concurrent.Executors

/**
 * Owns the one ExoPlayer. The full-screen player, the mini-player, the notification and remote
 * controls are all controllers of this session, so playback survives screens and activities.
 * It also saves progress, because the activity that started playback may be long gone.
 */
class HipoPlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private lateinit var player: ExoPlayer
    private val handler = Handler(Looper.getMainLooper())
    private val durations = HashMap<String, Long>()
    private val app get() = application as HipoApp
    private val prefs by lazy { getSharedPreferences(PREFS, Context.MODE_PRIVATE) }

    /** Set by an explicit Exit. From then on nothing may write the queue back or start anything. */
    @Volatile private var exiting = false

    /**
     * Saving the queue writes up to the whole library to Room, so it must not run on the main thread, and
     * writes must stay in order: one thread. After an Exit every write that has not started yet checks [exiting]
     * and does nothing, and the forget is queued on the same thread after them, so a late write can never bring a
     * forgotten queue back.
     */
    private val queueWriter = Executors.newSingleThreadExecutor { r -> Thread(r, "hipo-queue").apply { isDaemon = true } }

    /** The ids need saving again: the queue changed, or nothing has been saved in this service yet. Main thread only. */
    private var queueDirty = true

    private val ticker = object : Runnable {
        override fun run() {
            saveCurrent()
            handler.postDelayed(this, SAVE_INTERVAL_MS)
        }
    }

    /** Fixes a load that stops making progress by itself, step by step. See [StallRecoveryPolicy]. */
    private val recovery = StallRecoveryPolicy()

    /** The video the last first frame belonged to. */
    private var firstFrameOf: String? = null

    private val frozenPicture = FrozenPicturePolicy()

    private val watchTick = object : Runnable {
        override fun run() {
            watchLoading()
            handler.postDelayed(this, WATCH_INTERVAL_MS)
        }
    }

    private fun watchLoading() {
        if (exiting || player.mediaItemCount == 0) {
            PlaybackPriority.report(false, SystemClock.elapsedRealtime())
            return
        }
        val now = SystemClock.elapsedRealtime()
        val state = player.playbackState
        val loading = player.playWhenReady && state == Player.STATE_BUFFERING
        // Thumbnail and scan work waits while a video is starting.
        PlaybackPriority.report(loading, now)
        // A picture is being decoded right now: thumbnail work then runs one frame at a time (see ThumbnailStore).
        PlaybackPriority.videoPlaying = player.isPlaying && player.videoFormat != null
        watchPicture(now)
        if (state == Player.STATE_READY) {
            recovery.onHealthy()
            if (PlaybackStateHub.gaveUp.value != null) PlaybackStateHub.gaveUp.value = null
        }
        val step = recovery.check(
            id = player.currentMediaItem?.mediaId,
            buffering = loading,
            progressMarker = player.currentPosition + player.bufferedPosition,
            nowMs = now,
        ) ?: return
        runRecovery(step)
    }

    /**
     * Switching the video track off and on makes a new decoder. A seek, which only flushes the old one, did not
     * unfreeze 4K AV1 on a Realtek TV. The queue, position and sound carry on.
     */
    private fun watchPicture(now: Long) {
        val id = player.currentMediaItem?.mediaId
        val counters = player.videoDecoderCounters?.also { it.ensureUpdated() }
        val watching = counters != null && player.isPlaying && player.surfaceSize.width > 0 &&
            PlaybackStateHub.renderedFrame.value == id
        if (!frozenPicture.frozen(id, watching, counters?.renderedOutputBufferCount ?: 0, now)) return
        val position = player.currentPosition.coerceAtLeast(0)
        PlaybackLog.player(
            "frozenPicture",
            "media=$id pos=$position buffered=${player.bufferedPosition} " +
                "shown=${counters?.renderedOutputBufferCount} dropped=${counters?.droppedBufferCount}",
        )
        setVideoOff(true)
        // Always switched back on, whatever has happened to the video meanwhile.
        handler.postDelayed({ if (!exiting) setVideoOff(false) }, DECODER_OFF_MS)
    }

    private fun setVideoOff(off: Boolean) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, off)
            .build()
    }

    /** Runs on the main thread, like every other use of [player]. */
    private fun runRecovery(step: RecoveryStep) {
        val item = player.currentMediaItem ?: return
        val id = item.mediaId
        val index = player.currentMediaItemIndex
        val position = player.currentPosition.coerceAtLeast(0)
        PlaybackLog.player("recovery", "$step media=$id pos=$position buffered=${player.bufferedPosition}")
        when (step) {
            RecoveryStep.SWITCH_SOURCE -> {
                item.localConfiguration?.uri?.toString()?.let { PlaybackSources.toggle(it) }
                reopen(index, position)
            }
            RecoveryStep.RESTART_FROM_START -> reopen(index, 0)
            RecoveryStep.SWITCH_AND_RESTART -> {
                item.localConfiguration?.uri?.toString()?.let { PlaybackSources.toggle(it) }
                reopen(index, 0)
            }
            RecoveryStep.GIVE_UP -> PlaybackStateHub.gaveUp.value = id
        }
    }

    /**
     * Closes the source and opens it again. stop() keeps the queue; prepare() clears an error and starts a new load.
     * playWhenReady is left as it was: a recovery must not start a video the user had paused (an IO error can
     * arrive while paused), and a playing one keeps playing.
     */
    private fun reopen(index: Int, positionMs: Long) {
        player.stop()
        player.seekTo(index, positionMs)
        player.prepare()
    }

    override fun onCreate() {
        super.onCreate()
        // Decoder fallback retries with another decoder when the first one fails, instead of
        // dropping the picture and leaving only sound.
        val renderers = DefaultRenderersFactory(this).setEnableDecoderFallback(true)
        // Files are read by their real path when one is readable, and through the content resolver otherwise
        // (see PlaybackSources). A local read that fails is not worth three slow retries: the recovery ladder
        // below tries the other way of reading instead.
        val sources = DefaultMediaSourceFactory(PlaybackSources.dataSourceFactory(this))
            .setLoadErrorHandlingPolicy(DefaultLoadErrorHandlingPolicy(2))
        player = ExoPlayer.Builder(this, renderers)
            .setMediaSourceFactory(sources)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
            .apply {
                setPlaybackSpeed(prefs.getFloat("speed", 1f))
                repeatMode = prefs.getInt("repeat", Player.REPEAT_MODE_OFF)
                shuffleModeEnabled = prefs.getBoolean("shuffle", false)
            }
        player.addListener(listener)
        player.addAnalyticsListener(diagnostics)
        instance = this
        handler.postDelayed(watchTick, WATCH_INTERVAL_MS)
        PlaybackLog.player("service created")
        // The session wraps the player so every command that reaches it is logged with its source.
        session = MediaSession.Builder(this, LoggingPlayer(player))
            .setCallback(callback)
            .setSessionActivity(
                PendingIntent.getActivity(
                    this, 0, PlayerActivity.expandIntent(this),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /** Swiping the app away ends playback; the Home button does not. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        PlaybackLog.command("system", "onTaskRemoved", "app swiped away")
        saveCurrent()
        pauseAllPlayersAndStopSelf()
    }

    /**
     * The explicit Exit. Stops the player, empties the queue, forgets the saved queue so a media button
     * cannot revive it, removes the notification and ends the service, which then releases the session
     * and the player in [onDestroy]. Runs on the main thread, in the same process as the UI, so no
     * command can arrive late and undo it.
     */
    private fun shutdownForExit() {
        PlaybackLog.command("exit", "service shutdown")
        saveCurrent()
        // From here every write that has not started yet does nothing; the forget is queued behind the one in flight.
        exiting = true
        forgetSavedQueue(prefs)
        forgetSavedQueueInDatabase(app, queueWriter)
        handler.removeCallbacks(ticker)
        handler.removeCallbacks(watchTick)
        PlaybackPriority.reset()
        PlaybackStateHub.gaveUp.value = null
        player.pause()
        player.stop()
        player.clearMediaItems()
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    override fun onDestroy() {
        PlaybackLog.player("service destroyed", "exiting=$exiting")
        // Views drawing on this player must let go of it before it is released.
        PlaybackStateHub.onRendererReleasing?.invoke()
        if (instance === this) instance = null
        if (!exiting) saveCurrent()
        handler.removeCallbacks(ticker)
        handler.removeCallbacks(watchTick)
        PlaybackPriority.reset()
        PlaybackStateHub.gaveUp.value = null
        // Lets writes already queued finish; none can be added after this.
        queueWriter.shutdown()
        player.removeAnalyticsListener(diagnostics)
        session?.run {
            release()
            session = null
        }
        player.release()
        super.onDestroy()
    }

    private val callback = object : MediaSession.Callback {
        /**
         * The service is exported so the system (media keys, the notification, Assistant) can control playback, but an
         * arbitrary installed app must not be able to start, stop or read the queue. Trusted controllers are this app,
         * the system, and apps the user enabled as notification listeners; everything else is turned away.
         */
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): MediaSession.ConnectionResult {
            // This app's own screens (same user id) must always connect; the system decides about everyone else.
            if (!SessionTrustPolicy.allow(controller.uid, android.os.Process.myUid(), controller.isTrusted)) {
                PlaybackLog.command("session", "connect rejected", "package=${controller.packageName} uid=${controller.uid}")
                return MediaSession.ConnectionResult.reject()
            }
            return super.onConnect(session, controller)
        }

        /** A media button press with nothing loaded rebuilds the last queue from storage. */
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val result = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
            app.scope.launch {
                try {
                    val saved = app.db.playback().savedQueue() ?: readSavedQueue(prefs) ?: throw IllegalStateException("No saved queue")
                    val byId = app.db.videos().getMany(saved.ids).associateBy { it.id }
                    val videos = saved.ids.mapNotNull { byId[it] }.filter { it.available && it.status().usable }
                    val start = videos.indexOfFirst { it.id == saved.ids[saved.index] }
                    if (start < 0) throw IllegalStateException("Saved video is gone")
                    // The scope runs on Dispatchers.IO, so listing the folders for subtitle files is fine here.
                    val items = SidecarSubtitles.attach(this@HipoPlaybackService.applicationContext, videos, start, videos.map(::mediaItem))
                    result.set(MediaSession.MediaItemsWithStartPosition(items, start, saved.positionMs))
                } catch (e: Exception) {
                    result.setException(e)
                }
            }
            return result
        }
    }

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            val id = player.currentMediaItem?.mediaId
            val duration = player.duration
            if (id != null && duration > 0 && durations.put(id, duration) == null) {
                app.scope.launch { app.db.videos().fillDuration(id, duration) }
            }
            if (events.contains(Player.EVENT_TIMELINE_CHANGED)) queueDirty = true
            if (events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION)) persistQueue()
        }

        // Why playback started or stopped. This is what tells a user pause from lost audio focus or a remote.
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            PlaybackLog.player("playWhenReady=$playWhenReady", playWhenReadyReason(reason))
        }

        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
            PlaybackLog.player("suppression", if (playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE) "none" else "transient audio focus loss")
        }

        // The picture reached a surface. The controller side cannot see this event, so it is shared by media id.
        override fun onRenderedFirstFrame() {
            // A frame after a decoder error means the decoder recovered by itself (decoder fallback): the error is over.
            PlaybackStateHub.codecError.value = null
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            // The next video's first frame can be drawn just before the player moves on to it: keep that one.
            PlaybackStateHub.renderedFrame.value = firstFrameOf?.takeIf { it == mediaItem?.mediaId }
            PlaybackStateHub.codecError.value = null
            PlaybackLog.player("mediaItem", "${mediaItem?.mediaId} reason=${transitionReason(reason)}")
        }

        override fun onTracksChanged(tracks: Tracks) {
            val video = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
            val selected = video.firstOrNull { it.isSelected }
                ?.let { g -> (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { g.getTrackFormat(it) } }
            PlaybackLog.player(
                "tracks",
                "media=${player.currentMediaItem?.mediaId} videoTracks=${video.size} " +
                    "selected=${selected?.let { "${it.width}x${it.height} ${it.sampleMimeType}" } ?: "none"} " +
                    "supported=${video.any { it.isSupported }}",
            )
        }

        private val decoderRetry = DecoderRetryPolicy()

        override fun onPlayerError(error: PlaybackException) {
            val id = player.currentMediaItem?.mediaId
            val cause = error.cause?.let { " cause=${it::class.java.simpleName}: ${it.message}" }.orEmpty()
            PlaybackLog.player("error", "${error.errorCodeName} media=$id pos=${player.currentPosition}$cause")
            // A read error (file path refused, drive hiccup) gets the same ladder as a stall: the other way of
            // reading the file, then from the start. Decoder and format errors are not read errors and are left alone.
            val decoderFailed = error.errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED
            if (decoderFailed && decoderRetry.shouldRetry(id)) {
                // prepare() keeps the queue, position and playWhenReady, so a paused video stays paused.
                handler.postDelayed({
                    if (!exiting && player.currentMediaItem?.mediaId == id && player.playerError != null) {
                        PlaybackLog.player("decoderRetry", "media=$id")
                        player.prepare()
                    }
                }, 500L)
            }
            if (error.errorCode in IO_ERROR_RANGE) {
                val step = recovery.onError(id) ?: return
                handler.post { if (!exiting && player.currentMediaItem?.mediaId == id) runRecovery(step) }
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            handler.removeCallbacks(ticker)
            if (isPlaying) handler.postDelayed(ticker, SAVE_INTERVAL_MS) else saveCurrent()
        }

        override fun onPlaybackStateChanged(state: Int) {
            PlaybackLog.player("state", "${stateName(state)} media=${player.currentMediaItem?.mediaId} pos=${player.currentPosition}")
            if (state == Player.STATE_ENDED) saveCurrent()
            if (state == Player.STATE_READY) {
                recovery.onHealthy()
                if (PlaybackStateHub.gaveUp.value != null) PlaybackStateHub.gaveUp.value = null
            }
            PlaybackPriority.report(player.playWhenReady && state == Player.STATE_BUFFERING, SystemClock.elapsedRealtime())
        }

        // Save the video being left when playback moves on.
        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            PlaybackLog.player(
                "discontinuity",
                "${discontinuityReason(reason)} ${oldPosition.mediaItem?.mediaId}@${oldPosition.positionMs} -> ${newPosition.mediaItem?.mediaId}@${newPosition.positionMs}",
            )
            val id = oldPosition.mediaItem?.mediaId ?: return
            if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
                save(id, oldPosition.positionMs, oldPosition.positionMs)
            } else if (oldPosition.mediaItemIndex != newPosition.mediaItemIndex) {
                save(id, oldPosition.positionMs, durations[id] ?: 0)
            }
        }
    }

    private fun save(id: String, position: Long, duration: Long) {
        val watchedFraction = HipoSettings.watchedFraction
        app.scope.launch {
            val dao = app.db.videos()
            val total = if (duration > 0) duration else dao.get(id)?.duration ?: 0
            val update = Rules.progressUpdate(position, total, watchedFraction) ?: return@launch
            dao.saveProgress(id, update.position, update.watched, System.currentTimeMillis())
        }
    }

    private fun saveCurrent() {
        // A failed or unprepared player must not overwrite the stored position.
        if (player.mediaItemCount == 0 || player.playerError != null || player.duration <= 0) return
        val id = player.currentMediaItem?.mediaId ?: return
        save(id, player.currentPosition, player.duration)
        persistQueue()
    }

    /**
     * Remembers the queue so a media button can bring it back. Only the index and position are saved every time;
     * the list of ids is read from the player and written when the queue itself changed. Reading the ids is
     * cheap (a loop over the player's items on this thread); encoding and writing happen on [queueWriter].
     */
    private fun persistQueue() {
        if (exiting || player.mediaItemCount == 0) return
        val count = player.mediaItemCount
        val index = player.currentMediaItemIndex.coerceIn(0, count - 1)
        val mediaId = player.getMediaItemAt(index).mediaId
        val position = player.currentPosition.coerceAtLeast(0)
        val ids = if (queueDirty) {
            queueDirty = false
            (0 until count).map { player.getMediaItemAt(it).mediaId }
        } else {
            null
        }
        try {
            queueWriter.execute {
                if (exiting) return@execute
                try {
                    runBlocking {
                        val dao = app.db.playback()
                        // The queue first, then the position that points into it: a cut-short write leaves the old
                        // state row beside the new queue, and QueueAssembly realigns that by media id.
                        if (ids != null) dao.replaceQueue(ids)
                        if (exiting) return@runBlocking
                        dao.upsertState(PlaybackStateRow(1, mediaId, index, position, System.currentTimeMillis()))
                    }
                    // The older SharedPreferences copy is no longer read once Room holds the queue; drop it once.
                    if (!legacyCleared) {
                        legacyCleared = true
                        forgetSavedQueue(prefs)
                    }
                } catch (e: Exception) {
                    // Never let a storage hiccup take playback down; the next change or tick writes again.
                    PlaybackLog.player("queue save failed", "${e::class.java.simpleName}: ${e.message}")
                    if (ids != null) handler.post { queueDirty = true }
                }
            }
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            // The service is shutting down; the last position was already saved by saveCurrent().
            if (ids != null) queueDirty = true
        }
    }

    @Volatile private var legacyCleared = false

    /** Decoder and picture diagnostics. Continued sound does not mean the video is healthy; these lines show whether it is. */
    private val diagnostics = object : AnalyticsListener {
        override fun onVideoDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long,
        ) {
            PlaybackStateHub.lastDecoder = decoderName
            PlaybackLog.player("videoDecoder", "$decoderName init=${initializationDurationMs}ms media=${player.currentMediaItem?.mediaId}")
        }

        override fun onVideoCodecError(eventTime: AnalyticsListener.EventTime, videoCodecError: Exception) {
            val id = player.currentMediaItem?.mediaId
            PlaybackStateHub.codecError.value = PlaybackStateHub.CodecError(id, afterFirstFrame = PlaybackStateHub.renderedFrame.value == id && id != null, System.currentTimeMillis())
            PlaybackLog.player("videoCodecError", "media=$id afterFirstFrame=${PlaybackStateHub.codecError.value?.afterFirstFrame} ${videoCodecError::class.java.simpleName}: ${videoCodecError.message}")
        }

        override fun onVideoInputFormatChanged(
            eventTime: AnalyticsListener.EventTime,
            format: Format,
            decoderReuseEvaluation: DecoderReuseEvaluation?,
        ) = PlaybackLog.player("videoFormat", "${format.width}x${format.height} ${format.sampleMimeType}")

        override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
            // The event names the video the frame belongs to, which may not be the current one yet.
            val timeline = eventTime.timeline
            val id = if (eventTime.windowIndex < timeline.windowCount) {
                timeline.getWindow(eventTime.windowIndex, Timeline.Window()).mediaItem.mediaId
            } else {
                player.currentMediaItem?.mediaId
            }
            firstFrameOf = id
            PlaybackStateHub.renderedFrame.value = id
            PlaybackLog.player("firstFrame", "media=$id pos=${player.currentPosition}")
        }

        override fun onSurfaceSizeChanged(eventTime: AnalyticsListener.EventTime, width: Int, height: Int) =
            PlaybackLog.player("surface", "size=${width}x$height media=${player.currentMediaItem?.mediaId}")

        override fun onVideoSizeChanged(eventTime: AnalyticsListener.EventTime, videoSize: VideoSize) =
            PlaybackLog.player("videoSize", "${videoSize.width}x${videoSize.height}")

        override fun onVideoDisabled(eventTime: AnalyticsListener.EventTime, decoderCounters: androidx.media3.exoplayer.DecoderCounters) =
            PlaybackLog.player("videoDisabled", "media=${player.currentMediaItem?.mediaId}")

        override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) =
            PlaybackLog.player("droppedFrames", "$droppedFrames in ${elapsedMs}ms")
    }

    /** Logs every command that reaches the session's player, then passes it on unchanged. */
    private class LoggingPlayer(player: Player) : ForwardingPlayer(player) {
        override fun play() { PlaybackLog.command("session", "play"); super.play() }
        override fun pause() { PlaybackLog.command("session", "pause"); super.pause() }
        override fun stop() { PlaybackLog.command("session", "stop"); super.stop() }
        override fun prepare() { PlaybackLog.command("session", "prepare", "state=${stateName(playbackState)}"); super.prepare() }
        override fun release() { PlaybackLog.command("session", "release"); super.release() }
        override fun seekTo(positionMs: Long) { PlaybackLog.command("session", "seekTo", "$positionMs"); super.seekTo(positionMs) }
        override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
            PlaybackLog.command("session", "seekTo", "index=$mediaItemIndex pos=$positionMs")
            super.seekTo(mediaItemIndex, positionMs)
        }
        override fun setMediaItems(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long) {
            PlaybackLog.command("session", "setMediaItems", "count=${mediaItems.size} index=$startIndex pos=$startPositionMs")
            super.setMediaItems(mediaItems, startIndex, startPositionMs)
        }
        override fun clearMediaItems() { PlaybackLog.command("session", "clearMediaItems"); super.clearMediaItems() }
    }

    companion object {
        internal const val PREFS = "player"
        internal const val EXTRA_HAS_PICTURE = "hasPicture"
        /**
         * The playback session's own player, for the one view that draws the picture. The service and the UI share a
         * process, so the view can be bound to it directly: the surface is then handed over synchronously, and ExoPlayer
         * guarantees its renderers have let go of a surface before the view's surface is destroyed. Through the
         * MediaController the hand-over is an asynchronous IPC message and carries no such guarantee. Commands still go
         * through the controller, and this is the same single ExoPlayer, never a second one. Main thread only.
         */
        internal fun rendererPlayer(): Player? = instance?.player

        // The shared playback facts live in [PlaybackStateHub]. These forward to it so the readers that still say
        // HipoPlaybackService.x (PlaybackManager, Diagnostics) keep working until they are moved over.
        internal val renderedFrame get() = PlaybackStateHub.renderedFrame
        internal val codecError get() = PlaybackStateHub.codecError
        internal val gaveUp get() = PlaybackStateHub.gaveUp
        internal var lastDecoder: String
            get() = PlaybackStateHub.lastDecoder
            set(value) { PlaybackStateHub.lastDecoder = value }
        internal var onRendererReleasing: (() -> Unit)?
            get() = PlaybackStateHub.onRendererReleasing
            set(value) { PlaybackStateHub.onRendererReleasing = value }

        /** Playback errors in the IO range (2000 to 2999): the source could not be read. */
        private val IO_ERROR_RANGE = 2000..2999
        private const val WATCH_INTERVAL_MS = 1_000L
        private const val DECODER_OFF_MS = 500L

        /** The user pressed Play to retry: the ladder starts again from its first step. */
        internal fun userRetry() {
            PlaybackStateHub.gaveUp.value = null
            instance?.recovery?.reset()
        }

        /** The queue as saved by earlier versions: ids, index and position in one string. Still read, never written again. */
        internal const val QUEUE_KEY = "queue"
        internal const val QUEUE_IDS_KEY = "queue_ids"
        internal const val QUEUE_STATE_KEY = "queue_state"
        private const val SAVE_INTERVAL_MS = 10_000L

        @Volatile private var instance: HipoPlaybackService? = null

        /** The saved queue, from the split form if present, otherwise from the older single string. */
        internal fun readSavedQueue(prefs: android.content.SharedPreferences): SavedQueue? =
            QueueStore.decodeSplit(prefs.getString(QUEUE_IDS_KEY, null), prefs.getString(QUEUE_STATE_KEY, null))
                ?: QueueStore.decode(prefs.getString(QUEUE_KEY, null))

        /** Clears the Room copy of the saved queue. Queued on [writer] when there is one, so it runs after any write in flight. */
        internal fun forgetSavedQueueInDatabase(app: HipoApp, writer: java.util.concurrent.Executor?) {
            val job = Runnable {
                try {
                    runBlocking { app.db.playback().forget() }
                } catch (e: Exception) {
                    PlaybackLog.player("forget failed", "${e::class.java.simpleName}: ${e.message}")
                }
            }
            try {
                if (writer != null) writer.execute(job) else Thread(job, "hipo-forget").apply { isDaemon = true }.start()
            } catch (e: java.util.concurrent.RejectedExecutionException) {
                Thread(job, "hipo-forget").apply { isDaemon = true }.start()
            }
        }

        /** Removes every form of the saved queue, so nothing can bring it back. */
        internal fun forgetSavedQueue(prefs: android.content.SharedPreferences) {
            prefs.edit().remove(QUEUE_KEY).remove(QUEUE_IDS_KEY).remove(QUEUE_STATE_KEY).apply()
        }

        /** True while a playback service exists in this process. */
        fun isRunning(): Boolean = instance != null

        /**
         * Ends playback for good. Main thread only. Works whether or not the service is running: the saved
         * queue is forgotten either way, so nothing can restart playback after Exit.
         */
        fun shutdown(context: Context) {
            val running = instance
            if (running != null) {
                running.shutdownForExit()
            } else {
                forgetSavedQueue(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE))
                forgetSavedQueueInDatabase(context.applicationContext as HipoApp, null)
            }
        }

        internal fun stateName(state: Int) = when (state) {
            Player.STATE_IDLE -> "IDLE"
            Player.STATE_BUFFERING -> "BUFFERING"
            Player.STATE_READY -> "READY"
            Player.STATE_ENDED -> "ENDED"
            else -> "state$state"
        }

        internal fun playWhenReadyReason(reason: Int) = when (reason) {
            Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST -> "USER_REQUEST"
            Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS -> "AUDIO_FOCUS_LOSS"
            Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY -> "AUDIO_BECOMING_NOISY"
            Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE -> "REMOTE"
            Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM -> "END_OF_MEDIA_ITEM"
            Player.PLAY_WHEN_READY_CHANGE_REASON_SUPPRESSED_TOO_LONG -> "SUPPRESSED_TOO_LONG"
            else -> "reason$reason"
        }

        private fun transitionReason(reason: Int) = when (reason) {
            Player.MEDIA_ITEM_TRANSITION_REASON_AUTO -> "AUTO"
            Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED -> "PLAYLIST_CHANGED"
            Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT -> "REPEAT"
            Player.MEDIA_ITEM_TRANSITION_REASON_SEEK -> "SEEK"
            else -> "reason$reason"
        }

        private fun discontinuityReason(reason: Int) = when (reason) {
            Player.DISCONTINUITY_REASON_AUTO_TRANSITION -> "AUTO_TRANSITION"
            Player.DISCONTINUITY_REASON_SEEK -> "SEEK"
            Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT -> "SEEK_ADJUSTMENT"
            Player.DISCONTINUITY_REASON_SKIP -> "SKIP"
            Player.DISCONTINUITY_REASON_REMOVE -> "REMOVE"
            Player.DISCONTINUITY_REASON_INTERNAL -> "INTERNAL"
            else -> "reason$reason"
        }

        fun mediaItem(v: Video): MediaItem = MediaItem.Builder()
            .setMediaId(v.id)
            .setUri(Uri.parse(v.uri))
            .setMediaMetadata(
                MediaMetadata.Builder().setTitle(v.name)
                    // The controller side cannot see the library: it learns from here whether a picture is expected.
                    .setExtras(Bundle().apply { putBoolean(EXTRA_HAS_PICTURE, v.hasPicture) })
                    .build(),
            )
            .build()
    }
}
