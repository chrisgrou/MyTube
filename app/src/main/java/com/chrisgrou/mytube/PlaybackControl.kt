package com.chrisgrou.mytube

/** What the page says it's playing; see reportPlayback in FeedScript.kt. */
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
)

/** The names __mytubeControl in FeedScript.kt understands. */
object PlaybackCommand {
    const val PLAY = "play"
    const val PAUSE = "pause"
    const val PREVIOUS = "previous"
    const val NEXT = "next"
    /** Value: milliseconds to move by, negative for backwards. */
    const val SEEK_BY = "seekBy"
    /** Value: position in milliseconds. */
    const val SEEK_TO = "seekTo"
}

/**
 * Connects PlaybackService (the media notification, lock screen and headset
 * buttons) with the page, which only MainActivity can reach: it keeps [info] up
 * to date and sets [send] for as long as it exists.
 */
object PlaybackControl {
    var info = PlaybackInfo()
    var send: ((command: String, value: Long) -> Unit)? = null
}
