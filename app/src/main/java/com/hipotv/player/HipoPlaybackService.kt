@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.hipotv.player

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.core.app.ServiceCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.launch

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

    private val ticker = object : Runnable {
        override fun run() {
            saveCurrent()
            handler.postDelayed(this, SAVE_INTERVAL_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        // Decoder fallback retries with another decoder when the first one fails, instead of
        // dropping the picture and leaving only sound.
        val renderers = DefaultRenderersFactory(this).setEnableDecoderFallback(true)
        player = ExoPlayer.Builder(this, renderers)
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
        exiting = true
        handler.removeCallbacks(ticker)
        player.pause()
        player.stop()
        player.clearMediaItems()
        prefs.edit().remove(QUEUE_KEY).apply()
        runCatching { ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    override fun onDestroy() {
        PlaybackLog.player("service destroyed", "exiting=$exiting")
        if (instance === this) instance = null
        if (!exiting) saveCurrent()
        handler.removeCallbacks(ticker)
        player.removeAnalyticsListener(diagnostics)
        session?.run {
            release()
            session = null
        }
        player.release()
        super.onDestroy()
    }

    private val callback = object : MediaSession.Callback {
        /** A media button press with nothing loaded rebuilds the last queue from storage. */
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            val result = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
            app.scope.launch {
                try {
                    val saved = QueueStore.decode(prefs.getString(QUEUE_KEY, null))
                        ?: throw IllegalStateException("No saved queue")
                    val byId = app.db.videos().all().associateBy { it.id }
                    val videos = saved.ids.mapNotNull { byId[it] }.filter { it.available && it.status().usable }
                    val start = videos.indexOfFirst { it.id == saved.ids[saved.index] }
                    if (start < 0) throw IllegalStateException("Saved video is gone")
                    result.set(MediaSession.MediaItemsWithStartPosition(videos.map(::mediaItem), start, saved.positionMs))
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
            if (events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION)) persistQueue()
        }

        // Why playback started or stopped. This is what tells a user pause from lost audio focus or a remote.
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            PlaybackLog.player("playWhenReady=$playWhenReady", playWhenReadyReason(reason))
        }

        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
            PlaybackLog.player("suppression", if (playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE) "none" else "transient audio focus loss")
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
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

        override fun onPlayerError(error: PlaybackException) {
            PlaybackLog.player("error", "${error.errorCodeName} media=${player.currentMediaItem?.mediaId} pos=${player.currentPosition}")
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            handler.removeCallbacks(ticker)
            if (isPlaying) handler.postDelayed(ticker, SAVE_INTERVAL_MS) else saveCurrent()
        }

        override fun onPlaybackStateChanged(state: Int) {
            PlaybackLog.player("state", "${stateName(state)} media=${player.currentMediaItem?.mediaId} pos=${player.currentPosition}")
            if (state == Player.STATE_ENDED) saveCurrent()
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
        app.scope.launch {
            val dao = app.db.videos()
            val total = if (duration > 0) duration else dao.get(id)?.duration ?: 0
            val update = Rules.progressUpdate(position, total) ?: return@launch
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

    private fun persistQueue() {
        if (exiting || player.mediaItemCount == 0) return
        val ids = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
        val queue = SavedQueue(ids, player.currentMediaItemIndex.coerceIn(0, ids.lastIndex), player.currentPosition.coerceAtLeast(0))
        prefs.edit().putString(QUEUE_KEY, QueueStore.encode(queue)).apply()
    }

    /** Decoder and picture diagnostics. Continued sound does not mean the video is healthy; these lines show whether it is. */
    private val diagnostics = object : AnalyticsListener {
        override fun onVideoDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long,
        ) = PlaybackLog.player("videoDecoder", "$decoderName init=${initializationDurationMs}ms media=${player.currentMediaItem?.mediaId}")

        override fun onVideoCodecError(eventTime: AnalyticsListener.EventTime, videoCodecError: Exception) =
            PlaybackLog.player("videoCodecError", "${videoCodecError::class.java.simpleName}: ${videoCodecError.message}")

        override fun onVideoInputFormatChanged(
            eventTime: AnalyticsListener.EventTime,
            format: Format,
            decoderReuseEvaluation: DecoderReuseEvaluation?,
        ) = PlaybackLog.player("videoFormat", "${format.width}x${format.height} ${format.sampleMimeType}")

        override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) =
            PlaybackLog.player("firstFrame", "media=${player.currentMediaItem?.mediaId} pos=${player.currentPosition}")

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
        internal const val QUEUE_KEY = "queue"
        private const val SAVE_INTERVAL_MS = 10_000L

        @Volatile private var instance: HipoPlaybackService? = null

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
                context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(QUEUE_KEY).apply()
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
            .setMediaMetadata(MediaMetadata.Builder().setTitle(v.name).build())
            .build()
    }
}
