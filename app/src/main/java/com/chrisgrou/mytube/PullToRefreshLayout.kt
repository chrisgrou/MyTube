package com.chrisgrou.mytube

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import kotlin.math.abs
import kotlin.math.max

/**
 * Pull to refresh for movements that are clearly down. The original only looks at how far
 * down the finger has got, so it also takes swipes along a row of videos that slant a little.
 */
class PullToRefreshLayout(context: Context, attrs: AttributeSet? = null) : SwipeRefreshLayout(context, attrs) {

    /** Asked as a finger comes down. The page can also disable this view, but not always in time. */
    var isAllowed: () -> Boolean = { true }

    private val decideAfter = ViewConfiguration.get(context).scaledTouchSlop * 2
    private var downX = 0f
    private var downY = 0f
    /** Null until the finger has moved enough to tell. */
    private var isPull: Boolean? = null

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean =
        isForUs(ev) && super.onInterceptTouchEvent(ev)

    // Without being asked to intercept first, if what's inside didn't want the touch.
    override fun onTouchEvent(ev: MotionEvent): Boolean =
        !isForUs(ev) || super.onTouchEvent(ev)

    private fun isForUs(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                isPull = if (isAllowed()) null else false
            }
            MotionEvent.ACTION_MOVE -> {
                val right = abs(ev.x - downX)
                val down = ev.y - downY
                if (isPull == null && max(right, abs(down)) > decideAfter) isPull = down > right * CLEARLY
                return isPull == true
            }
        }
        return true
    }

    private companion object {
        /** How much longer down than sideways. */
        const val CLEARLY = 2f
    }
}
