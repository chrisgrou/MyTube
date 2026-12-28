package com.chrisgrou.mytube

import android.view.View

/**
 * Chromium pauses a page's video the moment the window showing it is hidden —
 * screen locked, another app opened — whatever the page itself believes (so
 * pinning document.hidden in FeedScript.kt can't prevent it). While
 * [holdVisible] is on, the views hosting the page aren't told their window went
 * away, so the audio keeps playing.
 */
class WindowVisibilityGate(private val dispatch: (Int) -> Unit) {

    private var withheld: Int? = null

    /** Turning this off while the window is hidden delivers the news it held back. */
    var holdVisible = false
        set(value) {
            field = value
            if (!value) withheld?.let {
                withheld = null
                dispatch(it)
            }
        }

    fun onWindowVisibility(visibility: Int) {
        if (holdVisible && visibility != View.VISIBLE) {
            withheld = visibility
        } else {
            withheld = null
            dispatch(visibility)
        }
    }
}
