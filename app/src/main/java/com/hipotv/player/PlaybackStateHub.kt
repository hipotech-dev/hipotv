package com.hipotv.player

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The few playback facts the service and the UI share. The service and the UI live in one process, so plain flows
 * carry them. They used to sit in the service's companion; they are here so that there is one place to look, and so
 * that the service is not the owner of state that [PlaybackManager] and the diagnostics also read.
 *
 * This is only a home for these values. It decides nothing: the recovery ladder, the picture watchdog and the
 * policies that read them are unchanged.
 */
internal object PlaybackStateHub {
    /**
     * The media id whose first video frame was drawn, or null. [PlaybackManager] compares it with what is playing to
     * find a missing picture.
     */
    val renderedFrame = MutableStateFlow<String?>(null)

    /** A video decoder error: which media, and whether a frame had already been drawn (a different failure). */
    data class CodecError(val mediaId: String?, val afterFirstFrame: Boolean, val atMs: Long)

    val codecError = MutableStateFlow<CodecError?>(null)

    /** The media id that every recovery step failed for, or null. The screens turn it into "Still loading, press play". */
    val gaveUp = MutableStateFlow<String?>(null)

    /** The video decoder that was last initialised, for diagnostics. */
    @Volatile var lastDecoder: String = ""

    /**
     * Set by the one PlaybackManager. Called on the main thread just before the player is released, so a view
     * that draws on it lets go first.
     */
    @Volatile var onRendererReleasing: (() -> Unit)? = null
}
