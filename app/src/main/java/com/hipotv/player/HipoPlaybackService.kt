@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.hipotv.player

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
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
        session = MediaSession.Builder(this, player)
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
        saveCurrent()
        pauseAllPlayersAndStopSelf()
    }

    override fun onDestroy() {
        saveCurrent()
        handler.removeCallbacks(ticker)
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

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            handler.removeCallbacks(ticker)
            if (isPlaying) handler.postDelayed(ticker, SAVE_INTERVAL_MS) else saveCurrent()
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_ENDED) saveCurrent()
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
        if (player.mediaItemCount == 0) return
        val ids = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }
        val queue = SavedQueue(ids, player.currentMediaItemIndex.coerceIn(0, ids.lastIndex), player.currentPosition.coerceAtLeast(0))
        prefs.edit().putString(QUEUE_KEY, QueueStore.encode(queue)).apply()
    }

    companion object {
        private const val PREFS = "player"
        private const val QUEUE_KEY = "queue"
        private const val SAVE_INTERVAL_MS = 10_000L

        fun mediaItem(v: Video): MediaItem = MediaItem.Builder()
            .setMediaId(v.id)
            .setUri(Uri.parse(v.uri))
            .setMediaMetadata(MediaMetadata.Builder().setTitle(v.name).build())
            .build()
    }
}
