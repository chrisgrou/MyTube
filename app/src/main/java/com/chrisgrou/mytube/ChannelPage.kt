package com.chrisgrou.mytube

import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout

/**
 * The channel of someone who commented, in a page of its own over the one with the
 * comments. That one stays as it is underneath, so going back is exactly where the
 * user was, which YouTube's own back can't do: it builds the page again, without the
 * comments open.
 *
 * Only for channels: whatever else is pressed in it (a video, the bottom bar) goes to
 * the page underneath, which is the one with a player, through [onLeave].
 */
class ChannelPage(
    private val container: FrameLayout,
    /** Just above this one, so below the progress bar. */
    above: View,
    background: Int,
    bridge: WebAppInterface,
    private val isAdBlockEnabled: () -> Boolean,
    private val onProgress: (Int) -> Unit,
    private val openOutside: (url: String) -> Boolean,
    private val onLeave: (url: String) -> Unit,
) {

    val webView = WebView(container.context)
    private var closed = false

    init {
        webView.setBackgroundColor(background)
        webView.setUpForYouTube(bridge)
        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                if (isAdBlockEnabled() && AdBlocker.shouldBlock(request.url.toString())) {
                    AdBlocker.blockedResponse()
                } else {
                    null
                }

            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean = when {
                openOutside(url) -> true
                belongsHere(url) -> false
                else -> {
                    leave(url)
                    true
                }
            }

            override fun onPageFinished(view: WebView, url: String?) {
                view.evaluateJavascript(FeedScript.SCRIPT, null)
            }

            // The page's own navigation, which doesn't load anything.
            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                if (url != null && !belongsHere(url)) leave(url)
            }
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                if (!closed) onProgress(newProgress)
            }
        }
        val size = ViewGroup.LayoutParams.MATCH_PARENT
        container.addView(webView, container.indexOfChild(above) + 1, FrameLayout.LayoutParams(size, size))
    }

    fun open(url: String) {
        webView.translationX = container.width.toFloat()
        webView.animate().translationX(0f).setDuration(SLIDE_MS)
        webView.loadUrl(url)
        webView.requestFocus()
    }

    /** False if there's nothing to go back to in it, and it's to be closed. */
    fun goBack(): Boolean {
        if (!webView.canGoBack()) return false
        webView.goBack()
        return true
    }

    fun close(animate: Boolean) {
        if (closed) return
        closed = true
        onProgress(100)
        webView.stopLoading()
        if (!animate) return remove()
        webView.animate().translationX(container.width.toFloat()).setDuration(SLIDE_MS).withEndAction(::remove)
    }

    private fun remove() {
        if (webView.parent == null) return
        container.removeView(webView)
        webView.destroy()
    }

    private fun leave(url: String) {
        // Not from inside the WebView's own callback, as this ends with destroying it.
        if (!closed) webView.post { if (!closed) onLeave(url) }
    }

    companion object {
        private const val SLIDE_MS = 200L
        private val CHANNEL_PATH = Regex("/(@|channel/|c/|user/|post/).+")
        private val PAGE_HOSTS = setOf("youtube.com", "www.youtube.com", "m.youtube.com")

        fun isChannel(url: String): Boolean {
            val uri = Uri.parse(url)
            return uri.host in PAGE_HOSTS && CHANNEL_PATH.matches(uri.path.orEmpty())
        }

        /** Also what isn't one of YouTube's pages, such as its cookie notice. */
        fun belongsHere(url: String): Boolean = isChannel(url) || Uri.parse(url).host !in PAGE_HOSTS
    }
}
