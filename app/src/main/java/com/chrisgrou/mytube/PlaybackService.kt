package com.chrisgrou.mytube

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationCompat
import androidx.media.app.NotificationCompat.MediaStyle

/**
 * A minimal foreground service whose only job is to keep the app process (and so
 * the WebView, and so YouTube's own audio/video element) alive once the user
 * locks the screen or switches away — without it, Android stops or eventually
 * kills a backgrounded app, which cuts the audio. Started when a video starts
 * playing (MainActivity's onVideoPlayingChanged, via the injected script's
 * play/pause events) and stopped (after a short debounce — see
 * MainActivity.setPlaybackServiceRunning) when it stops.
 *
 * Deliberately does NOT request its own audio focus. It used to (for other apps
 * to duck/pause, like any other media app would trigger), but that meant two
 * separate AudioFocusRequest holders within the same process — this service's,
 * and the one Chromium/WebView already registers on its own for the actual
 * playing <video> element. Every genuine play resumed this service (after a
 * pause stopped it and abandoned its focus), so every resume re-requested
 * focus, which interrupted the WebView's own already-held request — Chromium
 * reacted to that as a focus loss and auto-paused the video within
 * milliseconds. Ducking/pausing for other apps' audio already happens via the
 * WebView's own focus handling, so this service doesn't need to duplicate it.
 *
 * Has a play/pause media notification (MediaSessionCompat + MediaStyle):
 * tapping it, or a lock-screen/bluetooth media button, calls
 * PlaybackControl.toggleHandler, which MainActivity wires to run JS on the
 * WebView — this service has no way to touch the page's video directly.
 */
class PlaybackService : Service() {

    private lateinit var mediaSession: MediaSessionCompat

    override fun onCreate() {
        super.onCreate()
        mediaSession = MediaSessionCompat(this, "MyTubePlaybackSession").apply {
            setFlags(
                MediaSessionCompat.FLAG_HANDLES_MEDIA_BUTTONS or
                    MediaSessionCompat.FLAG_HANDLES_TRANSPORT_CONTROLS
            )
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() = PlaybackControl.toggleHandler?.invoke() ?: Unit
                override fun onPause() = PlaybackControl.toggleHandler?.invoke() ?: Unit
            })
            isActive = true
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_TOGGLE) {
            PlaybackControl.toggleHandler?.invoke()
            return START_NOT_STICKY
        }

        val playing = intent?.getBooleanExtra(EXTRA_PLAYING, true) ?: true
        updateMediaSessionState(playing)

        val notification = buildNotification(playing)
        // Android 14 (API 34) requires the foreground service type on the call
        // itself, matching the one declared in the manifest, not just the latter.
        // Safe to call again on every state update: idempotent while already
        // foreground, just refreshes the notification content.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        // If the process dies there's no page left to play, so don't come back
        // with a "playing" notification that controls nothing.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        mediaSession.isActive = false
        mediaSession.release()
        super.onDestroy()
    }

    private fun updateMediaSessionState(playing: Boolean) {
        val state = if (playing) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED
        mediaSession.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(PlaybackStateCompat.ACTION_PLAY or PlaybackStateCompat.ACTION_PAUSE)
                .setState(state, PlaybackStateCompat.PLAYBACK_POSITION_UNKNOWN, 1f)
                .build()
        )
    }

    private fun buildNotification(playing: Boolean): Notification {
        createNotificationChannelIfNeeded()

        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val toggleIntent = PendingIntent.getService(
            this,
            0,
            Intent(this, PlaybackService::class.java).setAction(ACTION_TOGGLE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val toggleIcon = if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        val toggleLabel = getString(if (playing) R.string.playback_action_pause else R.string.playback_action_play)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.playback_notification_text))
            .setContentIntent(contentIntent)
            .addAction(toggleIcon, toggleLabel, toggleIntent)
            .setStyle(MediaStyle().setMediaSession(mediaSession.sessionToken).setShowActionsInCompactView(0))
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    private fun createNotificationChannelIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return

        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.playback_notification_channel),
            NotificationManager.IMPORTANCE_LOW
        )
        manager.createNotificationChannel(channel)
    }

    companion object {
        private const val CHANNEL_ID = "playback"
        private const val NOTIFICATION_ID = 1
        const val EXTRA_PLAYING = "playing"
        private const val ACTION_TOGGLE = "com.chrisgrou.mytube.action.TOGGLE_PLAYBACK"
    }
}
