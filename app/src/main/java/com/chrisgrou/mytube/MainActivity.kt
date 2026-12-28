package com.chrisgrou.mytube

import android.Manifest
import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.util.Log
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.util.Locale
import kotlin.math.roundToInt

private const val HOME_URL = "https://m.youtube.com/"
/** Path of YouTube's own Settings page (confirmed from a captured page snapshot). */
private const val SETTINGS_PAGE_PATH = "/select_site"
private const val DESKTOP_LIKE_MOBILE_UA =
    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/126.0.0.0 Mobile Safari/537.36"

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var progressBar: ProgressBar
    private lateinit var swipeRefresh: SwipeRefreshLayout
    private var customView: View? = null
    private var customViewCallback: WebChromeClient.CustomViewCallback? = null
    private var fullscreenContainer: PlayerGestureLayout? = null
    private lateinit var buttonSettings: ImageButton

    /**
     * Stream volume is coarse (typically 0..15), so a small drag would round to
     * no change at all and feel stuck. Volume is accumulated as a float across a
     * gesture and only rounded when handed to AudioManager.
     */
    private var pendingVolume: Float? = null

    /**
     * Brightness used to read its running value back from window.attributes
     * each call instead of tracking it locally like pendingVolume — that
     * meant it trusted whatever the Window reported mid-gesture, right after
     * a rotation's own relayout, where attributes can be transiently stale.
     * Reported bug: the gesture only ever increased brightness, or on a
     * second drag reverted to the value it started from. Tracking it the
     * same way as pendingVolume (never reading the value back, always
     * trusting our own running total) sidesteps that regardless of the
     * precise cause.
     */
    private var pendingBrightness: Float? = null

    /**
     * Shape of the most recently played video, reported from the page. Decides
     * which way fullscreen rotates; null until a video reports its dimensions,
     * in which case landscape is assumed (the common case).
     */
    private var lastVideoIsPortrait: Boolean? = null

    /** Whether the fallback for a failed fullscreen-on-rotation is showing. */
    private var autoLandscapeActive = false

    /** Fullscreen entered with the phone already sideways: turning it back leaves it. */
    private var fullscreenFollowsRotation = false

    private var lastOrientation = Configuration.ORIENTATION_UNDEFINED
    private var rotationAttempts = 0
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

    @SuppressLint("SetJavaScriptEnabled")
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
            startActivity(Intent(this, SettingsActivity::class.java))
        }

        swipeRefresh.setColorSchemeResources(R.color.youtube_red)
        swipeRefresh.setOnRefreshListener { webView.reload() }

        requestNotificationPermissionIfNeeded()

        // Edge-to-edge draws the WebView behind the status/navigation bars for a
        // borderless look, but without this the page's own top content renders
        // underneath the status bar and becomes unreachable. Padding the WebView
        // itself doesn't work — WebView doesn't honor its own padding for laying
        // out rendered page content — so pad the parent container instead, which
        // genuinely shrinks the WebView's bounds.
        ViewCompat.setOnApplyWindowInsetsListener(rootContainer) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }
        ViewCompat.requestApplyInsets(rootContainer)

        val settings: WebSettings = webView.settings
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.databaseEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        settings.userAgentString = DESKTOP_LIKE_MOBILE_UA
        settings.setSupportZoom(false)
        settings.builtInZoomControls = false
        settings.loadWithOverviewMode = true
        settings.useWideViewPort = true

        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(webView, true)

        webView.addJavascriptInterface(
            WebAppInterface(
                context = this,
                onSetPullToRefreshAllowed = { allowed -> swipeRefresh.isEnabled = allowed },
                onVideoPlayingChanged = { playing ->
                    keepScreenOn(playing)
                    setPlaybackServiceRunning(playing)
                },
                onVideoAspectChanged = { isPortrait -> lastVideoIsPortrait = isPortrait },
            ),
            "MyTubeNative"
        )

        // PlaybackService has no direct reference to the WebView — this is how
        // a tap on the media notification's play/pause button (or a lock-
        // screen/bluetooth media button) reaches the actual page.
        PlaybackControl.toggleHandler = {
            webView.evaluateJavascript(
                "window.__mytubeTogglePlayback && window.__mytubeTogglePlayback();",
                null
            )
        }

        // The primary injection path: runs before any of the page's own scripts,
        // for every navigation including SPA soft-navigations — far more reliable
        // than waiting for onPageFinished and calling evaluateJavascript reactively
        // (which onPageFinished below still does too, as a fallback for older
        // WebView versions where this feature isn't supported).
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            WebViewCompat.addDocumentStartJavaScript(webView, FeedScript.SCRIPT, setOf("*"))
        }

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

            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean {
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    val host = Uri.parse(url).host?.lowercase(Locale.ROOT) ?: ""
                    val isInternal = INTERNAL_LINK_HOST_SUFFIXES.any { host == it || host.endsWith(".$it") }
                    if (isInternal) return false
                    // An external link tapped inside the page (a video description,
                    // a community post, a comment, ...) — open it in the user's own
                    // browser instead of loading it inside this WebView.
                    return try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                        true
                    } catch (e: ActivityNotFoundException) {
                        false
                    }
                }
                return try {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    true
                } catch (e: ActivityNotFoundException) {
                    true
                }
            }

            override fun onPageFinished(view: WebView, url: String?) {
                super.onPageFinished(view, url)
                view.evaluateJavascript(FeedScript.SCRIPT, null)
                swipeRefresh.isRefreshing = false
                swipeRefresh.isEnabled = true
                updateSettingsButtonVisibility(url)
            }

            // YouTube navigates to its own Settings page (and elsewhere) mostly via
            // pushState rather than a full page load, so onPageFinished alone
            // misses it — this fires on both kinds of navigation.
            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                updateSettingsButtonVisibility(url)
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                progressBar.progress = newProgress
                progressBar.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
            }

            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (customView != null) {
                    callback.onCustomViewHidden()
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
            webView.loadUrl(youTubeUrlFrom(intent) ?: HOME_URL)
        }
    }

    /**
     * Handles a YouTube link tapped in another app while MyTube is already
     * running (launchMode singleTask reuses this instance instead of creating a
     * second one, delivering the new link here rather than to a fresh onCreate).
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        youTubeUrlFrom(intent)?.let { webView.loadUrl(it) }
    }

    /** The tapped URL, for a VIEW intent that opened the app via the link intent-filter. */
    private fun youTubeUrlFrom(intent: Intent?): String? {
        if (intent?.action != Intent.ACTION_VIEW) return null
        val uri = intent.data ?: return null
        return if (uri.scheme == "http" || uri.scheme == "https") uri.toString() else null
    }

    /**
     * Only shown on YouTube's own Settings page — elsewhere it would just be
     * another floating button competing with the feed. Driven purely by the
     * WebView's current URL, so it doesn't depend on anything about the page's
     * DOM (unlike three earlier, all failed, attempts to inject a row into that
     * page — see FeedScript.kt's git history).
     */
    private fun updateSettingsButtonVisibility(url: String?) {
        val path = url?.let { Uri.parse(it).path }
        buttonSettings.visibility =
            if (path == SETTINGS_PAGE_PATH) View.VISIBLE else View.GONE
    }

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
    private fun enterFullscreen(playerView: View) {
        val container = PlayerGestureLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            addView(
                playerView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        }

        val indicator = TextView(this).apply {
            setBackgroundColor(0xCC000000.toInt())
            setTextColor(Color.WHITE)
            textSize = 16f
            setPadding(48, 28, 48, 28)
            visibility = View.GONE
        }
        container.addView(
            indicator,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
        )

        container.onVerticalDrag = { onLeftHalf, delta ->
            handleFullscreenDrag(onLeftHalf, delta, container.height, indicator)
        }
        container.onDragEnd = {
            pendingVolume = null
            pendingBrightness = null
            indicator.visibility = View.GONE
        }

        fullscreenContainer = container

        (window.decorView as FrameLayout).addView(
            container,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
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
        pendingVolume = null
        pendingBrightness = null
        webView.visibility = View.VISIBLE

        WindowInsetsControllerCompat(window, window.decorView)
            .show(WindowInsetsCompat.Type.systemBars())
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED

        // Hand brightness back to the system rather than pinning whatever the
        // user swiped to during that one video.
        window.attributes = window.attributes.apply {
            screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
    }

    private fun handleFullscreenDrag(
        onLeftHalf: Boolean,
        deltaPixels: Float,
        containerHeight: Int,
        indicator: TextView,
    ) {
        if (containerHeight <= 0) return
        // Dragging across ~70% of the screen covers the full range; up increases.
        val fraction = -deltaPixels / (containerHeight * 0.7f)

        if (onLeftHalf) {
            val current = pendingBrightness ?: run {
                val attributes = window.attributes
                if (attributes.screenBrightness >= 0f) attributes.screenBrightness else systemBrightness()
            }
            val next = (current + fraction).coerceIn(0.01f, 1f)
            pendingBrightness = next
            window.attributes = window.attributes.apply { screenBrightness = next }
            showIndicator(indicator, getString(R.string.brightness_indicator, (next * 100).roundToInt()))
        } else {
            val audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
            val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val current = pendingVolume
                ?: audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat()
            val next = (current + fraction * max).coerceIn(0f, max.toFloat())
            pendingVolume = next
            // Flag 0: no system volume UI, we show our own indicator instead.
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, next.roundToInt(), 0)
            showIndicator(indicator, getString(R.string.volume_indicator, (next / max * 100).roundToInt()))
        }
    }

    private fun showIndicator(indicator: TextView, text: String) {
        indicator.text = text
        indicator.visibility = View.VISIBLE
    }

    /** The device's current brightness (0..1), used as the starting point for a drag. */
    private fun systemBrightness(): Float = try {
        Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f
    } catch (e: Settings.SettingNotFoundException) {
        0.5f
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

        private const val ROTATION_RETRY_MS = 400L
        private const val ROTATION_MAX_ATTEMPTS = 25
        private const val ROTATION_MAX_TAPS = 3
        private const val ROTATION_FALLBACK_ATTEMPT = 5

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
     * onVideoPlayingChanged(true) fires on every 'playing' event, not just the
     * first one for a given video (resume after pause, recovering from
     * buffering, a quality change reapplying...) — when the service is
     * already running, each of those is just a state refresh (plain
     * startService, not startForegroundService) so the notification/media
     * session reflect "playing" correctly, not a fresh start. Only the very
     * first start uses startForegroundService, which used to matter a lot
     * more: PlaybackService used to request its own audio focus on every
     * onStartCommand, and that repeated re-acquisition was stealing focus
     * back from the WebView's own already-playing video, auto-pausing it
     * within milliseconds. That's moot now — the service doesn't touch audio
     * focus at all anymore — but the distinction (fresh start vs. state
     * refresh) stays useful for the notification/media session's sake.
     *
     * Stopping is debounced by STOP_SERVICE_DELAY_MS: a real pause (the user
     * tapping pause, the video ending) shouldn't keep the foreground service
     * alive forever, but a *transient* interruption — a phone call is the
     * reported case — pauses the video too, and that's exactly the moment
     * the app is backgrounded and most exposed to the OS killing it for
     * memory if nothing is holding foreground status. Giving pause a brief
     * grace period before actually stopping the service means a call ending
     * a few seconds later finds the process (and so the WebView, and so the
     * video) still alive, rather than needing a full relaunch.
     */
    private val stopServiceRunnable = Runnable {
        playbackServiceRunning = false
        stopService(Intent(this, PlaybackService::class.java))
    }

    private fun setPlaybackServiceRunning(running: Boolean) {
        if (running) {
            handler.removeCallbacks(stopServiceRunnable)
            val intent = Intent(this, PlaybackService::class.java).putExtra(PlaybackService.EXTRA_PLAYING, true)
            if (playbackServiceRunning) {
                // Already running — this is a resume/retrigger, not a fresh
                // start. A plain startService (not startForegroundService) is
                // enough: it still reaches onStartCommand to refresh the
                // notification/media session to "playing", without the
                // first-call ceremony.
                startService(intent)
                return
            }
            playbackServiceRunning = true
            ContextCompat.startForegroundService(this, intent)
        } else {
            if (!playbackServiceRunning) return
            // Reflect "paused" on the notification/lock screen right away,
            // even though the service itself keeps running a bit longer (see
            // stopServiceRunnable's doc comment below) in case this is just a
            // brief interruption.
            startService(Intent(this, PlaybackService::class.java).putExtra(PlaybackService.EXTRA_PLAYING, false))
            handler.removeCallbacks(stopServiceRunnable)
            handler.postDelayed(stopServiceRunnable, STOP_SERVICE_DELAY_MS)
        }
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

    override fun onResume() {
        super.onResume()
        adBlockEnabled = Prefs(this).blockAds
        // Picks up a filter toggle change made in Settings without a full reload.
        webView.evaluateJavascript(
            "window.__mytubeApplyFilter && window.__mytubeApplyFilter();",
            null
        )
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
        if (customView != null) {
            if (!isLandscape() && fullscreenFollowsRotation) leaveFullscreenIfActive()
            return
        }
        if (isLandscape()) {
            rotationAttempts = 0
            rotationTaps = 0
            handler.postDelayed(rotationFullscreenRunnable, ROTATION_RETRY_MS)
        } else {
            setAutoLandscape(false)
        }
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
        if (customView != null || !isLandscape()) return
        rotationAttempts++
        val outOfTaps = rotationTaps == ROTATION_MAX_TAPS
        if (outOfTaps || rotationAttempts == ROTATION_FALLBACK_ATTEMPT) setAutoLandscape(true)
        if (outOfTaps) return

        webView.evaluateJavascript(
            "window.__mytubeArmFullscreen ? window.__mytubeArmFullscreen() : 'skip'"
        ) { result ->
            if (customView != null || !isLandscape()) return@evaluateJavascript
            val state = result.trim('"')
            DebugLog.add("MyTube[rotate] attempt=$rotationAttempts taps=$rotationTaps state=$state")
            if (state == "skip") return@evaluateJavascript
            if (state == "armed") {
                lastVideoIsPortrait = false
                rotationTaps++
                sendTouchToPage()
            }
            if (rotationAttempts < ROTATION_MAX_ATTEMPTS) {
                handler.postDelayed(rotationFullscreenRunnable, ROTATION_RETRY_MS)
            }
        }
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
            if (webView.canGoBack()) {
                webView.goBack()
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onDestroy() {
        // Stop immediately here rather than going through the debounced
        // setPlaybackServiceRunning(false) — the Activity is actually going
        // away, so there's no "might resume in a few seconds" case to
        // protect against, and a pending delayed stop would otherwise try to
        // touch a Service after this Activity (and its Handler's use of it)
        // is gone.
        handler.removeCallbacksAndMessages(null)
        stopServiceRunnable.run()
        PlaybackControl.toggleHandler = null
        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.destroy()
        super.onDestroy()
    }
}
