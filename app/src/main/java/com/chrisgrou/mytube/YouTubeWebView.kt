package com.chrisgrou.mytube

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

private const val DESKTOP_LIKE_MOBILE_UA =
    "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) " +
        "Chrome/126.0.0.0 Mobile Safari/537.36"

/** What every WebView of the app that shows YouTube needs, whatever it's for. */
@SuppressLint("SetJavaScriptEnabled")
fun WebView.setUpForYouTube(bridge: WebAppInterface) {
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
    cookieManager.setAcceptThirdPartyCookies(this, true)

    addJavascriptInterface(bridge, "MyTubeNative")

    // Runs before any of the page's own scripts, on every load. WebViews too old for
    // it get the script in onPageFinished.
    if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
        WebViewCompat.addDocumentStartJavaScript(this, FeedScript.SCRIPT, setOf("*"))
    }
}
