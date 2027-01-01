package com.chrisgrou.mytube

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.webkit.JavascriptInterface
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONException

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
    private val onShortPanelOpen: (Boolean) -> Unit,
    private val onPlaybackChanged: (PlaybackInfo) -> Unit,
    private val onVideoAspectChanged: (isPortrait: Boolean) -> Unit,
    private val onOpenChannel: (url: String) -> Boolean,
    private val castState: () -> String,
    private val onOpenCast: () -> Unit,
    private val onChapters: (List<Chapter>) -> Unit = {},
    private val onToggleChapters: () -> Unit = {},
    private val onControlsShown: (Boolean) -> Unit = {},
    private val onChannel: (url: String, picture: String) -> Unit = { _, _ -> },
    /** Null for a page that has nothing to do with the mini player. */
    private val mini: MiniPlayerBridge? = null,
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
    fun isPauseShortForCommentsEnabled(): Boolean {
        return Prefs(context).pauseShortForComments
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

    /** From a Share button; false if the page is to do what it would have. */
    @JavascriptInterface
    fun copyLink(url: String): Boolean {
        if (!url.startsWith("https://youtu.be/") && !url.startsWith("https://youtube.com/")) return false
        mainHandler.post {
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            clipboard.setPrimaryClip(ClipData.newPlainText("YouTube", url))
            // Newer Android shows what has been copied by itself.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                Toast.makeText(context, R.string.link_copied, Toast.LENGTH_SHORT).show()
            }
        }
        return true
    }

    /** From a comment; false if the page is to open it by itself. */
    @JavascriptInterface
    fun openChannel(url: String): Boolean = onOpenChannel(url)

    /** Comments or description over a Short, which back closes first. */
    @JavascriptInterface
    fun setShortPanelOpen(open: Boolean) {
        mainHandler.post { onShortPanelOpen(open) }
    }

    /** '' without a TV, "paired" or "connected"; changes come through __mytubeSetCastState. */
    @JavascriptInterface
    fun getCastState(): String = castState()

    @JavascriptInterface
    fun openCast() {
        mainHandler.post { onOpenCast() }
    }

    /** What the page is to the mini player: see miniState in FeedScript.kt. */
    @JavascriptInterface
    fun getMiniState(): String = mini?.state() ?: "none"

    @JavascriptInterface
    fun getQueuedIds(): String = mini?.queuedIds().orEmpty()

    @JavascriptInterface
    fun minimize() {
        mainHandler.post { mini?.minimize() }
    }

    /**
     * Where a finger can pull the video down: left, top, width and height, as parts of the
     * page's width, or an empty list.
     */
    @JavascriptInterface
    fun setPullBox(json: String) {
        mainHandler.post { mini?.setPullBox(json) }
    }

    /** From the page behind the player's. */
    @JavascriptInterface
    fun openVideo(url: String) {
        mainHandler.post { mini?.openVideo(url) }
    }

    @JavascriptInterface
    fun toggleQueued(url: String, title: String, channel: String) {
        mainHandler.post { mini?.toggleQueued(url, title, channel) }
    }

    @JavascriptInterface
    fun playNextInQueue() {
        mainHandler.post { mini?.playNextInQueue() }
    }

    /** What's free under the mini player, as a part of the page's width, or -1 if it's to be hidden. */
    @JavascriptInterface
    fun setMiniBottom(bottom: Double) {
        mainHandler.post { mini?.setBottom(bottom.toFloat()) }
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

    /** Of the video on the page: [[start in ms, title], ...], empty for one without any. */
    @JavascriptInterface
    fun setChapters(json: String) {
        val chapters = try {
            val array = JSONArray(json)
            List(array.length()) { array.getJSONArray(it).run { Chapter(getLong(0), getString(1)) } }
        } catch (e: JSONException) {
            emptyList()
        }
        mainHandler.post { onChapters(chapters) }
    }

    /** Of the video on the page: the addresses of its page and its picture; empty for none. */
    @JavascriptInterface
    fun setChannel(url: String, picture: String) {
        mainHandler.post { onChannel(url, picture) }
    }

    /** Its button for them has been pressed in fullscreen. */
    @JavascriptInterface
    fun toggleChapters() {
        mainHandler.post { onToggleChapters() }
    }

    /** YouTube's buttons on the video, which hide by themselves. */
    @JavascriptInterface
    fun setControlsShown(shown: Boolean) {
        mainHandler.post { onControlsShown(shown) }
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

/** All but the first two are called on the main thread. */
interface MiniPlayerBridge {
    fun state(): String
    fun queuedIds(): String
    fun minimize()
    fun setPullBox(json: String)
    fun openVideo(url: String)
    fun toggleQueued(url: String, title: String, channel: String)
    fun playNextInQueue()
    fun setBottom(partOfWidth: Float)
}
