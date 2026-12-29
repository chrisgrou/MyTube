package com.chrisgrou.mytube.cast

import com.chrisgrou.mytube.PlaybackCommand
import com.chrisgrou.mytube.PlaybackInfo
import java.io.IOException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Plays videos on a paired TV and keeps track of what it's doing. Use from the
 * main thread only, which is also where [listener] is called; the network work
 * happens on threads of its own.
 */
class TvCast(
    private val deviceName: String,
    private val deviceId: String,
    private val mainThread: Executor,
    /** SystemClock.elapsedRealtime(), which PlaybackInfo.reportedAt is measured in. */
    private val clock: () -> Long,
    /** Title and channel of a video the TV moved on to by itself; blocking, null if unknown. */
    private val describeVideo: (videoId: String) -> Pair<String, String>?,
    private val listener: Listener,
) {
    enum class End { DISCONNECTED, TV_CLOSED, CONNECTION_FAILED }

    interface Listener {
        /** The TV is ready for [play]. */
        fun onCastConnected()

        /** [info] changed. */
        fun onCastChanged(info: PlaybackInfo)

        /** The TV hasn't reacted to [play]. It may still do. */
        fun onTvNotAnswering()

        fun onCastEnded(reason: End)
    }

    /** What the TV is playing; null until the first [play] and after the end. */
    var info: PlaybackInfo? = null
        private set

    /** Trying to connect, or connected. */
    val isActive get() = connection != null

    /** Ready for [play], whether or not it's playing something already. */
    val connectedTv: Tv? get() = connection?.takeIf { it.connected }?.tv

    private var connection: Connection? = null
    private var playRequestedAt = 0L

    fun connect(tv: Tv) {
        if (connection == null) connection = Connection(tv).apply { start() }
    }

    /** Plays the video of [video] from its position. Needs onCastConnected first. */
    fun play(video: PlaybackInfo) {
        val connection = connection ?: return
        // A live stream (no duration) should start at the TV's own live edge.
        val position = if (video.durationMs > 0) video.positionAt(clock()) else 0
        playRequestedAt = clock()
        update(
            video.copy(
                playing = true,
                positionMs = position,
                speed = 1f,
                hasPrevious = true,
                hasNext = true,
                tvName = connection.tv.name,
                tvVolume = connection.volume,
            )
        )
        connection.send("setPlaylist", "videoId" to video.videoId, "currentTime" to seconds(position))
        connection.expectAnswer()
        if (video.title.isEmpty()) connection.describe(video.videoId)
    }

    /** [command] is one of PlaybackCommand. */
    fun control(command: String, value: Long) {
        val connection = connection ?: return
        val info = info ?: return
        val position = info.positionAt(clock())
        // Shown at once, without waiting for the TV to confirm.
        when (command) {
            PlaybackCommand.PLAY -> {
                connection.send("play")
                update(info.copy(playing = true, positionMs = position))
            }
            PlaybackCommand.PAUSE -> {
                connection.send("pause")
                update(info.copy(playing = false, positionMs = position))
            }
            PlaybackCommand.SEEK_TO -> seekTo(value)
            PlaybackCommand.SEEK_BY -> seekTo(position + value)
            PlaybackCommand.PREVIOUS -> connection.send("previous")
            PlaybackCommand.NEXT -> connection.send("next")
            // SmartTube takes a delta of -1 to mean there is none, so use larger steps.
            PlaybackCommand.VOLUME_BY -> connection.send("setVolume", "delta" to value.toString())
            PlaybackCommand.DISCONNECT -> disconnect()
        }
    }

    private fun seekTo(target: Long) {
        val info = info ?: return
        val position = target.coerceIn(0, if (info.durationMs > 0) info.durationMs else Long.MAX_VALUE)
        connection?.send("seekTo", "newTime" to seconds(position))
        update(info.copy(positionMs = position))
    }

    /** The TV goes on playing by itself, unless [stopTv]. */
    fun disconnect(stopTv: Boolean = false) {
        val connection = connection ?: return
        if (stopTv) connection.send("stopVideo")
        end(End.DISCONNECTED)
    }

    private fun end(reason: End) {
        connection?.close()
        connection = null
        info = null
        listener.onCastEnded(reason)
    }

    private fun update(newInfo: PlaybackInfo) {
        val stamped = newInfo.copy(reportedAt = clock())
        info = stamped
        listener.onCastChanged(stamped)
    }

    private fun seconds(ms: Long) = (ms / 1000.0).toString()

    private inner class Connection(val tv: Tv) {
        /** One thread, so commands reach the TV in the order they were given. */
        private val network = Executors.newSingleThreadScheduledExecutor()
        private val session = LoungeSession(tv, deviceName, deviceId) { event -> onMain { handle(event) } }
        private var tvIsOpen = false
        var connected = false
            private set
        private var answered = false

        /** The TV's, in percent; 0 until it says. */
        var volume = 0
            private set

        private fun onMain(block: () -> Unit) = mainThread.execute {
            if (connection === this) block()
        }

        fun start() {
            network.execute {
                try {
                    session.open()
                } catch (e: IOException) {
                    onMain { end(End.CONNECTION_FAILED) }
                    return@execute
                }
                onMain {
                    listenForEvents()
                    // Unless open() has already reported the TV: see TV_REJOIN_S.
                    if (!connected) after(TV_REJOIN_S) { if (!connected) end(End.TV_CLOSED) }
                }
            }
        }

        private fun after(seconds: Long, block: () -> Unit) {
            network.schedule({ onMain(block) }, seconds, TimeUnit.SECONDS)
        }

        private fun listenForEvents() {
            thread(name = "tv-events", isDaemon = true) {
                try {
                    session.listen()
                } catch (e: IOException) {
                    onMain { end(End.CONNECTION_FAILED) }
                }
            }
        }

        fun expectAnswer() {
            answered = false
            after(ANSWER_EXPECTED_S) { if (!answered) listener.onTvNotAnswering() }
        }

        fun describe(videoId: String) {
            thread(name = "tv-video-title", isDaemon = true) {
                val (title, channel) = describeVideo(videoId) ?: return@thread
                onMain {
                    info?.takeIf { it.videoId == videoId }?.let {
                        update(it.copy(title = title, channel = channel, positionMs = it.positionAt(clock())))
                    }
                }
            }
        }

        fun send(command: String, vararg params: Pair<String, String>) {
            network.execute {
                try {
                    session.send(command, params.toMap())
                } catch (e: IOException) {
                    // If the network is really gone, listen() will find out and end this.
                }
            }
        }

        fun close() {
            network.execute {
                try {
                    session.close()
                } catch (e: IOException) {
                    // Nothing left to leave.
                }
            }
            network.shutdown()
        }

        private fun handle(event: TvEvent) {
            when (event) {
                is TvEvent.Presence -> {
                    tvIsOpen = event.open
                    if (event.open && !connected) {
                        connected = true
                        listener.onCastConnected()
                    } else if (!event.open && connected) {
                        after(TV_ABSENCE_ALLOWED_S) { if (!tvIsOpen) end(End.TV_CLOSED) }
                    }
                }
                is TvEvent.Volume -> {
                    volume = event.percent
                    info?.let { update(it.copy(tvVolume = volume, positionMs = it.positionAt(clock()))) }
                }
                is TvEvent.NothingPlaying -> info?.let {
                    if (!isSettling()) update(it.copy(playing = false, positionMs = it.positionAt(clock())))
                }
                is TvEvent.Playback -> info?.let { onPlayback(it, event) }
            }
        }

        private fun onPlayback(current: PlaybackInfo, event: TvEvent.Playback) {
            answered = true
            val isAnotherVideo = event.videoId != null && event.videoId != current.videoId
            if (!isAnotherVideo) {
                update(
                    current.copy(
                        playing = event.playing,
                        positionMs = event.positionMs,
                        durationMs = if (event.durationMs > 0) event.durationMs else current.durationMs,
                    )
                )
                return
            }
            if (isSettling()) return

            val videoId = event.videoId!!
            update(
                current.copy(
                    playing = event.playing,
                    videoId = videoId,
                    title = "",
                    channel = "",
                    positionMs = event.positionMs,
                    durationMs = event.durationMs,
                )
            )
            describe(videoId)
        }

        /** Right after play(), the TV may still be reporting what it was doing before. */
        private fun isSettling() = clock() - playRequestedAt < SETTLING_MS
    }

    private companion object {
        const val SETTLING_MS = 5_000L
        const val ANSWER_EXPECTED_S = 20L

        // The TV's app reconnects every few minutes and is absent for some seconds
        // each time. Wait a little if that's when we happen to connect, and longer
        // before giving up on something that was working.
        const val TV_REJOIN_S = 6L
        const val TV_ABSENCE_ALLOWED_S = 15L
    }
}
