package com.chrisgrou.mytube

/** What the page says it's playing (reportPlayback in FeedScript.kt) or, while casting, the TV (TvCast). */
data class PlaybackInfo(
    val playing: Boolean = false,
    /** False for muted videos such as feed previews, which don't count as background playback. */
    val audible: Boolean = false,
    /** Empty when the page has no video worth describing. */
    val videoId: String = "",
    val title: String = "",
    val channel: String = "",
    val positionMs: Long = 0,
    /** 0 for a live stream, which has no length and can't be seeked. */
    val durationMs: Long = 0,
    val speed: Float = 1f,
    val hasPrevious: Boolean = false,
    val hasNext: Boolean = false,
    /** SystemClock.elapsedRealtime() at which positionMs was true. */
    val reportedAt: Long = 0,
    /** The TV it's playing on; empty for the phone. */
    val tvName: String = "",
    /** In percent; 0 until the TV has reported it. */
    val tvVolume: Int = 0,
) {
    /** Where playback should have got to by [now], on the same clock as [reportedAt]. */
    fun positionAt(now: Long): Long {
        val position = if (playing) positionMs + ((now - reportedAt) * speed).toLong() else positionMs
        return if (durationMs > 0) position.coerceAtMost(durationMs) else position
    }
}

/** Of a video, as its creator or YouTube has divided it. */
data class Chapter(val startMs: Long, val title: String)

/** Carried out by the page (__mytubeControl in FeedScript.kt) or, while casting, by the TV (TvCast). */
object PlaybackCommand {
    const val PLAY = "play"
    const val PAUSE = "pause"
    const val PREVIOUS = "previous"
    const val NEXT = "next"
    /** Value: milliseconds to move by, negative for backwards. */
    const val SEEK_BY = "seekBy"
    /** Value: position in milliseconds. */
    const val SEEK_TO = "seekTo"

    // Only while casting.
    /** Value: percentage points to change the TV's volume by. */
    const val VOLUME_BY = "volumeBy"
    const val DISCONNECT = "disconnect"
}

/**
 * Connects PlaybackService (the media notification, lock screen and headset
 * buttons) with what's playing, the page or a TV, which only MainActivity can
 * reach: it keeps [info] up to date and sets [send] for as long as it exists.
 */
object PlaybackControl {
    var info = PlaybackInfo()
    var send: ((command: String, value: Long) -> Unit)? = null
}
