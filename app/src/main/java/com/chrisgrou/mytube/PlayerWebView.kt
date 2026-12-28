package com.chrisgrou.mytube

import android.content.Context
import android.util.AttributeSet
import android.webkit.WebView

/** The app's WebView, able to keep playing in the background: see [WindowVisibilityGate]. */
class PlayerWebView(context: Context, attrs: AttributeSet?) : WebView(context, attrs) {

    val visibilityGate = WindowVisibilityGate { super.dispatchWindowVisibilityChanged(it) }

    override fun dispatchWindowVisibilityChanged(visibility: Int) {
        visibilityGate.onWindowVisibility(visibility)
    }
}
