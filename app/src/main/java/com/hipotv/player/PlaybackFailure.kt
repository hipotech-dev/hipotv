package com.hipotv.player

import androidx.media3.common.PlaybackException

/**
 * What kind of failure a player error is, so the person is told something they can act on instead of one message
 * for everything. [classify] is pure (an error code in, a kind out) and unit tested. The raw code name is still
 * shown at the end of the message for support, and still goes to the playback log.
 */
enum class PlaybackFailure(private val text: String) {
    FILE_UNAVAILABLE("This file was moved, removed or cannot be opened. If it is on a USB drive, reconnect the drive."),
    READ_FAILED("The file could not be read. A drive or cable may be loose, or the file may be damaged."),
    DAMAGED_OR_UNSUPPORTED_FILE("This file is damaged or is not in a format the player understands."),
    FORMAT_NOT_SUPPORTED("This is a video, but this device cannot decode its format."),
    FORMAT_TOO_DEMANDING("This video is too demanding for this device (size, frame rate or bitrate)."),
    DECODER_PROBLEM("The video decoder failed. Try again; if it keeps happening, this device may not support the format."),
    AUDIO_OUTPUT("The audio output failed. Check the audio connection and try again."),
    UNKNOWN("Cannot play this video. The file may be damaged or unavailable."),
    ;

    /** The message for the screen. [codeName] is shown for support, except for the known-codec case that needs none. */
    fun message(codeName: String): String = if (this == FORMAT_NOT_SUPPORTED) text else "$text ($codeName)"

    companion object {
        /**
         * [knownUnsupportedCodec]: verification already found that this device has no decoder for the file; that
         * is the most precise answer whatever code the player reported.
         */
        fun classify(errorCode: Int, knownUnsupportedCodec: Boolean = false): PlaybackFailure = when {
            knownUnsupportedCodec -> FORMAT_NOT_SUPPORTED
            errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ||
                errorCode == PlaybackException.ERROR_CODE_IO_NO_PERMISSION -> FILE_UNAVAILABLE
            errorCode in 2000..2999 -> READ_FAILED
            errorCode in 3000..3999 -> DAMAGED_OR_UNSUPPORTED_FILE
            errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED -> FORMAT_NOT_SUPPORTED
            errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES -> FORMAT_TOO_DEMANDING
            errorCode in 4000..4999 -> DECODER_PROBLEM
            errorCode in 5000..5999 -> AUDIO_OUTPUT
            else -> UNKNOWN
        }
    }
}
