package com.chrisgrou.mytube

/**
 * The one thing PlaybackService needs from MainActivity but can't reach
 * directly: a way to actually toggle play/pause on the page when the user
 * taps the media notification or a lock-screen/bluetooth media button.
 * MainActivity sets toggleHandler to a closure that runs the right JS on the
 * WebView, and clears it in onDestroy; the service just invokes whatever is
 * currently set, a no-op if the Activity isn't around.
 */
object PlaybackControl {
    var toggleHandler: (() -> Unit)? = null
}
