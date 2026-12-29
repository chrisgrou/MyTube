package com.chrisgrou.mytube

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.webkit.JavascriptInterface

/**
 * Bridge exposed to the page as `window.MyTubeNative`. Kept intentionally small:
 * a read of the current filter preference, a way to open the native Settings
 * screen from the injected cog button, and a hook the page uses to tell native
 * code when a touch gesture starts inside one of its own nested scrollable
 * regions (a bottom sheet, a comments panel, ...) so SwipeRefreshLayout's pull
 * gesture doesn't fight with scrolling that content, plus a report of what's
 * playing, for keeping the screen awake and for the media notification.
 */
class WebAppInterface(
    private val context: Context,
    private val onSetPullToRefreshAllowed: (Boolean) -> Unit,
    private val onLeaveYouTubeSettings: () -> Boolean,
    private val onShowKeyboard: () -> Unit,
    private val onCommentsCoverPage: (Boolean) -> Unit,
    private val onShortPanelOpen: (Boolean) -> Unit,
    private val onPlaybackChanged: (PlaybackInfo) -> Unit,
    private val onVideoAspectChanged: (isPortrait: Boolean) -> Unit,
    private val onOpenChannel: (url: String) -> Boolean,
    private val onHeaderSpace: (dp: Int) -> Unit,
) {

    private val mainHandler = Handler(Looper.getMainLooper())

    @JavascriptInterface
    fun isHideImagePostsEnabled(): Boolean {
        return Prefs(context).hideImagePosts
    }

    /** The ids of HideableElement, separated by spaces. */
    @JavascriptInterface
    fun getHiddenElements(): String {
        val prefs = Prefs(context)
        return HideableElement.entries.filter(prefs::isHidden).joinToString(" ") { it.id }
    }

    @JavascriptInterface
    fun isAdBlockEnabled(): Boolean {
        return Prefs(context).blockAds
    }

    @JavascriptInterface
    fun isThreadedRepliesEnabled(): Boolean {
        return Prefs(context).threadedReplies
    }

    @JavascriptInterface
    fun isFastStartEnabled(): Boolean {
        return Prefs(context).fastStart
    }

    @JavascriptInterface
    fun getHomeLayout(): String {
        return Prefs(context).homeLayout.id
    }

    @JavascriptInterface
    fun getPreferredVideoQuality(): String {
        return Prefs(context).videoQuality
    }

    @JavascriptInterface
    fun openSettings() {
        val intent = Intent(context, SettingsActivity::class.java)
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }

    /** For a text box the page has focused by itself, which doesn't open the keyboard. */
    @JavascriptInterface
    fun showKeyboard() {
        mainHandler.post { onShowKeyboard() }
    }

    /** From a comment; false if the page is to open it by itself. */
    @JavascriptInterface
    fun openChannel(url: String): Boolean = onOpenChannel(url)

    /** Comments or description over a Short, which back closes first. */
    @JavascriptInterface
    fun setShortPanelOpen(open: Boolean) {
        mainHandler.post { onShortPanelOpen(open) }
    }

    /** Where YouTube's header has a free place for a button, from the right; -1 for nowhere. */
    @JavascriptInterface
    fun setHeaderSpace(dp: Int) {
        mainHandler.post { onHeaderSpace(dp) }
    }

    @JavascriptInterface
    fun setCommentsCoverPage(cover: Boolean) {
        mainHandler.post { onCommentsCoverPage(cover) }
    }

    /** For the back arrow of YouTube's settings; false if the page is to go back by itself. */
    @JavascriptInterface
    fun leaveYouTubeSettings(): Boolean = onLeaveYouTubeSettings()

    @JavascriptInterface
    fun setPullToRefreshAllowed(allowed: Boolean) {
        // JavascriptInterface methods run on a background thread; SwipeRefreshLayout
        // must only be touched from the UI thread.
        mainHandler.post { onSetPullToRefreshAllowed(allowed) }
    }

    @JavascriptInterface
    fun setPlayback(
        playing: Boolean,
        audible: Boolean,
        videoId: String,
        title: String,
        channel: String,
        positionMs: Double,
        durationMs: Double,
        speed: Double,
        hasPrevious: Boolean,
        hasNext: Boolean,
    ) {
        val info = PlaybackInfo(
            playing, audible, videoId, title, channel,
            positionMs.toLong(), durationMs.toLong(), speed.toFloat(),
            hasPrevious, hasNext,
            reportedAt = SystemClock.elapsedRealtime(),
        )
        mainHandler.post { onPlaybackChanged(info) }
    }

    @JavascriptInterface
    fun setVideoAspect(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        mainHandler.post { onVideoAspectChanged(height > width) }
    }

    /** For the lines FeedScript.kt adds to the debug log that Settings copies. */
    @JavascriptInterface
    fun logDebug(message: String) {
        DebugLog.add(message)
    }

    // Last volume/mute the user left a video at, so the next one opens the
    // same way instead of resetting to full volume every time. Read once per
    // video (loadedmetadata) and written on the page's own 'volumechange'.
    @JavascriptInterface
    fun getPreferredVolume(): Double = Prefs(context).videoVolume.toDouble()

    @JavascriptInterface
    fun isPreferredMuted(): Boolean = Prefs(context).videoMuted

    @JavascriptInterface
    fun setPreferredVolume(volume: Double, muted: Boolean) {
        val prefs = Prefs(context)
        prefs.videoVolume = volume.toFloat().coerceIn(0f, 1f)
        prefs.videoMuted = muted
    }
}
