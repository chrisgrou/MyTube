package com.chrisgrou.mytube

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import androidx.media.VolumeProviderCompat
import androidx.media.app.NotificationCompat.MediaStyle
import androidx.media.utils.MediaConstants
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import kotlin.concurrent.thread

/**
 * A minimal foreground service whose only job is to keep the app process (and so
 * the WebView, and so YouTube's own audio/video element) alive once the user
 * locks the screen or switches away — without it, Android stops or eventually
 * kills a backgrounded app, which cuts the audio. Started when a video starts
 * playing and stopped, after a delay, when it stops — see
 * MainActivity.updatePlaybackService.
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
 * Shows what's playing, with its thumbnail and controls, as a media notification.
 * The page, or the TV while casting, is the source of everything on it and
 * carries out every button press; this service reaches it through PlaybackControl.
 *
 * Android 13+ draws the media controls from the session's metadata and playback
 * state and ignores the notification's own actions; older versions do the
 * opposite. Hence both.
 */
class PlaybackService : Service() {

    /** A button in the media controls. */
    private enum class Control(
        val command: String,
        val value: Long,
        @DrawableRes val icon: Int,
        @StringRes val label: Int,
    ) {
        PREVIOUS(PlaybackCommand.PREVIOUS, 0, R.drawable.ic_skip_previous, R.string.playback_action_previous),
        REWIND(PlaybackCommand.SEEK_BY, -SEEK_STEP_MS, R.drawable.ic_replay_10, R.string.playback_action_rewind),
        PLAY(PlaybackCommand.PLAY, 0, R.drawable.ic_play, R.string.playback_action_play),
        PAUSE(PlaybackCommand.PAUSE, 0, R.drawable.ic_pause, R.string.playback_action_pause),
        FORWARD(PlaybackCommand.SEEK_BY, SEEK_STEP_MS, R.drawable.ic_forward_10, R.string.playback_action_forward),
        NEXT(PlaybackCommand.NEXT, 0, R.drawable.ic_skip_next, R.string.playback_action_next),
        DISCONNECT(PlaybackCommand.DISCONNECT, 0, R.drawable.ic_close, R.string.cast_disconnect);

        fun press() = send(command, value)
    }

    private lateinit var mediaSession: MediaSessionCompat
    private val mainHandler = Handler(Looper.getMainLooper())
    private val httpClient by lazy { OkHttpClient() }

    /** The video [artwork] belongs to, or is being downloaded for. */
    private var artworkVideoId = ""
    private var artwork: Bitmap? = null

    /** Takes over the volume buttons while casting. */
    private var tvVolume: VolumeProviderCompat? = null

    override fun onCreate() {
        super.onCreate()
        mediaSession = MediaSessionCompat(this, "MyTubePlaybackSession").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() = Control.PLAY.press()
                override fun onPause() = Control.PAUSE.press()
                override fun onSkipToPrevious() = Control.PREVIOUS.press()
                override fun onSkipToNext() = Control.NEXT.press()
                override fun onSeekTo(position: Long) = send(PlaybackCommand.SEEK_TO, position)
                override fun onCustomAction(action: String, extras: Bundle?) = pressControl(action)
            })
            // Keeps ±10 from moving into these places when there's no video to skip to.
            setExtras(Bundle().apply {
                putBoolean(MediaConstants.SESSION_EXTRAS_KEY_SLOT_RESERVATION_SKIP_TO_PREV, true)
                putBoolean(MediaConstants.SESSION_EXTRAS_KEY_SLOT_RESERVATION_SKIP_TO_NEXT, true)
            })
            isActive = true
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val pressed = intent?.action
        if (pressed != null) {
            pressControl(pressed)
        } else {
            loadArtwork(PlaybackControl.info.videoId)
            show(PlaybackControl.info)
        }
        // If the process dies there's no page left to play, so don't come back
        // with a "playing" notification that controls nothing.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        artworkVideoId = ""
        mediaSession.isActive = false
        mediaSession.release()
        super.onDestroy()
    }

    private fun pressControl(name: String) {
        Control.values().find { it.name == name }?.press()
    }

    /** Safe to call again on every update: once in the foreground, it only refreshes. */
    private fun show(info: PlaybackInfo) {
        mediaSession.setMetadata(metadataFor(info))
        mediaSession.setPlaybackState(playbackStateFor(info))
        routeVolumeButtons(info)
        val notification = buildNotification(info)
        // Android 14 (API 34) requires the foreground service type on the call
        // itself, matching the one declared in the manifest, not just the latter.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun routeVolumeButtons(info: PlaybackInfo) {
        if (info.tvName.isEmpty()) {
            if (tvVolume != null) mediaSession.setPlaybackToLocal(AudioManager.STREAM_MUSIC)
            tvVolume = null
            return
        }
        val provider = tvVolume ?: TvVolume().also {
            mediaSession.setPlaybackToRemote(it)
            tvVolume = it
        }
        provider.currentVolume = info.tvVolume
    }

    private class TvVolume : VolumeProviderCompat(VOLUME_CONTROL_RELATIVE, 100, 0) {
        /** [direction] is 1 or -1, and 0 when the button is released. */
        override fun onAdjustVolume(direction: Int) {
            if (direction != 0) send(PlaybackCommand.VOLUME_BY, direction * TV_VOLUME_STEP)
        }
    }

    /** The buttons besides play and skip. A TV can be seeked with the bar; ±10 makes room for leaving it. */
    private fun extraControlsFor(info: PlaybackInfo): List<Control> = when {
        info.tvName.isNotEmpty() -> listOf(Control.DISCONNECT)
        info.durationMs > 0 -> listOf(Control.REWIND, Control.FORWARD)
        else -> emptyList()
    }

    private fun metadataFor(info: PlaybackInfo): MediaMetadataCompat =
        MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, titleOf(info))
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, subtitleOf(info))
            .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, if (info.durationMs > 0) info.durationMs else -1)
            .putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, artwork)
            .build()

    private fun playbackStateFor(info: PlaybackInfo): PlaybackStateCompat {
        var actions = PlaybackStateCompat.ACTION_PLAY or PlaybackStateCompat.ACTION_PAUSE or
            PlaybackStateCompat.ACTION_PLAY_PAUSE
        if (info.hasPrevious) actions = actions or PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS
        if (info.hasNext) actions = actions or PlaybackStateCompat.ACTION_SKIP_TO_NEXT

        val builder = PlaybackStateCompat.Builder()
        if (info.durationMs > 0) actions = actions or PlaybackStateCompat.ACTION_SEEK_TO
        for (control in extraControlsFor(info)) {
            builder.addCustomAction(control.name, getString(control.label), control.icon)
        }
        return builder
            .setActions(actions)
            .setState(
                if (info.playing) PlaybackStateCompat.STATE_PLAYING else PlaybackStateCompat.STATE_PAUSED,
                info.positionMs,
                if (info.playing) info.speed else 0f,
                info.reportedAt
            )
            .build()
    }

    private fun buildNotification(info: PlaybackInfo): Notification {
        createNotificationChannelIfNeeded()

        val extra = extraControlsFor(info)
        val controls = listOfNotNull(
            Control.PREVIOUS.takeIf { info.hasPrevious },
            Control.REWIND.takeIf { it in extra },
            if (info.playing) Control.PAUSE else Control.PLAY,
            Control.FORWARD.takeIf { it in extra },
            Control.NEXT.takeIf { info.hasNext },
            Control.DISCONNECT.takeIf { it in extra },
        )
        val compact = controls.indices.filter {
            controls[it] != Control.PREVIOUS && controls[it] != Control.NEXT
        }

        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_play)
            .setContentTitle(titleOf(info))
            .setContentText(subtitleOf(info))
            .setLargeIcon(artwork)
            .setContentIntent(openApp)
            .setStyle(
                MediaStyle()
                    .setMediaSession(mediaSession.sessionToken)
                    .setShowActionsInCompactView(*compact.toIntArray())
            )
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
        for (control in controls) {
            val press = PendingIntent.getService(
                this,
                0,
                Intent(this, PlaybackService::class.java).setAction(control.name),
                PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(control.icon, getString(control.label), press)
        }
        return builder.build()
    }

    private fun titleOf(info: PlaybackInfo) = info.title.ifEmpty { getString(R.string.app_name) }

    private fun subtitleOf(info: PlaybackInfo) =
        listOf(info.tvName, info.channel).filter { it.isNotEmpty() }.joinToString(" · ")

    /** Downloads the video's thumbnail, unless it's already here, and shows it when it arrives. */
    private fun loadArtwork(videoId: String) {
        if (videoId == artworkVideoId) return
        artworkVideoId = videoId
        artwork = null
        if (!VIDEO_ID.matches(videoId)) return
        thread(name = "artwork") {
            val bitmap = THUMBNAILS.firstNotNullOfOrNull { (file, scaleDown) ->
                download("https://i.ytimg.com/vi/$videoId/$file", scaleDown)
            }
            mainHandler.post {
                if (bitmap != null && videoId == artworkVideoId) {
                    artwork = bitmap
                    show(PlaybackControl.info)
                }
            }
        }
    }

    private fun download(url: String, scaleDown: Int): Bitmap? = try {
        httpClient.newCall(Request.Builder().url(url).build()).execute().use { response ->
            val bytes = if (response.isSuccessful) response.body?.bytes() else null
            val options = BitmapFactory.Options().apply { inSampleSize = scaleDown }
            bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size, options) }
        }
    } catch (e: IOException) {
        null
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

    private companion object {
        const val CHANNEL_ID = "playback"
        const val NOTIFICATION_ID = 1
        const val SEEK_STEP_MS = 10_000L
        const val TV_VOLUME_STEP = 5L

        val VIDEO_ID = Regex("[\\w-]{11}")

        /**
         * File and how many times to shrink it: 1280x720, which some videos lack,
         * then 320x180, which all have.
         */
        val THUMBNAILS = listOf("hq720.jpg" to 2, "mqdefault.jpg" to 1)

        fun send(command: String, value: Long) {
            PlaybackControl.send?.invoke(command, value)
        }
    }
}
