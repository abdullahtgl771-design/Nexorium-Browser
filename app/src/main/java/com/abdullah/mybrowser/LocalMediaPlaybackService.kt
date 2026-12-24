package com.nexorium.browser

/**
 * Dedicated MediaSession for local Media Center audio.
 * Kept separate from browser/web media so their metadata, state and controls
 * cannot overwrite one another in Android's system media notification.
 */
class LocalMediaPlaybackService : MediaPlaybackService() {
    override val notificationId: Int = 4202
    override val sessionTag: String = "NexoriumLocalMedia"
}
