package com.chrisgrou.mytube

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.util.Log
import android.view.inputmethod.InputMethodManager
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import com.chrisgrou.mytube.cast.Tv
import com.chrisgrou.mytube.cast.TvCast
import com.chrisgrou.mytube.cast.TvPairingActivity
import com.chrisgrou.mytube.cast.TvRemoteSheet
import com.chrisgrou.mytube.cast.fetchTitleAndChannel
import com.chrisgrou.mytube.ui.FullscreenPanel
import com.chrisgrou.mytube.ui.showChoiceSheet
import com.chrisgrou.mytube.ui.showQueueSheet
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.abs

const val HOME_URL = "https://m.youtube.com/"
/** Path of YouTube's own Settings page (confirmed from a captured page snapshot). */
const val SETTINGS_PAGE_PATH = "/select_site"

/** On the intent that opens a page from the app's own settings, to go back to them from it. */
const val EXTRA_FROM_APP_SETTINGS = "fromAppSettings"
class MainActivity : AppCompatActivity() {

    private lateinit var webView: PlayerWebView
    private lateinit var progressBar: ProgressBar
    private lateinit var swipeRefresh: PullToRefreshLayout
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var fullscreenContainer: PlayerGestureLayout? = null
    private lateinit var buttonSettings: View

    private lateinit var tvCast: TvCast

    /** YouTube's settings were opened from the app's; read from the page's thread too. */
    @Volatile
    private var cameFromAppSettings = false
    /** Where in the page's history the video or Short is that another app opened. */
    private var videoFromOutsideAt: Int? = null
    /** In the background with nothing playing: only the user can start something, from the notification. */
    private var startsNothing = false

    /** Open while the user is looking at it. */
    private var tvRemote: TvRemoteSheet? = null

    /** The page's last report, whatever a TV may be playing meanwhile. */
    private var pageInfo = PlaybackInfo()

    /** Until this time, the page isn't allowed to start the video we've just sent to the TV. */
    private var keepPagePausedUntil = 0L

    private var keyboardOpen = false

    /** What the page's Cast button shows; read from the page's thread too. */
    @Volatile
    private var castState = ""

    /** To tell a video that was just opened from more news about the same one. */
    private var lastVideoId: String? = null
    private var shortPanelOpen = false

    /** Open over the page, while looking at the channel of someone who commented. */
    private var channelPage: ChannelPage? = null
    private var resumeAfterChannel = false

    /** Of the video on the page. */
    private var chapters = emptyList<Chapter>()
    private var controlsShown = false
    private var channelUrl = ""
    private var channelPictureUrl = ""
    private var channelPicture: Bitmap? = null
    /** Only in fullscreen. */
    private var fullscreenPanel: FullscreenPanel? = null

    private lateinit var miniPlayer: MiniPlayer
    private lateinit var browseContainer: FrameLayout
    private val queue = PlayQueue(::onQueueChanged)

    /** Made the first time a video is minimized, and kept behind the player's page after that. */
    private var browsePage: BrowsePage? = null

    /** The user is looking at [browsePage], with the player's page in the bar or (without [inMini]) closed. */
    @Volatile
    private var browsing = false
    @Volatile
    private var inMini = false

    /** Where in the player's history back leads to [browsePage] instead. */
    private var historyBeforeBrowsing = -1

    /**
     * Shape of the most recently played video, reported from the page. Decides
     * which way fullscreen rotates; null until a video reports its dimensions,
     * in which case landscape is assumed (the common case).
     */
    private var lastVideoIsPortrait: Boolean? = null

    /** Whether the fallback for a failed fullscreen-on-rotation is showing. */
    private var autoLandscapeActive = false

    /** Hides the page between turning the phone sideways and fullscreen. */
    private var rotationCover: View? = null
    private var coveredAt = 0L
    private val removeRotationCover = Runnable { hideRotationCover() }

    /** Fullscreen entered with the phone already sideways: turning it back leaves it. */
    private var fullscreenFollowsRotation = false

    private var lastOrientation = Configuration.ORIENTATION_UNDEFINED
    private var rotatedAt = 0L
    private var rotationTouchAt = -TURNED_BACK_MS
    private var videoLastSeen: String? = null
    private var rotationSkipped = false
    private var rotationTaps = 0
    private val rotationFullscreenRunnable = Runnable { attemptFullscreenAfterRotation() }

    /**
     * Read by shouldInterceptRequest, which the WebView calls on a background
     * thread for every single request — far too hot to hit SharedPreferences in,
     * so the preference is mirrored here and refreshed in onResume (i.e. after
     * returning from Settings).
     */
    @Volatile
    private var adBlockEnabled: Boolean = true

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* no-op either way — see requestNotificationPermissionIfNeeded */ }

    private val tvPairingLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode == RESULT_OK) Prefs(this).tvs.firstOrNull()?.let(::connectTo)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        setUpEdgeToEdge()
        lastOrientation = resources.configuration.orientation

        val rootContainer = findViewById<View>(R.id.rootContainer)
        webView = findViewById(R.id.webView)
        progressBar = findViewById(R.id.progressBar)
        swipeRefresh = findViewById(R.id.swipeRefresh)
        buttonSettings = findViewById(R.id.buttonSettings)
        buttonSettings.visibility = View.GONE
        buttonSettings.setOnClickListener {
            if (!returnToAppSettings()) startActivity(Intent(this, SettingsActivity::class.java))
        }
        tvCast = TvCast(
            deviceName = Build.MODEL,
            deviceId = Prefs(this).castDeviceId,
            mainThread = ContextCompat.getMainExecutor(this),
            clock = SystemClock::elapsedRealtime,
            describeVideo = ::fetchTitleAndChannel,
            listener = castListener,
        )
        updateCastState()

        swipeRefresh.setColorSchemeResources(R.color.youtube_red)
        swipeRefresh.setOnRefreshListener { webView.reload() }
        // Down on the video is for the mini player, and on a Short for the previous one.
        swipeRefresh.isAllowed = { !findViewById<PlayerFrame>(R.id.playerFrame).touchedVideo && !isOnShort() }

        requestNotificationPermissionIfNeeded()

        // Edge-to-edge draws the WebView behind the status/navigation bars for a
        // borderless look, but without this the page's own top content renders
        // underneath the status bar and becomes unreachable. Padding the WebView
        // itself doesn't work — WebView doesn't honor its own padding for laying
        // out rendered page content — so pad the parent container instead, which
        // genuinely shrinks the WebView's bounds.
        ViewCompat.setOnApplyWindowInsetsListener(rootContainer) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            // Edge-to-edge also means that the keyboard covers the page instead of
            // making it shorter, and the box for a reply is at the bottom.
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, keyboard.bottom))
            keyboardOpen = insets.isVisible(WindowInsetsCompat.Type.ime())
            placeMini()
            WindowInsetsCompat.CONSUMED
        }
        ViewCompat.requestApplyInsets(rootContainer)

        webView.setUpForYouTube(
            WebAppInterface(
                context = this,
                onSetPullToRefreshAllowed = { allowed -> swipeRefresh.isEnabled = allowed },
                onLeaveYouTubeSettings = ::returnToAppSettings,
                onShowKeyboard = ::showKeyboard,
                onShortPanelOpen = { open -> shortPanelOpen = open },
                onPlaybackChanged = ::onPageReport,
                onVideoAspectChanged = { isPortrait ->
                    lastVideoIsPortrait = isPortrait
                    findVideoForMini()
                },
                onOpenChannel = ::openChannel,
                castState = { castState },
                onOpenCast = ::onCastButtonPressed,
                onChapters = {
                    chapters = it
                    fullscreenPanel?.setChapters(it)
                },
                onChannel = { url, picture ->
                    channelUrl = url
                    if (picture != channelPictureUrl) loadChannelPicture(picture)
                },
                onToggleChapters = { fullscreenPanel?.toggleChapters() },
                onControlsShown = {
                    controlsShown = it
                    fullscreenPanel?.setControlsShown(it)
                },
                mini = miniBridge { if (browsing) "mini" else "page" },
            )
        )

        PlaybackControl.send = { command, value ->
            if (command != PlaybackCommand.PAUSE) startsNothing = false
            when {
                command == PlaybackCommand.NEXT && queue.size > 0 -> playNextInQueue()
                tvCast.info != null -> tvCast.control(command, value)
                else -> controlPage(command, value)
            }
        }

        browseContainer = findViewById(R.id.browseContainer)
        findViewById<PlayerFrame>(R.id.playerFrame).apply {
            onPullStart = ::onPullStart
            onPull = { down -> miniPlayer.pull(down) }
            onPullEnd = ::onPullEnd
        }
        miniPlayer = MiniPlayer(
            bar = findViewById(R.id.miniPlayer),
            frame = findViewById(R.id.playerFrame),
            control = { command -> PlaybackControl.send?.invoke(command, 0) },
            onOpen = ::openPlayerPage,
            onQueue = ::showQueue,
            onClose = ::onMiniClosePressed,
        )

        adBlockEnabled = Prefs(this).blockAds

        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest
            ): WebResourceResponse? {
                if (adBlockEnabled && AdBlocker.shouldBlock(request.url.toString())) {
                    return AdBlocker.blockedResponse()
                }
                return null
            }

            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean = openOutside(url)

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                shortPanelOpen = false
            }

            override fun onPageFinished(view: WebView, url: String?) {
                super.onPageFinished(view, url)
                view.evaluateJavascript(FeedScript.SCRIPT, null)
                swipeRefresh.isRefreshing = false
                swipeRefresh.isEnabled = true
                updateSettingsButton()
                findVideoForMini()
            }

            // YouTube navigates to its own Settings page (and elsewhere) mostly via
            // pushState rather than a full page load, so onPageFinished alone
            // misses it — this fires on both kinds of navigation.
            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                updateSettingsButton()
                castNewVideo()
                onVideoOpenedSideways()
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                if (channelPage == null && !browsing) showProgress(newProgress)
            }

            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                // Turned back upright before the page got there: going on would keep it sideways.
                val turnedBack = !isLandscape() && SystemClock.uptimeMillis() - rotationTouchAt < TURNED_BACK_MS
                if (customView != null) {
                    callback.onCustomViewHidden()
                    return
                }
                if (turnedBack) {
                    DebugLog.add("MyTube[rotate] turned back before fullscreen")
                    // Later, as the page isn't through with entering yet.
                    handler.post { callback.onCustomViewHidden() }
                    return
                }
                customView = view
                customViewCallback = callback
                enterFullscreen(view)
            }

            override fun onHideCustomView() {
                leaveFullscreenIfActive()
            }

            override fun onConsoleMessage(message: ConsoleMessage): Boolean {
                if (message.message().contains("MyTube")) {
                    Log.d("MyTubeWebView", "${message.message()} (${message.sourceId()}:${message.lineNumber()})")
                }
                return true
            }
        }

        if (savedInstanceState != null) {
            webView.restoreState(savedInstanceState)
            youTubeUrlFrom(intent)?.let { webView.loadUrl(it) }
        } else {
            val url = youTubeUrlFrom(intent)
            url?.let(::rememberVideoFromOutside)
            webView.loadUrl(url ?: HOME_URL)
        }
    }

    /** Whether [url] isn't for the app to show, and was opened in the user's browser or another app. */
    private fun openOutside(url: String): Boolean {
        val isWeb = url.startsWith("http://") || url.startsWith("https://")
        if (isWeb) {
            val host = Uri.parse(url).host?.lowercase(Locale.ROOT) ?: ""
            if (INTERNAL_LINK_HOST_SUFFIXES.any { host == it || host.endsWith(".$it") }) return false
        }
        return try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            true
        } catch (e: ActivityNotFoundException) {
            !isWeb
        }
    }

    /** Called from the page's thread; false for the page to open it by itself. */
    private fun openChannel(url: String): Boolean {
        if (!ChannelPage.isChannel(url)) return false
        runOnUiThread { showChannel(url) }
        return true
    }

    private fun showChannel(url: String) {
        if (channelPage != null) return
        // A video goes on, as with its comments open, but a Short would play over and over.
        resumeAfterChannel = isOnShort() && pageInfo.playing
        if (resumeAfterChannel) controlPage("pause")
        channelPage = ChannelPage(
            container = findViewById(R.id.rootContainer),
            above = findViewById(R.id.playerFrame),
            background = getColor(if (isDarkTheme()) R.color.page_dark else R.color.white),
            bridge = WebAppInterface(
                context = this,
                onSetPullToRefreshAllowed = {},
                onLeaveYouTubeSettings = { false },
                onShowKeyboard = {},
                onShortPanelOpen = {},
                onPlaybackChanged = {},
                onVideoAspectChanged = {},
                onOpenChannel = { false },
                castState = { castState },
                onOpenCast = ::onCastButtonPressed,
            ),
            isAdBlockEnabled = { adBlockEnabled },
            onProgress = ::showProgress,
            openOutside = ::openOutside,
            onLeave = { next ->
                closeChannel(resume = false)
                webView.loadUrl(next)
            },
        ).also { it.open(url) }
    }

    private fun closeChannel(resume: Boolean = true) {
        val page = channelPage ?: return
        channelPage = null
        page.close(animate = resume)
        webView.requestFocus()
        if (resume && resumeAfterChannel) controlPage("play")
    }

    private fun showProgress(progress: Int) {
        progressBar.progress = progress
        progressBar.visibility = if (progress in 1..99) View.VISIBLE else View.GONE
    }

    private fun isOnShort() = webView.url?.let { Uri.parse(it).path }?.startsWith("/shorts/") == true

    private fun isDarkTheme() =
        resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    /** Back from a video or Short that another app opened is back to that app: see [backToOtherApp]. */
    private fun rememberVideoFromOutside(url: String) {
        videoFromOutsideAt = if (!cameFromAppSettings && BrowsePage.isVideo(url)) webView.copyBackForwardList().currentIndex + 1 else null
    }

    /**
     * Not to the page before it, which may be another video: that would start by itself,
     * and be heard behind the other app.
     */
    private fun backToOtherApp(): Boolean {
        val at = videoFromOutsideAt ?: return false
        if (!(isOnShort() || isOnVideoPage()) || webView.copyBackForwardList().currentIndex > at) return false
        videoFromOutsideAt = null
        controlPage(PlaybackCommand.PAUSE)
        pageInfo = pageInfo.copy(playing = false)
        moveTaskToBack(true)
        return true
    }

    override fun onStart() {
        super.onStart()
        startsNothing = false
    }

    override fun onStop() {
        super.onStop()
        startsNothing = !(pageInfo.playing && pageInfo.audible)
    }

    /**
     * Handles a YouTube link tapped in another app while MyTube is already
     * running (launchMode singleTask reuses this instance instead of creating a
     * second one, delivering the new link here rather than to a fresh onCreate).
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        youTubeUrlFrom(intent)?.let {
            closeChannel(resume = false)
            rememberVideoFromOutside(it)
            if (browsing && !BrowsePage.isVideo(it)) {
                browsePage?.webView?.loadUrl(it)
            } else {
                openVideo(it)
            }
        }
    }

    /** The one the user is looking at. */
    private fun currentPage(): WebView = browsePage?.webView?.takeIf { browsing } ?: webView

    /** [state] is asked for from the page's thread. */
    private fun miniBridge(state: () -> String) = object : MiniPlayerBridge {
        override fun state() = state()
        override fun queuedIds() = queue.ids
        override fun minimize() = this@MainActivity.minimize()
        override fun setPullBox(json: String) {
            pullBox = parseBox(json)
            miniPlayer.setPullBox(pullBox)
        }
        override fun openVideo(url: String) = this@MainActivity.openVideo(url)
        override fun toggleQueued(url: String, title: String, channel: String) {
            val id = VIDEO_ID_IN_URL.find(url)?.groupValues?.get(1) ?: return
            val added = queue.toggle(QueuedVideo(id, title, channel))
            val message = if (added) getString(R.string.queue_added, queue.size) else getString(R.string.queue_removed)
            Toast.makeText(this@MainActivity, message, Toast.LENGTH_SHORT).show()
        }
        override fun playNextInQueue() = this@MainActivity.playNextInQueue()
        override fun setBottom(partOfWidth: Float) {
            miniBottom = partOfWidth
            placeMini()
        }
    }

    /** Where the video is, while it can be pulled down. */
    private var pullBox: List<Float>? = null
    /** The page behind began with the channel of the video, so there back is to the video. */
    private var returnsToVideo = false
    /** What the video was opened from, while the page behind it is its channel instead. */
    private var pageUnderChannel: String? = null
    /** Null until the page behind has said where its tabs are. */
    private var miniBottom: Float? = null

    private fun placeMini() {
        val bottom = miniBottom ?: (USUAL_TABS_DP / resources.configuration.screenWidthDp)
        miniPlayer.setPlace((bottom.coerceAtLeast(0f) * browseContainer.width).toInt(), bottom < 0 || keyboardOpen)
    }

    /** Puts the video in the bar, over a page to look around in. */
    private fun minimize(onNotReady: () -> Unit = { showMessage(getString(R.string.mini_not_ready)) }) {
        if (!canMinimize()) return
        withVideoBox(onNotReady) {
            prepareBrowsePage()
            showBrowsePage(withMini = true)
        }
    }

    private fun canMinimize() = !browsing && isOnVideoPage() && customView == null && channelPage == null

    private fun withVideoBox(onNotReady: () -> Unit = {}, then: () -> Unit) {
        webView.evaluateJavascript(PLAYER_BOX_JS) { result ->
            val box = parseBox(result)
            when {
                !canMinimize() -> {}
                box == null -> onNotReady()
                else -> {
                    miniPlayer.setVideo(box)
                    then()
                }
            }
        }
    }

    /** The same, with the video following the finger that has just started to pull it down. */
    private fun onPullStart(): Boolean {
        val box = pullBox
        if (box == null || !canMinimize()) return false
        miniPlayer.setVideo(box)
        prepareBrowsePage()
        return true
    }

    private fun onPullEnd(down: Float, speed: Float) {
        if (canMinimize() && miniPlayer.pullsThrough(down, speed)) {
            showBrowsePage(withMini = true)
        } else {
            miniPlayer.expand(::hideBrowsePage)
        }
    }

    /** As YouTube's app does: the video goes on in the bar, over the page of its channel. */
    private fun openChannelFromFullscreen() {
        val url = channelUrl
        if (!ChannelPage.isChannel(url) || !leaveFullscreenIfActive()) return
        val video = pageInfo.videoId
        val askedAt = SystemClock.uptimeMillis()
        fun whenReady() {
            // Something else has been opened in the meantime.
            if (!canMinimize() || pageInfo.videoId != video) return
            val box = pullBox
            when {
                // Out of fullscreen and upright, with the video in its place.
                box != null -> {
                    miniPlayer.setVideo(box)
                    val isFirst = browsePage == null
                    val before = pageBeforeVideo() ?: browsePage?.webView?.url ?: HOME_URL
                    prepareBrowsePage(url)
                    pageUnderChannel = before
                    returnsToVideo = isFirst
                    showBrowsePage(withMini = true)
                    findVideoForMini()
                }
                SystemClock.uptimeMillis() - askedAt < LEAVE_FULLSCREEN_MS ->
                    handler.postDelayed(::whenReady, LEAVE_FULLSCREEN_POLL_MS)
                // No bar without knowing where the video is.
                else -> showChannel(url)
            }
        }
        whenReady()
    }

    private fun hideBrowsePage() {
        if (!browsing) browseContainer.visibility = View.INVISIBLE
    }

    /** To be seen behind the video on its way down. */
    private fun prepareBrowsePage(from: String? = pageBeforeVideo()) {
        val isDark = isDarkTheme()
        val background = getColor(if (isDark) R.color.page_dark else R.color.white)
        historyBeforeBrowsing = webView.copyBackForwardList().currentIndex
        // Only once: from the video, back leads here again.
        returnsToVideo = false
        pageUnderChannel = null
        val existing = browsePage
        if (existing == null) {
            browsePage = createBrowsePage(background).also { it.webView.loadUrl(from ?: HOME_URL) }
        } else if (from != null) {
            existing.webView.loadUrl(from)
        }
        browseContainer.visibility = View.VISIBLE
        miniPlayer.setColors(
            background = if (isDark) getColor(R.color.surface) else background,
            foreground = getColor(if (isDark) R.color.white else R.color.black),
        )
        placeMini()
        showInMini()
    }

    private fun showBrowsePage(withMini: Boolean) {
        browsing = true
        inMini = withMini
        if (!withMini) returnsToVideo = false
        hideRotationCover()
        setAutoLandscape(false)
        browseContainer.visibility = View.VISIBLE
        if (withMini) miniPlayer.minimize() else miniPlayer.close()
        browsePage?.webView?.requestFocus()
        onBrowsingChanged()
    }

    /**
     * The list or channel the video was opened from. Null if that's the page that's already
     * behind it, where the user is to find things as they left them.
     */
    private fun pageBeforeVideo(): String? {
        val history = webView.copyBackForwardList()
        for (index in history.currentIndex - 1 downTo maxOf(historyBeforeBrowsing + 1, 0)) {
            val url = history.getItemAtIndex(index).url
            if (!BrowsePage.isVideo(url) && Uri.parse(url).host == HOME_HOST) return url
        }
        return null
    }

    private fun createBrowsePage(background: Int) = BrowsePage(
        container = browseContainer,
        background = background,
        bridge = { refresh ->
            WebAppInterface(
                context = this,
                onSetPullToRefreshAllowed = { allowed -> refresh.isEnabled = allowed },
                onLeaveYouTubeSettings = ::returnToAppSettings,
                onShowKeyboard = {},
                onShortPanelOpen = {},
                // Only the player's page is to be heard.
                onPlaybackChanged = { info ->
                    if (info.playing && info.audible) {
                        browsePage?.webView?.evaluateJavascript("window.__mytubeControl('${PlaybackCommand.PAUSE}', 0);", null)
                    }
                },
                onVideoAspectChanged = {},
                onOpenChannel = { false },
                castState = { castState },
                onOpenCast = ::onCastButtonPressed,
                mini = miniBridge { if (inMini) "browse-mini" else "browse" },
            )
        },
        isAdBlockEnabled = { adBlockEnabled },
        onProgress = { if (browsing) showProgress(it) },
        openOutside = ::openOutside,
        onUrlChanged = ::updateSettingsButton,
        onVideo = { url -> openVideo(url) },
    )

    /** The video from the bar, in full. */
    private fun openPlayerPage() {
        if (!browsing) return
        browsing = false
        inMini = false
        miniPlayer.expand(::hideBrowsePage)
        webView.requestFocus()
        onBrowsingChanged()
        if (isLandscape()) onTurnedSideways()
    }

    private fun openVideo(url: String) {
        val isPlayingIt = inMini && VIDEO_ID_IN_URL.find(url)?.groupValues?.get(1) == videoIdOnPage()
        if (!isPlayingIt) {
            pageUnderChannel = null
            if (browsing) {
                // Until the next page is there, the last video would go on.
                controlPage(PlaybackCommand.PAUSE)
                historyBeforeBrowsing = webView.copyBackForwardList().currentIndex + 1
            }
            webView.loadUrl(url)
        }
        if (browsing) openPlayerPage()
    }

    private fun playNextInQueue() {
        val next = queue.take() ?: return
        playFromQueue(next)
    }

    private fun playFromQueue(video: QueuedVideo) {
        if (browsing) historyBeforeBrowsing = webView.copyBackForwardList().currentIndex + 1
        webView.loadUrl(video.url)
    }

    private fun showQueue() = showQueueSheet(
        context = this,
        videos = queue.list(),
        onPlay = { video -> queue.take(video.id)?.let(::playFromQueue) },
        onRemove = { video -> queue.take(video.id) },
    )

    private fun onQueueChanged() {
        val js = "window.__mytubeSetQueue && window.__mytubeSetQueue('${queue.ids}');"
        for (page in listOfNotNull(webView, browsePage?.webView)) page.evaluateJavascript(js, null)
        showInMini()
        if (playbackServiceRunning && tvCast.info == null) {
            showInNotification(PlaybackControl.info.copy(hasNext = pageInfo.hasNext || queue.size > 0))
        }
    }

    private fun showInMini() {
        val info = tvCast.info ?: pageInfo
        val title = info.title.ifEmpty { webView.title.orEmpty().removeSuffix(" - YouTube") }
        miniPlayer.show(info.copy(title = title, hasNext = info.hasNext || queue.size > 0), queue.size)
    }

    private fun onMiniClosePressed() {
        if (queue.size == 0) return closeVideo()
        showChoiceSheet(
            context = this,
            title = getString(R.string.queue_close_title),
            summary = getString(R.string.queue_close_summary, queue.size),
            options = listOf(getString(R.string.queue_close_confirm), getString(R.string.queue_close_cancel)),
        ) { index ->
            if (index == 0) {
                queue.clear()
                closeVideo()
            }
        }
    }

    /** Leaves only the page to look around in. */
    private fun closeVideo() {
        controlPage(PlaybackCommand.PAUSE)
        pageInfo = pageInfo.copy(playing = false)
        keepScreenOn(false)
        if (tvCast.info == null) stopPlaybackService()
        showBrowsePage(withMini = false)
    }

    private fun onBrowsingChanged() {
        val player = if (browsing) "mini" else "page"
        val behind = if (inMini) "browse-mini" else "browse"
        webView.evaluateJavascript("window.__mytubeSetMini && window.__mytubeSetMini('$player');", null)
        browsePage?.webView?.evaluateJavascript("window.__mytubeSetMini && window.__mytubeSetMini('$behind');", null)
        showProgress(100)
        updateSettingsButton()
    }

    /** Another video may be of another shape, and so may the page after turning the phone. */
    private fun findVideoForMini() {
        if (!inMini) return
        handler.removeCallbacks(findVideoRunnable)
        handler.postDelayed(findVideoRunnable, FIND_VIDEO_MS)
    }

    private val findVideoRunnable = Runnable {
        webView.evaluateJavascript(PLAYER_BOX_JS) { result ->
            if (inMini) parseBox(result)?.let(miniPlayer::setVideo)
        }
    }

    private fun parseBox(result: String?): List<Float>? =
        result?.trim('[', ']')?.split(",")?.mapNotNull { it.trim().toFloatOrNull() }?.takeIf { it.size == 4 }

    /** The YouTube link that was tapped in another app, or shared from it. */
    private fun youTubeUrlFrom(intent: Intent?): String? {
        val url = YouTubeLinks.from(intent)
        if (url == null) {
            if (intent?.action == Intent.ACTION_SEND) {
                Toast.makeText(this, R.string.share_no_link, Toast.LENGTH_LONG).show()
            }
            return null
        }
        cameFromAppSettings = intent?.getBooleanExtra(EXTRA_FROM_APP_SETTINGS, false) == true
        return url
    }

    /**
     * The Settings button is only shown on YouTube's own Settings page, as the way
     * in should FeedScript.kt ever fail to take over YouTube's button to it —
     * elsewhere it would just be another floating button competing with the feed.
     *
     * Driven purely by the WebView's current URL, so it doesn't depend on
     * anything about the page's DOM (unlike three earlier, all failed, attempts
     * to inject a row into the Settings page — see FeedScript.kt's git history).
     */
    private fun updateSettingsButton() {
        buttonSettings.visibility =
            if (isOnYouTubeSettings()) View.VISIBLE else View.GONE
    }

    /** For the Cast button, which is in the page's header: see CAST_CSS in FeedScript.kt. */
    private fun updateCastState() {
        val state = when {
            tvCast.connectedTv != null -> "connected"
            Prefs(this).tvs.isNotEmpty() -> "paired"
            else -> ""
        }
        if (state == castState) return
        castState = state
        for (page in listOfNotNull(webView, channelPage?.webView, browsePage?.webView)) {
            page.evaluateJavascript("window.__mytubeSetCastState && window.__mytubeSetCastState('$state');", null)
        }
    }

    private fun isOnYouTubeSettings() = currentPage().url?.let { Uri.parse(it).path } == SETTINGS_PAGE_PATH

    private fun showKeyboard() {
        if (keyboardOpen) return
        webView.requestFocus()
        getSystemService(InputMethodManager::class.java).showSoftInput(webView, InputMethodManager.SHOW_IMPLICIT)
    }

    /**
     * From YouTube's settings to the app's, if that's where they were opened from,
     * with the page from before them behind. Also called from the page's thread.
     */
    private fun returnToAppSettings(): Boolean {
        if (!cameFromAppSettings) return false
        cameFromAppSettings = false
        runOnUiThread {
            val page = currentPage()
            if (page.canGoBack()) page.goBack() else page.loadUrl(HOME_URL)
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        return true
    }

    private fun isOnVideoPage() = webView.url?.let { Uri.parse(it).path } == "/watch"

    /** None once the user has closed it, although the page is still there. */
    private fun videoIdOnPage(): String? =
        if (browsing && !inMini) null else VIDEO_ID_IN_URL.find(webView.url ?: "")?.groupValues?.get(1)

    private fun controlPage(command: String, value: Long = 0) {
        webView.evaluateJavascript("window.__mytubeControl && window.__mytubeControl('$command', $value);", null)
    }

    private fun onPageReport(info: PlaybackInfo) {
        if (browsing && !inMini) {
            // Closed while it was still loading.
            if (info.playing) controlPage(PlaybackCommand.PAUSE)
            return
        }
        if (startsNothing && info.playing && tvCast.info == null) {
            // Loaded just before leaving the app, say.
            controlPage(PlaybackCommand.PAUSE)
            return
        }
        if (info.videoId != pageInfo.videoId) findVideoForMini()
        pageInfo = info
        fullscreenPanel?.setVideo(info)
        showInMini()
        keepScreenOn(info.playing)
        if (tvCast.info == null) {
            updatePlaybackService(info.copy(hasNext = info.hasNext || queue.size > 0))
        } else if (info.playing && SystemClock.elapsedRealtime() < keepPagePausedUntil) {
            // It was still loading when it was sent to the TV, too early to be paused.
            controlPage(PlaybackCommand.PAUSE)
        }
    }

    private fun onCastButtonPressed() {
        val onTv = tvCast.info
        val connectedTv = tvCast.connectedTv
        when {
            onTv != null -> showTvRemote(onTv)
            connectedTv != null -> showConnectedTv(connectedTv)
            tvCast.isActive -> {}
            Prefs(this).tvs.isEmpty() -> pairTv()
            else -> chooseTv()
        }
    }

    private fun pairTv() = tvPairingLauncher.launch(Intent(this, TvPairingActivity::class.java))

    /** Also so that nothing starts on the TV from pressing the button by mistake. */
    private fun chooseTv() {
        val tvs = Prefs(this).tvs
        showChoiceSheet(
            context = this,
            title = getString(R.string.cast_choose_title),
            summary = getString(
                if (videoIdOnPage() != null) R.string.cast_choose_with_video else R.string.cast_choose_first
            ),
            options = tvs.map { it.name } + getString(R.string.pref_tv_add),
        ) { index -> if (index < tvs.size) connectTo(tvs[index]) else pairTv() }
    }

    private fun connectTo(tv: Tv) {
        if (tvCast.isActive) return
        Prefs(this).useTv(tv)
        showMessage(getString(R.string.cast_connecting, tv.name))
        tvCast.connect(tv)
    }

    /** Before there's something for the remote to control. */
    private fun showConnectedTv(tv: Tv) {
        // Such as a Short, which doesn't go to the TV by itself.
        val canPlayPage = videoIdOnPage() != null
        val options = listOfNotNull(
            getString(R.string.remote_play_this).takeIf { canPlayPage },
            getString(R.string.cast_disconnect),
        )
        showChoiceSheet(this, tv.name, getString(R.string.cast_connected_summary), options) { index ->
            if (canPlayPage && index == 0) castVideoOnPage() else tvCast.disconnect()
        }
    }

    /**
     * With a TV connected, a video that the user opens plays there. Not one that they
     * go back to, or it would take the place of what they've put on since; and not
     * Shorts, where every swipe is another video.
     */
    private fun castNewVideo() {
        val videoId = videoIdOnPage()
        if (videoId == lastVideoId) return
        lastVideoId = videoId
        if (videoId == null || !isOnVideoPage() || tvCast.connectedTv == null) return
        if (videoId == tvCast.info?.videoId) return
        val history = webView.copyBackForwardList()
        if (history.currentIndex < history.size - 1) return
        castVideoOnPage()
    }

    private fun showTvRemote(onTv: PlaybackInfo) {
        if (tvRemote != null) return
        tvRemote = TvRemoteSheet(
            context = this,
            info = onTv,
            isOnPage = { it.videoId == videoIdOnPage() },
            control = { command, value -> tvCast.control(command, value) },
            continueOnPhone = ::continueOnPhone,
            castPage = ::castVideoOnPage,
            onClosed = { tvRemote = null },
        )
    }

    private fun castVideoOnPage() {
        val videoId = videoIdOnPage() ?: return
        val now = SystemClock.elapsedRealtime()
        // The page may not have described the video yet, if it's still loading.
        val video = if (pageInfo.videoId == videoId) pageInfo else PlaybackInfo(videoId = videoId, reportedAt = now)
        keepPagePausedUntil = now + KEEP_PAGE_PAUSED_MS
        controlPage(PlaybackCommand.PAUSE)
        tvCast.play(video)
    }

    private fun continueOnPhone() {
        val position = tvCast.info?.positionAt(SystemClock.elapsedRealtime()) ?: return
        tvCast.disconnect(stopTv = true)
        controlPage(PlaybackCommand.SEEK_TO, position)
        controlPage(PlaybackCommand.PLAY)
    }

    private val castListener = object : TvCast.Listener {
        override fun onCastConnected() {
            updateCastState()
            if (videoIdOnPage() != null) castVideoOnPage()
            else showMessage(getString(R.string.cast_connected, tvCast.connectedTv?.name))
        }

        override fun onCastChanged(info: PlaybackInfo) {
            // The service stays for as long as the TV does, playing or not.
            handler.removeCallbacks(stopServiceRunnable)
            pausedAt = null
            holdPageVisible(false)
            if (showInNotification(info)) playbackServiceRunning = true
            tvRemote?.show(info)
            showInMini()
            updateCastState()
        }

        override fun onTvNotAnswering() = showMessage(getString(R.string.cast_not_answering))

        override fun onCastEnded(reason: TvCast.End) {
            tvRemote?.close()
            if (PlaybackControl.info.tvName.isNotEmpty()) {
                stopPlaybackService()
                PlaybackControl.info = pageInfo
                // In case another video is playing on the phone.
                updatePlaybackService(pageInfo)
            }
            updateCastState()
            when (reason) {
                TvCast.End.DISCONNECTED -> {}
                TvCast.End.TV_CLOSED -> showMessage(getString(R.string.cast_tv_closed))
                TvCast.End.CONNECTION_FAILED -> showMessage(getString(R.string.cast_failed))
            }
        }
    }

    private fun showMessage(text: String) = Toast.makeText(this, text, Toast.LENGTH_LONG).show()

    private fun setUpEdgeToEdge() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.isAppearanceLightStatusBars = false
        controller.isAppearanceLightNavigationBars = false
    }

    /**
     * Fullscreen playback: the player view goes edge to edge with the status and
     * navigation bars hidden (a swipe brings them back temporarily), the screen
     * rotates to landscape the way the YouTube app does, and vertical swipes on
     * the left/right half control brightness/volume.
     */
    /** Before it's needed, so that it's there as soon as the video is in fullscreen. */
    private fun loadChannelPicture(url: String) {
        channelPictureUrl = url
        channelPicture = null
        fullscreenPanel?.setChannelPicture(null)
        if (url.isEmpty()) return
        thread {
            val picture = downloadChannelPicture(url)
            runOnUiThread {
                // Another video may have come up in the meantime.
                if (url == channelPictureUrl) {
                    channelPicture = picture
                    fullscreenPanel?.setChannelPicture(picture)
                }
            }
        }
    }

    private fun enterFullscreen(playerView: View) {
        val container = PlayerGestureLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            visibilityGate.holdVisible = webView.visibilityGate.holdVisible
            addView(
                playerView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }

        FullscreenControls(container, window, ::pageInfo) { position ->
            controlPage(PlaybackCommand.SEEK_TO, position)
        }

        // Above the video, and below what the gestures show.
        fullscreenPanel = FullscreenPanel(
            context = this,
            playback = ::pageInfo,
            seekTo = { position -> controlPage(PlaybackCommand.SEEK_TO, position) },
            onChannel = ::openChannelFromFullscreen,
        ).also {
            it.setVideo(pageInfo)
            it.setChannelPicture(channelPicture)
            it.setChapters(chapters)
            it.setControlsShown(controlsShown)
            container.addView(it, 1)
        }

        fullscreenContainer = container

        (window.decorView as FrameLayout).addView(
            container,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        stopHoldingUpright()
        rotationCover?.bringToFront()
        uncoverWhen("window.__mytubeFullscreenReady && window.__mytubeFullscreenReady()")
        // Deliberately NOT hiding the WebView (no visibility = View.GONE here):
        // the opaque fullscreen container already covers it completely, and
        // marking the WebView not-shown makes Chromium treat its page as
        // backgrounded, throttling the very JS (YouTube's own seek/resume
        // handling) that needs to keep running for playback to resume after a
        // seek performed from this fullscreen view.

        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }

        if (autoLandscapeActive) {
            autoLandscapeActive = false
            setAutoLandscapeStyling(false)
        }

        // Already sideways: leave the orientation to the sensor, so that turning
        // the phone back to portrait leaves fullscreen (onConfigurationChanged).
        fullscreenFollowsRotation = isLandscape() && lastVideoIsPortrait != true
        if (fullscreenFollowsRotation) return
        // By its button, or else by something we don't know of yet.
        val sinceOurTouch = SystemClock.uptimeMillis() - rotationTouchAt
        DebugLog.add("MyTube[rotate] fullscreen while upright, ${sinceOurTouch}ms after our touch")

        // Rotate immediately from the last reported shape so there's no visible
        // flip, then confirm against the DOM in case the cached value came from
        // a different video (an autoplaying feed preview, say) and correct it.
        applyFullscreenOrientation(lastVideoIsPortrait)
        webView.evaluateJavascript(
            "window.__mytubeVideoIsPortrait && window.__mytubeVideoIsPortrait()"
        ) { result ->
            if (customView == null) return@evaluateJavascript
            when (result) {
                "true" -> applyFullscreenOrientation(true)
                "false" -> applyFullscreenOrientation(false)
            }
        }
    }

    /** Portrait videos (and Shorts) stay portrait; everything else goes landscape. */
    private fun applyFullscreenOrientation(isPortrait: Boolean?) {
        requestedOrientation = if (isPortrait == true) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
    }

    /**
     * Tears fullscreen down and tells the page about it. Returns false if there
     * was no fullscreen view, so the back key can fall through to normal
     * navigation. Also used by onHideCustomView, guarded so the page calling it
     * back after onCustomViewHidden() is a no-op.
     */
    private fun leaveFullscreenIfActive(): Boolean {
        if (customView == null) return false
        exitFullscreen()
        customView = null
        customViewCallback?.onCustomViewHidden()
        customViewCallback = null
        return true
    }

    private fun exitFullscreen() {
        val decor = window.decorView as FrameLayout
        fullscreenContainer?.let { decor.removeView(it) }
        fullscreenContainer = null
        fullscreenPanel = null
        webView.visibility = View.VISIBLE

        WindowInsetsControllerCompat(window, window.decorView)
            .show(WindowInsetsCompat.Type.systemBars())
        if (isLandscape() && !isInMultiWindowMode) {
            holdUpright()
        } else {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }

        // Hand brightness back to the system rather than pinning whatever the
        // user swiped to during that one video.
        window.attributes = window.attributes.apply {
            screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
    }


    /**
     * Fullscreen left with the page still sideways: the page is only for upright, as
     * sideways YouTube puts a column next to the video. Left to the sensor it would turn
     * right back (and into fullscreen), so that waits until the phone is turned sideways
     * anew.
     *
     * Not just until it's no longer sideways: Android keeps its last decision while the
     * phone is flat or at an angle, whatever is asked for here, so letting go then turned
     * the page back at once. And held upright is how the page would be anyway.
     */
    private fun holdUpright() {
        stopHoldingUpright()
        turnedByUs = false
        showRotationCover()
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        isHeldUpright = true
        // In case there's no sensor to say so.
        handler.postDelayed(noLongerSideways, FIRST_REPORT_MS)
        DebugLog.add("MyTube[rotate] held upright")
    }

    private fun stopHoldingUpright() {
        isHeldUpright = false
        wasNotSideways = false
        phoneIs = null
        handler.removeCallbacks(noLongerSideways)
        handler.removeCallbacks(backToSensor)
    }

    /**
     * Turns the video as the phone is turned, without waiting for Android: it wants a
     * steadier hand and a more exact angle, and often left the screen as it was the first
     * time. Only for a video, into and out of fullscreen; everything else is Android's.
     */
    private fun followPhone() {
        followedTo = null
        phoneAngle.start()
        isFollowing = true
    }

    private fun stopFollowingPhone() {
        phoneAngle.stop()
        isFollowing = false
        handler.removeCallbacks(turnSideways)
        handler.removeCallbacks(turnUpright)
    }

    private val phoneAngle by lazy {
        PhoneAngle(this) { degrees ->
            onPhoneMoved(degrees)
            onPhoneTurned(degrees)
        }
    }
    private var isFollowing = false
    private var leftSidewaysAt = 0L
    private var followedTo: Int? = null
    /** Sideways because of [turnSideways], so Android won't be turning it back. */
    private var turnedByUs = false

    private fun onPhoneMoved(degrees: Int) {
        val to = when {
            degrees < 0 -> Configuration.ORIENTATION_UNDEFINED
            abs(degrees % 180 - 90) <= SIDEWAYS_DEGREES -> Configuration.ORIENTATION_LANDSCAPE
            isUpright(degrees) -> Configuration.ORIENTATION_PORTRAIT
            else -> Configuration.ORIENTATION_UNDEFINED
        }
        if (to == followedTo) return
        if (followedTo == Configuration.ORIENTATION_LANDSCAPE) leftSidewaysAt = SystemClock.uptimeMillis()
        followedTo = to
        handler.removeCallbacks(turnSideways)
        handler.removeCallbacks(turnUpright)
        when (to) {
            Configuration.ORIENTATION_LANDSCAPE -> handler.postDelayed(turnSideways, FOLLOW_MS)
            Configuration.ORIENTATION_PORTRAIT -> handler.postDelayed(turnUpright, FOLLOW_UPRIGHT_MS)
        }
    }

    private fun isUpright(degrees: Int) = degrees in 0..UPRIGHT_DEGREES || degrees >= 360 - UPRIGHT_DEGREES

    private fun canTurnSideways() = isFollowing && !isHeldUpright && !isLandscape() &&
        !isInMultiWindowMode && canMinimize() &&
        // Turned off by the user, for all apps.
        Settings.System.getInt(contentResolver, Settings.System.ACCELEROMETER_ROTATION, 1) == 1

    private val turnSideways = Runnable {
        // In fullscreen without the phone having been turned for it, and now held to match: from here on it's as
        // if the phone had brought it there, so turning it upright leaves.
        if (customView != null && requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE) {
            fullscreenFollowsRotation = true
        }
        if (!canTurnSideways()) return@Runnable
        webView.evaluateJavascript("window.__mytubeVideoIsPortrait && window.__mytubeVideoIsPortrait()") { portrait ->
            if (portrait == "true" || followedTo != Configuration.ORIENTATION_LANDSCAPE || !canTurnSideways()) {
                return@evaluateJavascript
            }
            DebugLog.add("MyTube[rotate] phone turned sideways, says ${if (phoneAngle.works) "sensor" else "Android"}")
            turnedByUs = true
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
    }

    private val turnUpright = Runnable {
        val follows = if (customView != null) fullscreenFollowsRotation else turnedByUs
        if (!isLandscape() || !follows || isInMultiWindowMode) return@Runnable
        DebugLog.add("MyTube[rotate] phone turned upright in ${SystemClock.uptimeMillis() - leftSidewaysAt}ms")
        // Leaving it is what turns the page.
        if (!leaveFullscreenIfActive()) holdUpright()
    }

    private enum class Held { SIDEWAYS, NOT_SIDEWAYS, BETWEEN }

    /** Only while the page is held upright. */
    private var isHeldUpright = false
    private var phoneIs: Held? = null
    private var wasNotSideways = false
    private val noLongerSideways: Runnable = Runnable {
        wasNotSideways = true
        val source = if (phoneAngle.works) "sensor" else if (phoneAngle.asksAndroid) "Android" else "nobody"
        DebugLog.add("MyTube[rotate] phone no longer sideways, says $source")
        // Nobody would say when it's turned again, and it would be held forever.
        if (source == "nobody") backToSensor.run()
    }
    private val backToSensor: Runnable = Runnable {
        stopHoldingUpright()
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        DebugLog.add("MyTube[rotate] free to turn")
        turnSideways.run()
    }

    /**
     * [degrees] from upright, clockwise, or -1 when lying flat. Upright isn't asked for:
     * that kept the page from turning ever again for someone who holds the phone at an
     * angle or lying down.
     */
    private fun onPhoneTurned(degrees: Int) {
        if (!isHeldUpright) return
        val fromSideways = if (degrees < 0) 90 else abs(degrees % 180 - 90)
        val now = when {
            fromSideways <= SIDEWAYS_DEGREES -> Held.SIDEWAYS
            fromSideways > NOT_SIDEWAYS_DEGREES -> Held.NOT_SIDEWAYS
            else -> Held.BETWEEN
        }
        if (now == phoneIs) return
        phoneIs = now
        handler.removeCallbacks(noLongerSideways)
        handler.removeCallbacks(backToSensor)
        if (now == Held.NOT_SIDEWAYS && !wasNotSideways) handler.postDelayed(noLongerSideways, HELD_MS)
        if (now == Held.SIDEWAYS && wasNotSideways) handler.postDelayed(backToSensor, HELD_MS)
    }

    private fun keepScreenOn(keepOn: Boolean) {
        if (keepOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    private var playbackServiceRunning = false
    private val handler = Handler(Looper.getMainLooper())

    companion object {
        private const val STOP_SERVICE_DELAY_MS = 45_000L
        private const val STOP_SERVICE_DELAY_BACKGROUND_MS = 10 * 60_000L

        private const val HOME_HOST = "m.youtube.com"
        private const val PLAYER_BOX_JS = "window.__mytubePlayerBox && window.__mytubePlayerBox()"
        private const val FIND_VIDEO_MS = 400L
        private const val LEAVE_FULLSCREEN_MS = 2_000L
        private const val LEAVE_FULLSCREEN_POLL_MS = 50L
        /** The height of YouTube's tabs at the bottom. */
        private const val USUAL_TABS_DP = 57f

        private const val KEEP_PAGE_PAUSED_MS = 15_000L
        private val VIDEO_ID_IN_URL = Regex("(?:/watch\\?(?:.*&)?v=|/shorts/)([\\w-]{11})")

        /** Between asking the page whether it's ready. */
        private const val ROTATION_POLL_MS = 60L
        /** What a touch gets to bring about fullscreen, before the next one. */
        private const val ROTATION_TAP_MS = 400L
        private const val ROTATION_QUICK_TAPS = 3
        private const val ROTATION_SLOW_TAP_MS = 1_200L
        private const val TURNED_BACK_MS = 1_500L
        private const val ROTATION_FALLBACK_MS = 2_000L
        private const val ROTATION_GIVE_UP_MS = 10_000L
        /** The most the page gets to lay itself out, before it's shown anyway. */
        private const val UNCOVER_MAX_MS = 300L
        private const val UNCOVER_POLL_MS = 16L

        /** Either way from lying on its side. */
        private const val SIDEWAYS_DEGREES = 30
        private const val NOT_SIDEWAYS_DEGREES = 40
        private const val HELD_MS = 200L
        private const val UPRIGHT_DEGREES = 40
        private const val FOLLOW_MS = 150L
        private const val FOLLOW_UPRIGHT_MS = 80L
        private const val FIRST_REPORT_MS = 1_000L

        // Hosts (and their subdomains) that stay inside the WebView — the
        // app's own navigation (youtube.com itself) and Google's sign-in flow
        // (accounts.google.com etc., matched via the broader google.com
        // suffix so consent/verification redirects during login don't kick
        // the user out to a browser mid-flow). Anything else tapped inside
        // the page — a link in a video description, a community post, a
        // comment — opens in the user's own browser instead.
        private val INTERNAL_LINK_HOST_SUFFIXES = setOf(
            "youtube.com",
            "youtu.be",
            "google.com"
        )
    }

    /**
     * PlaybackService's only job is to keep this process alive (and so the
     * WebView's audio playing) once the app is backgrounded or the screen locks;
     * see its own doc comment for why a foreground service is what that takes.
     *
     * It also marks how long the page is allowed to go on playing unseen
     * (holdPageVisible).
     *
     * Called on every change the page reports, so while the service is already
     * running this mostly just refreshes its notification.
     *
     * Stopping is delayed because a pause may be temporary, and much longer in
     * the background: the notification is the only way to press play again from
     * there, and once the service is gone Android won't let it start until the
     * app is back on screen. (Unhandled, that refusal is a crash — the likely
     * reason the app was gone after a phone call that had paused a video.)
     */
    private fun updatePlaybackService(info: PlaybackInfo) {
        val running = info.playing && info.audible
        if (!running && !playbackServiceRunning) return

        // With nothing left to describe (the user left the video's page), keep
        // showing what was last playing.
        val described = if (info.videoId.isEmpty()) PlaybackControl.info else info
        val shown = showInNotification(described.copy(playing = running))
        if (!shown && running) return

        if (running) {
            playbackServiceRunning = true
            pausedAt = null
            handler.removeCallbacks(stopServiceRunnable)
            holdPageVisible(true)
        } else if (pausedAt == null) {
            pausedAt = SystemClock.elapsedRealtime()
            handler.postDelayed(stopServiceRunnable, STOP_SERVICE_DELAY_MS)
        }
    }

    private fun showInNotification(info: PlaybackInfo): Boolean {
        PlaybackControl.info = info
        val intent = Intent(this, PlaybackService::class.java)
        return try {
            if (playbackServiceRunning) startService(intent) else ContextCompat.startForegroundService(this, intent)
            true
        } catch (e: IllegalStateException) {
            // Not allowed from the background (Android 12+).
            DebugLog.add("MyTube[service] refused: $e")
            false
        }
    }

    /** When playback stopped, if it has; later reports about a paused video don't move it. */
    private var pausedAt: Long? = null

    private val stopServiceRunnable = object : Runnable {
        override fun run() {
            val onScreen = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            val pausedFor = SystemClock.elapsedRealtime() - (pausedAt ?: return)
            if (onScreen || pausedFor >= STOP_SERVICE_DELAY_BACKGROUND_MS) {
                stopPlaybackService()
            } else {
                handler.postDelayed(this, STOP_SERVICE_DELAY_MS)
            }
        }
    }

    private fun stopPlaybackService() {
        playbackServiceRunning = false
        pausedAt = null
        holdPageVisible(false)
        stopService(Intent(this, PlaybackService::class.java))
    }

    private fun holdPageVisible(hold: Boolean) {
        webView.visibilityGate.holdVisible = hold
        fullscreenContainer?.visibilityGate?.holdVisible = hold
    }

    /**
     * Android 13+ requires this permission to actually display a foreground
     * service's notification — without it the service still runs (so audio still
     * keeps playing), it's just invisible. Asked once, up front, like most media
     * apps do; declining doesn't block anything else in the app.
     */
    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    override fun onPause() {
        super.onPause()
        stopFollowingPhone()
    }

    override fun onResume() {
        super.onResume()
        followPhone()
        adBlockEnabled = Prefs(this).blockAds
        // Picks up a filter toggle change made in Settings without a full reload.
        for (page in listOfNotNull(webView, browsePage?.webView)) {
            page.evaluateJavascript("window.__mytubeApplyFilter && window.__mytubeApplyFilter();", null)
        }
        // A TV may have been added or removed there.
        updateCastState()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        webView.saveState(outState)
    }

    /**
     * The manifest declares configChanges for orientation, so rotating doesn't
     * recreate the Activity — this is the hook that fires instead. Turning the
     * phone sideways on a watch page enters YouTube's real fullscreen; turning
     * it back leaves it.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (newConfig.orientation == lastOrientation) return
        lastOrientation = newConfig.orientation

        nudgePageRelayout()
        handler.removeCallbacks(rotationFullscreenRunnable)
        if (browsing) {
            findVideoForMini()
            return
        }
        if (customView != null) {
            if (!isLandscape() && fullscreenFollowsRotation) {
                DebugLog.add("MyTube[rotate] turned upright by Android")
                leaveFullscreenIfActive()
            }
            return
        }
        if (isLandscape()) {
            onTurnedSideways()
        } else {
            uncoverWhen("!document.fullscreenElement && innerWidth < innerHeight")
            setAutoLandscape(false)
        }
    }

    private fun onTurnedSideways() {
        rotatedAt = SystemClock.uptimeMillis()
        rotationTaps = 0
        rotationSkipped = false
        DebugLog.add("MyTube[rotate] sideways on ${if (isOnVideoPage()) "a video" else "another page"}")
        if (channelPage != null) return
        if (isOnVideoPage() && lastVideoIsPortrait != true) showRotationCover()
        // Without waiting for the page to be laid out sideways: that would only be
        // seen as a longer black screen, with the video going on behind it.
        attemptFullscreenAfterRotation()
    }

    /** Opened with the phone already sideways, so there's no turn to put it in fullscreen. */
    private fun onVideoOpenedSideways() {
        val video = if (isOnVideoPage()) videoIdOnPage() else null
        if (video == videoLastSeen) return
        videoLastSeen = video
        if (video == null || browsing || customView != null || !isLandscape()) return
        // What's known is about the video before it.
        lastVideoIsPortrait = null
        handler.removeCallbacks(rotationFullscreenRunnable)
        onTurnedSideways()
    }

    private fun isLandscape() =
        resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    /**
     * Polls the page until it's ready, then sends it the touch it needs to enter
     * fullscreen — see __mytubeArmFullscreen in FeedScript.kt for why a touch.
     * Keeps polling for a while because the page needs a moment to lay itself out
     * sideways and a video that's still loading has no dimensions yet.
     */
    private fun attemptFullscreenAfterRotation() {
        if (customView != null || channelPage != null || browsing || !isLandscape()) return
        val elapsed = SystemClock.uptimeMillis() - rotatedAt
        // A page that's still loading has the button before the button does anything, so
        // it goes on trying, with the page in sight.
        val slowly = rotationTaps >= ROTATION_QUICK_TAPS
        if (!rotationSkipped && (slowly || elapsed >= ROTATION_FALLBACK_MS)) {
            setAutoLandscape(true)
            hideRotationCover()
        }

        webView.evaluateJavascript(
            "window.__mytubeArmFullscreen ? window.__mytubeArmFullscreen() : 'skip'"
        ) { result ->
            if (customView != null || browsing || !isLandscape()) return@evaluateJavascript
            val state = result.trim('"')
            if (state != "wait" && !(state == "skip" && rotationSkipped)) DebugLog.add("MyTube[rotate] after=${elapsed}ms taps=$rotationTaps state=$state")
            // It may be about the video before, or the page before: not the last word.
            rotationSkipped = state == "skip"
            if (rotationSkipped) hideRotationCover()
            if (state == "armed") {
                lastVideoIsPortrait = false
                rotationTaps++
                rotationTouchAt = SystemClock.uptimeMillis()
                sendTouchToPage()
            }
            if (elapsed < ROTATION_GIVE_UP_MS) {
                val pause = when {
                    slowly -> ROTATION_SLOW_TAP_MS
                    rotationSkipped -> ROTATION_TAP_MS
                    state == "armed" -> ROTATION_TAP_MS
                    elapsed < ROTATION_FALLBACK_MS -> ROTATION_POLL_MS
                    else -> ROTATION_TAP_MS
                }
                handler.postDelayed(rotationFullscreenRunnable, pause)
            }
        }
    }

    /**
     * Sideways, YouTube first lays the page out with a column next to the video,
     * which would flash by on the way to fullscreen. In place before the first
     * sideways frame, so what's seen is black and then the video.
     */
    private fun showRotationCover() {
        hideRotationCover()
        val cover = View(this).apply {
            setBackgroundColor(Color.BLACK)
            // A touch meant for the video mustn't land on the page underneath.
            isClickable = true
        }
        (window.decorView as FrameLayout).addView(
            cover,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        rotationCover = cover
        coveredAt = SystemClock.uptimeMillis()
        // Whatever happens to the page, it doesn't stay black.
        handler.postDelayed(removeRotationCover, ROTATION_FALLBACK_MS + ROTATION_TAP_MS)
    }

    /** Shows the page as soon as [ready], a script, says it's in its new shape. */
    private fun uncoverWhen(ready: String) {
        val cover = rotationCover ?: return
        handler.removeCallbacks(removeRotationCover)
        handler.postDelayed(removeRotationCover, UNCOVER_MAX_MS)
        fun ask() {
            if (rotationCover !== cover) return
            webView.evaluateJavascript(ready) { result ->
                if (rotationCover !== cover) return@evaluateJavascript
                if (result == "true") {
                    // Laid out, and drawn a frame later.
                    handler.removeCallbacks(removeRotationCover)
                    handler.postDelayed(removeRotationCover, UNCOVER_POLL_MS)
                } else {
                    handler.postDelayed(::ask, UNCOVER_POLL_MS)
                }
            }
        }
        ask()
    }

    private fun hideRotationCover() {
        handler.removeCallbacks(removeRotationCover)
        rotationCover?.let {
            (window.decorView as FrameLayout).removeView(it)
            DebugLog.add("MyTube[rotate] black for ${SystemClock.uptimeMillis() - coveredAt}ms")
        }
        rotationCover = null
    }

    /** A real touch, as opposed to a script click(): it carries user activation. */
    private fun sendTouchToPage() {
        val x = webView.width / 2f
        val y = webView.height / 2f
        val upTime = SystemClock.uptimeMillis()
        val downTime = upTime - 40
        for ((action, time) in listOf(MotionEvent.ACTION_DOWN to downTime, MotionEvent.ACTION_UP to upTime)) {
            val event = MotionEvent.obtain(downTime, time, action, x, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            webView.dispatchTouchEvent(event)
            event.recycle()
        }
    }

    /**
     * What's left if real fullscreen doesn't engage after a rotation: no system
     * bars and no YouTube header, but the player keeps its inline size.
     */
    private fun setAutoLandscape(active: Boolean) {
        if (active == autoLandscapeActive) return
        autoLandscapeActive = active
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (active) hide(WindowInsetsCompat.Type.systemBars()) else show(WindowInsetsCompat.Type.systemBars())
        }
        setAutoLandscapeStyling(active)
    }

    /**
     * After a rotation the Shorts player can keep its old size (video pinned to
     * the top with a black gap below, reported by the user). Dispatching a
     * window 'resize' makes YouTube re-measure; done twice because the WebView
     * itself finishes resizing a moment after this callback.
     */
    private fun nudgePageRelayout() {
        val js = "window.dispatchEvent(new Event('resize'));"
        handler.postDelayed({ webView.evaluateJavascript(js, null) }, 300)
        handler.postDelayed({ webView.evaluateJavascript(js, null) }, 900)
    }

    /**
     * Hides YouTube's own page header (logo/search/menu) while auto-landscape
     * is active — the system-bars hide above doesn't touch the page itself,
     * so without this the header stays put and the video doesn't actually
     * get the extra vertical space. Selector confirmed from a captured
     * watch-page .mht: ytm-mobile-topbar-renderer#header-bar plus its
     * background layer.
     */
    private fun setAutoLandscapeStyling(active: Boolean) {
        webView.evaluateJavascript(
            "window.__mytubeSetAutoLandscapeActive && window.__mytubeSetAutoLandscapeActive($active);",
            null
        )
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK) {
            // Back out of fullscreen first, rather than out of the app.
            if (leaveFullscreenIfActive()) return true
            channelPage?.let {
                if (!it.goBack()) closeChannel()
                return true
            }
            if (isOnYouTubeSettings() && returnToAppSettings()) return true
            if (shortPanelOpen) {
                webView.evaluateJavascript("!!window.__mytubeBack && window.__mytubeBack()") { closed ->
                    if (closed != "true") {
                        shortPanelOpen = false
                        onKeyDown(keyCode, event)
                    }
                }
                return true
            }
            if (browsing) {
                val page = currentPage()
                if (page.canGoBack()) {
                    page.goBack()
                    return true
                }
                if (inMini && returnsToVideo) {
                    openPlayerPage()
                    return true
                }
                // Out of the app, but not with the video.
                if (inMini) return moveTaskToBack(true)
                return super.onKeyDown(keyCode, event)
            }
            if (canMinimize()) {
                // To where it was opened from, and without it: the bar is for when it's
                // asked for, by pulling the video down or with its arrow.
                webView.evaluateJavascript("!!window.__mytubeBack && window.__mytubeBack()") { closed ->
                    if (closed != "true" && !backToOtherApp() && !goBackFromPlayer()) finish()
                }
                return true
            }
            if (backToOtherApp() || goBackFromPlayer()) return true
        }
        return super.onKeyDown(keyCode, event)
    }

    /** False if there's nothing before what the player's page shows now. */
    private fun goBackFromPlayer(): Boolean {
        if (browsePage != null && webView.copyBackForwardList().currentIndex <= historyBeforeBrowsing) {
            pageUnderChannel?.let { browsePage?.webView?.loadUrl(it) }
            pageUnderChannel = null
            closeVideo()
            return true
        }
        if (!webView.canGoBack()) return false
        webView.goBack()
        return true
    }

    override fun onDestroy() {
        // Stop immediately here rather than going through the debounced
        // updatePlaybackService — the Activity is actually going
        // away, so there's no "might resume in a few seconds" case to
        // protect against, and a pending delayed stop would otherwise try to
        // touch a Service after this Activity (and its Handler's use of it)
        // is gone.
        handler.removeCallbacksAndMessages(null)
        tvCast.disconnect()
        stopPlaybackService()
        PlaybackControl.send = null
        channelPage?.close(animate = false)
        browsePage?.destroy()
        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.destroy()
        super.onDestroy()
    }
}
