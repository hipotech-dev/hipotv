package com.hipotv.player

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Plays [StartupSynth]'s signature through the TV's media output. */
object StartupSound {
    const val SAMPLE_RATE = StartupSynth.SAMPLE_RATE

    @Volatile
    private var current: AudioTrack? = null

    /**
     * Plays the signature once, quietly mixed with whatever else is playing. It does nothing when the
     * TV's media volume is zero and never asks for audio focus, so other audio is not interrupted.
     */
    suspend fun play(context: Context, volume: Float) {
        val manager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (volume <= 0f || manager.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) return
        val samples = withContext(Dispatchers.Default) { StartupSynth.synthesize(volume) }
        try {
            stop()
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(samples.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            track.write(samples, 0, samples.size)
            track.setNotificationMarkerPosition(samples.size - 1)
            track.setPlaybackPositionUpdateListener(object : AudioTrack.OnPlaybackPositionUpdateListener {
                override fun onMarkerReached(t: AudioTrack) {
                    if (current === t) current = null
                    t.release()
                }

                override fun onPeriodicNotification(t: AudioTrack) {}
            })
            current = track
            track.play()
        } catch (e: Exception) {
            // A sound is never worth a crash.
            Log.w("HipoTV", "Startup sound could not play", e)
            current = null
        }
    }

    /** Cuts the sound short, for example when the intro is skipped. */
    fun stop() {
        val track = current ?: return
        current = null
        try {
            track.stop()
            track.release()
        } catch (e: Exception) {
            Log.w("HipoTV", "Startup sound could not stop", e)
        }
    }
}
