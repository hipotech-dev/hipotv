package com.hipotv.player

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.launch

@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {
    private lateinit var player: ExoPlayer
    private lateinit var view: PlayerView
    private var ready = false

    private val modes = listOf(
        "Fit" to AspectRatioFrameLayout.RESIZE_MODE_FIT,
        "Fill" to AspectRatioFrameLayout.RESIZE_MODE_FILL,
        "Zoom" to AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
    )
    private var mode = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        player = ExoPlayer.Builder(this)
            .setSeekForwardIncrementMs(10_000)
            .setSeekBackIncrementMs(10_000)
            .build()
        view = PlayerView(this).apply {
            this.player = this@PlayerActivity.player
            setShowSubtitleButton(true)
        }
        setContentView(view)
        view.requestFocus()

        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                Toast.makeText(
                    this@PlayerActivity,
                    "Cannot play this video. The TV may not support its codec, " +
                        "or the file is unavailable (${error.errorCodeName}).",
                    Toast.LENGTH_LONG,
                ).show()
            }

            // Save the video being left when the playlist moves to another one.
            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                if (oldPosition.mediaItemIndex == newPosition.mediaItemIndex) return
                val id = oldPosition.mediaItem?.mediaId ?: return
                val finished = reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION
                save(id, oldPosition.positionMs, if (finished) oldPosition.positionMs else 0)
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) saveCurrent()
            }
        })

        val startId = intent.getStringExtra(EXTRA_ID) ?: return finish()
        val dao = (application as HipoApp).db.videos()
        lifecycleScope.launch {
            val ids = queue.takeIf { startId in it } ?: listOf(startId)
            val byId = dao.all().associateBy { it.id }
            val videos = ids.mapNotNull { byId[it] }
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
            }
            if (position <= 0) {
                begin(0)
            } else {
                AlertDialog.Builder(this@PlayerActivity)
                    .setTitle(videos[index].name)
                    .setPositiveButton("Resume at ${Rules.formatDuration(position)}") { _, _ -> begin(position) }
                    .setNegativeButton("Play from beginning") { _, _ -> begin(0) }
                    .setOnCancelListener { finish() }
                    .show()
            }
        }
    }

    private fun save(id: String, position: Long, duration: Long) {
        val app = application as HipoApp
        app.scope.launch {
            val total = if (duration > 0) duration else app.db.videos().get(id)?.duration ?: 0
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

    // Lint false positive: overriding Activity.dispatchKeyEvent is public Android API.
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_MENU) {
            if (event.action == KeyEvent.ACTION_UP) cycleAspect()
            return true
        }
        if (event.keyCode == KeyEvent.KEYCODE_BACK) return super.dispatchKeyEvent(event)
        return view.dispatchKeyEvent(event) || super.dispatchKeyEvent(event)
    }

    private fun cycleAspect() {
        mode = (mode + 1) % modes.size
        view.resizeMode = modes[mode].second
        Toast.makeText(this, "Aspect: ${modes[mode].first}", Toast.LENGTH_SHORT).show()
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

        // Held in memory: large playlists exceed the size limit of an Intent.
        private var queue: List<String> = emptyList()

        fun start(context: Context, list: List<Video>, video: Video) {
            queue = list.map { it.id }
            context.startActivity(Intent(context, PlayerActivity::class.java).putExtra(EXTRA_ID, video.id))
        }
    }
}
