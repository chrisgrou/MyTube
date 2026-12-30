package com.chrisgrou.mytube

import android.net.Uri
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout

/**
 * YouTube without a player, behind the page that has one, for looking around while a
 * video goes on in the mini player. It stays when that page is opened in full again, so
 * the user comes back to the same place in the same list.
 *
 * A video pressed in it goes to the page with the player, through [onVideo].
 */
class BrowsePage(
    container: FrameLayout,
    background: Int,
    bridge: (SwipeRefreshLayout) -> WebAppInterface,
    private val isAdBlockEnabled: () -> Boolean,
    private val onProgress: (Int) -> Unit,
    private val openOutside: (url: String) -> Boolean,
    private val onUrlChanged: () -> Unit,
    private val onVideo: (url: String) -> Unit,
) {

    private val swipeRefresh = SwipeRefreshLayout(container.context)
    val webView = WebView(container.context)

    init {
        webView.setBackgroundColor(background)
        webView.setUpForYouTube(bridge(swipeRefresh))
        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                if (isAdBlockEnabled() && AdBlocker.shouldBlock(request.url.toString())) {
                    AdBlocker.blockedResponse()
                } else {
                    null
                }

            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean = when {
                openOutside(url) -> true
                isVideo(url) -> {
                    view.post { onVideo(url) }
                    true
                }
                else -> false
            }

            override fun onPageFinished(view: WebView, url: String?) {
                view.evaluateJavascript(FeedScript.SCRIPT, null)
                swipeRefresh.isRefreshing = false
                swipeRefresh.isEnabled = true
                onUrlChanged()
            }

            // Most videos are caught when pressed (FeedScript.kt). This is for the ways to
            // open one that aren't links, such as the Shorts tab.
            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                onUrlChanged()
                if (url == null || !isVideo(url)) return
                view.post {
                    if (view.canGoBack()) view.goBack()
                    onVideo(url)
                }
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) = onProgress(newProgress)
        }
        swipeRefresh.setColorSchemeResources(R.color.youtube_red)
        swipeRefresh.setOnRefreshListener { webView.reload() }
        val size = ViewGroup.LayoutParams.MATCH_PARENT
        swipeRefresh.addView(webView, ViewGroup.LayoutParams(size, size))
        container.addView(swipeRefresh, FrameLayout.LayoutParams(size, size))
    }

    fun destroy() {
        (swipeRefresh.parent as? ViewGroup)?.removeView(swipeRefresh)
        swipeRefresh.removeView(webView)
        webView.destroy()
    }

    companion object {
        /** Whether it's a page with a player. */
        fun isVideo(url: String): Boolean {
            val path = Uri.parse(url).path.orEmpty()
            return path == "/watch" || path.startsWith("/shorts/")
        }
    }
}
