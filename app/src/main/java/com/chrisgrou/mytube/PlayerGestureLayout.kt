package com.chrisgrou.mytube

import android.content.Context
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs

/**
 * Hosts the fullscreen video view and adds the usual player swipe gestures: up
 * and down on the left half for brightness, on the right half for volume, and
 * sideways to move through the video.
 *
 * Only clear drags are intercepted, so everything else (taps, a press held for
 * double speed, pinches, YouTube's own progress bar) still reaches the player
 * underneath untouched.
 */
class PlayerGestureLayout(context: Context) : FrameLayout(context) {

    enum class Drag { BRIGHTNESS, VOLUME, SEEK }

    interface Listener {
        fun canSeek(): Boolean

        /**
         * [fraction] is how much of the screen's height (upwards) or width (to the
         * right) the finger has covered since the drag began.
         */
        fun onDrag(drag: Drag, fraction: Float)

        /** [cancelled] when the system took over, e.g. for its back gesture. */
        fun onDragEnd(drag: Drag, cancelled: Boolean)
    }

    var listener: Listener? = null

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    /** Where the drag was recognized: starting from there, nothing jumps. */
    private var startX = 0f
    private var startY = 0f
    private var drag: Drag? = null
    private var isPlayers = false

    /** In fullscreen the page is hosted here, not in the WebView, so this needs one too. */
    val visibilityGate = WindowVisibilityGate { super.dispatchWindowVisibilityChanged(it) }

    override fun dispatchWindowVisibilityChanged(visibility: Int) {
        visibilityGate.onWindowVisibility(visibility)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                drag = null
                isPlayers = false
            }
            MotionEvent.ACTION_POINTER_DOWN -> isPlayers = true
            MotionEvent.ACTION_MOVE -> {
                if (isPlayers || drag != null) return false
                drag = recognize(ev) ?: return false
                startX = ev.x
                startY = ev.y
                return true
            }
        }
        return false
    }

    private fun recognize(ev: MotionEvent): Drag? {
        val dx = abs(ev.x - downX)
        val dy = abs(ev.y - downY)
        if (dy > touchSlop && dy > dx * CLEARLY) {
            return if (downX < width / 2f) Drag.BRIGHTNESS else Drag.VOLUME
        }
        if (dx > touchSlop && dx > dy * CLEARLY) {
            val held = ev.eventTime - ev.downTime > ViewConfiguration.getLongPressTimeout()
            val onProgressBar = downY > height * (1 - PROGRESS_BAR_AREA)
            if (!held && !onProgressBar && listener?.canSeek() == true) return Drag.SEEK
            isPlayers = true
        }
        return null
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        // Only ever consume events that are actually part of an active drag. If
        // this returned true unconditionally for ACTION_MOVE, any tap sequence
        // that ends up here (e.g. the video view not claiming ACTION_DOWN itself)
        // would get swallowed by this layout instead of reaching the player,
        // breaking gesture timing there — including double-tap-to-seek, which
        // needs two taps to land within the player's own double-tap window.
        val current = drag ?: return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val fraction = if (current == Drag.SEEK) (ev.x - startX) / width else (startY - ev.y) / height
                listener?.onDrag(current, fraction)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                drag = null
                listener?.onDragEnd(current, cancelled = ev.actionMasked == MotionEvent.ACTION_CANCEL)
            }
        }
        return true
    }

    private companion object {
        /** How much longer a drag has to be in its own direction than in the other. */
        const val CLEARLY = 1.5f

        /** The part of the height, at the bottom, where YouTube's progress bar is. */
        const val PROGRESS_BAR_AREA = 0.25f
    }
}
