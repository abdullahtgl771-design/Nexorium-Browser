package com.nexorium.browser

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadata
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper

class MediaPlaybackService : Service() {
    private lateinit var session: MediaSession
    private var title = "Media playing"
    private var artist = "Nexorium Browser"
    private var playing = false
    private var localPlayback = false
    private var artwork: Bitmap? = null
    private var artworkUri: String? = null
    private var duration = 0L
    private var position = 0L
    private var playbackSpeed = 1f
    private var foregroundStarted = false
    private var serviceDestroyed = false
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        createChannel()
        session = MediaSession(this, "NexoriumBrowserMedia").apply {
            setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS)
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = sendControl("play")
                override fun onPause() = sendControl("pause")
                override fun onStop() = sendControl("pause")
                override fun onSkipToPrevious() = sendControl("previous")
                override fun onSkipToNext() = sendControl("next")
            })
            isActive = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                title = intent.getStringExtra(EXTRA_TITLE)?.take(180)?.ifBlank { "Media playing" } ?: "Media playing"
                artist = intent.getStringExtra(EXTRA_ARTIST)?.take(180)?.ifBlank { "Nexorium Browser" } ?: "Nexorium Browser"
                playing = intent.getBooleanExtra(EXTRA_PLAYING, true)
                localPlayback = intent.getBooleanExtra(EXTRA_LOCAL_PLAYBACK, false)
                duration = intent.getLongExtra(EXTRA_DURATION, 0L).coerceAtLeast(0L)
                position = intent.getLongExtra(EXTRA_POSITION, 0L).coerceIn(0L, duration.takeIf { it > 0L } ?: Long.MAX_VALUE)
                playbackSpeed = intent.getFloatExtra(EXTRA_SPEED, 1f).takeIf { it.isFinite() && it > 0f } ?: 1f
                val requestedArtworkUri = intent.getStringExtra(EXTRA_ARTWORK_URI)
                if (requestedArtworkUri != artworkUri) {
                    artwork?.recycle()
                    artwork = null
                    artworkUri = requestedArtworkUri
                }
                updateSession()
                val notification = buildNotification()
                if (!foregroundStarted) {
                    startForeground(NOTIFICATION_ID, notification)
                    foregroundStarted = true
                } else {
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification)
                }
                if (localPlayback && !requestedArtworkUri.isNullOrBlank() && artwork == null) {
                    loadArtworkAsync(requestedArtworkUri)
                }
            }
            ACTION_UPDATE -> {
                if (!foregroundStarted) return START_NOT_STICKY
                title = intent.getStringExtra(EXTRA_TITLE)?.take(180)?.ifBlank { title } ?: title
                artist = intent.getStringExtra(EXTRA_ARTIST)?.take(180)?.ifBlank { artist } ?: artist
                duration = intent.getLongExtra(EXTRA_DURATION, duration).coerceAtLeast(0L)
                position = intent.getLongExtra(EXTRA_POSITION, position).coerceIn(0L, duration.takeIf { it > 0L } ?: Long.MAX_VALUE)
                playbackSpeed = intent.getFloatExtra(EXTRA_SPEED, playbackSpeed).takeIf { it.isFinite() && it > 0f } ?: playbackSpeed
                playing = intent.getBooleanExtra(EXTRA_PLAYING, false)
                updateSession()
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification())
            }
            ACTION_PLAY -> sendControl("play")
            ACTION_PAUSE -> sendControl("pause")
            ACTION_PREVIOUS -> sendControl("previous")
            ACTION_NEXT -> sendControl("next")
            ACTION_STOP -> {
                stopForeground(STOP_FOREGROUND_REMOVE)
                foregroundStarted = false
                stopSelf()
                return START_NOT_STICKY
            }
        }
        return START_NOT_STICKY
    }

    private fun updateSession() {
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, duration)
                .apply { artwork?.let { putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) } }
                .build()
        )
        val state = if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
        val baseActions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP
        val actions = if (localPlayback) baseActions or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SKIP_TO_NEXT else baseActions
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(actions)
                .setState(state, position, if (playing) playbackSpeed else 0f)
                .build()
        )
    }

    private fun sendControl(action: String) {
        val controlAction = if (localPlayback) ACTION_LOCAL_MEDIA_CONTROL else ACTION_MEDIA_CONTROL
        sendBroadcast(
            Intent(controlAction)
                .setPackage(packageName)
                .putExtra(EXTRA_CONTROL, action)
        )
    }

    private fun loadArtworkAsync(uri: String) {
        Thread {
            val loaded = loadArtwork(uri)
            mainHandler.post {
                if (!serviceDestroyed && localPlayback && artworkUri == uri && loaded != null) {
                    artwork?.recycle()
                    artwork = loaded
                    updateSession()
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, buildNotification())
                } else {
                    loaded?.recycle()
                }
            }
        }.start()
    }

    private fun loadArtwork(uri: String?): Bitmap? {
        if (uri.isNullOrBlank()) return null
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(this, Uri.parse(uri))
            val bytes = retriever.embeddedPicture ?: return null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 512) sample *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
                inSampleSize = sample
            })
        } catch (_: Exception) {
            null
        } finally {
            try { retriever.release() } catch (_: Exception) {}
        }
    }

    private fun buildNotification(): Notification {
        val openTarget = if (localPlayback) MediaCenterActivity::class.java else MainActivity::class.java
        val openIntent = PendingIntent.getActivity(
            this, 10,
            Intent(this, openTarget).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val pauseIntent = PendingIntent.getService(
            this, 11, Intent(this, MediaPlaybackService::class.java).setAction(ACTION_PAUSE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val playIntent = PendingIntent.getService(
            this, 12, Intent(this, MediaPlaybackService::class.java).setAction(ACTION_PLAY),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val previousIntent = PendingIntent.getService(
            this, 13, Intent(this, MediaPlaybackService::class.java).setAction(ACTION_PREVIOUS),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val nextIntent = PendingIntent.getService(
            this, 14, Intent(this, MediaPlaybackService::class.java).setAction(ACTION_NEXT),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL_ID) else Notification.Builder(this)
        val compactActions = if (localPlayback) intArrayOf(0, 1, 2) else intArrayOf(0)
        val actions = mutableListOf<Notification.Action>()
        if (localPlayback) {
            actions.add(Notification.Action.Builder(android.R.drawable.ic_media_previous, "Previous", previousIntent).build())
        }
        actions.add(
            Notification.Action.Builder(
                if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                if (playing) "Pause" else "Play",
                if (playing) pauseIntent else playIntent
            ).build()
        )
        if (localPlayback) {
            actions.add(Notification.Action.Builder(android.R.drawable.ic_media_next, "Next", nextIntent).build())
        }
        builder
            .setSmallIcon(applicationInfo.icon)
            .setLargeIcon(artwork)
            .setContentTitle(title)
            .setContentText(artist)
            .setContentIntent(openIntent)
            .setCategory(Notification.CATEGORY_TRANSPORT)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setOngoing(playing)
            .also { notification -> actions.forEach { notification.addAction(it) } }
            .setStyle(
                Notification.MediaStyle()
                    .setMediaSession(session.sessionToken)
                    .setShowActionsInCompactView(*compactActions)
            )
        return builder.build()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Media playback", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Playback controls for audio and video in Nexorium Browser"
                    setShowBadge(false)
                }
            )
        }
    }

    override fun onDestroy() {
        serviceDestroyed = true
        if (::session.isInitialized) {
            session.isActive = false
            session.release()
        }
        artwork?.recycle()
        artwork = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "com.vortex.browser.MEDIA_START"
        const val ACTION_UPDATE = "com.vortex.browser.MEDIA_UPDATE"
        const val ACTION_PLAY = "com.vortex.browser.MEDIA_PLAY"
        const val ACTION_PAUSE = "com.vortex.browser.MEDIA_PAUSE"
        const val ACTION_PREVIOUS = "com.vortex.browser.MEDIA_PREVIOUS"
        const val ACTION_NEXT = "com.vortex.browser.MEDIA_NEXT"
        const val ACTION_STOP = "com.vortex.browser.MEDIA_STOP"
        const val ACTION_MEDIA_CONTROL = "com.vortex.browser.MEDIA_CONTROL"
        const val ACTION_LOCAL_MEDIA_CONTROL = "com.vortex.browser.LOCAL_MEDIA_CONTROL"
        const val EXTRA_TITLE = "media_title"
        const val EXTRA_ARTIST = "media_artist"
        const val EXTRA_PLAYING = "media_playing"
        const val EXTRA_LOCAL_PLAYBACK = "local_media_playback"
        const val EXTRA_ARTWORK_URI = "media_artwork_uri"
        const val EXTRA_DURATION = "media_duration"
        const val EXTRA_POSITION = "media_position"
        const val EXTRA_SPEED = "media_speed"
        const val EXTRA_CONTROL = "media_control"
        private const val CHANNEL_ID = "nexorium_media_playback"
        private const val NOTIFICATION_ID = 4201
    }
}
