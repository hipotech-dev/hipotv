@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.hipotv.player

import androidx.media3.common.Player

/** A plain copy of what the shared player reports, so UI state can be derived and tested without Media3. */
data class PlayerSnapshot(
    val mediaId: String?,
    val title: String = "",
    val count: Int = 0,
    val index: Int = 0,
    val playWhenReady: Boolean = false,
    val playbackState: Int = Player.STATE_IDLE,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val hasNext: Boolean = false,
    val hasPrevious: Boolean = false,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    val shuffle: Boolean = false,
    val speed: Float = 1f,
    val error: String? = null,
    /** The media has a video track at all. */
    val hasVideoTrack: Boolean = false,
    /** The player chose a video track to render. False with [hasVideoTrack] means picture cannot be shown. */
    val videoSelected: Boolean = false,
)

/** Where playback is, as one explicit value instead of several booleans. */
enum class PlaybackPhase { IDLE, BUFFERING, PLAYING, PAUSED, ENDED, ERROR }

/** What both the full-screen player and the mini-player show. One source, so they cannot disagree. */
data class PlaybackState(
    val active: Boolean = false,
    val mediaId: String = "",
    val title: String = "",
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val ended: Boolean = false,
    val position: Long = 0,
    val duration: Long = 0,
    val hasNext: Boolean = false,
    val hasPrevious: Boolean = false,
    val index: Int = 0,
    val count: Int = 0,
    val repeatMode: Int = Player.REPEAT_MODE_OFF,
    val shuffle: Boolean = false,
    val speed: Float = 1f,
    val error: String? = null,
    val hasVideoTrack: Boolean = false,
    val videoSelected: Boolean = false,
) {
    /**
     * Sound is playing but the picture is not: the file has video this device cannot decode. Media3
     * drops such a track silently, which is how a video ends up behaving like an audio file.
     */
    val audioOnlyFallback: Boolean
        get() = active && hasVideoTrack && !videoSelected && !buffering && error == null

    val phase: PlaybackPhase
        get() = when {
            !active -> PlaybackPhase.IDLE
            error != null -> PlaybackPhase.ERROR
            ended -> PlaybackPhase.ENDED
            buffering -> PlaybackPhase.BUFFERING
            playing -> PlaybackPhase.PLAYING
            else -> PlaybackPhase.PAUSED
        }

    val progress: Float get() = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f

    /** The mini-player shows while something is loaded and the full-screen player is not in front. */
    fun miniPlayerVisible(fullScreenShown: Boolean) = active && !fullScreenShown

    companion object {
        fun from(s: PlayerSnapshot?): PlaybackState {
            if (s == null || s.mediaId == null || s.count <= 0) return PlaybackState()
            val ended = s.playbackState == Player.STATE_ENDED
            return PlaybackState(
                active = true,
                mediaId = s.mediaId,
                title = s.title,
                playing = s.playWhenReady && !ended && s.playbackState != Player.STATE_IDLE && s.error == null,
                buffering = s.playbackState == Player.STATE_BUFFERING,
                ended = ended,
                position = s.positionMs.coerceAtLeast(0),
                duration = s.durationMs.coerceAtLeast(0),
                hasNext = s.hasNext,
                hasPrevious = s.hasPrevious,
                index = s.index,
                count = s.count,
                repeatMode = s.repeatMode,
                shuffle = s.shuffle,
                speed = s.speed,
                error = s.error,
                hasVideoTrack = s.hasVideoTrack,
                videoSelected = s.videoSelected,
            )
        }
    }
}
