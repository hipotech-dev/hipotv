package com.hipotv.player

/**
 * Who may connect to the playback session. This app's own player screens must always connect: they run under this
 * app's user id. Beyond that, the system decides which other controllers are trusted (system UI, media keys,
 * notification listeners the user enabled). Anyone else is turned away.
 *
 * Pure so a test can hold the rule: refusing the app itself leaves the player without a session.
 */
internal object SessionTrustPolicy {
    fun allow(controllerUid: Int, ownUid: Int, trustedBySystem: Boolean): Boolean =
        controllerUid == ownUid || trustedBySystem
}
