package com.chrisgrou.mytube

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.ViewConfiguration
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.animation.doOnEnd
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import kotlin.math.abs
import kotlin.math.min

/** Holds the page with the player. In the mini player it's only looked at. */
class PlayerFrame(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {

    /** They go to what's behind it: the bar, and around it the page being browsed. */
    var ignoresTouches = false

    /**
     * Where the video can be pulled down by, in this view, or null. Decided here and not in
     * the page, which with a video on may answer only once the finger is far away.
     */
    var pullBox: RectF? = null
    /** False if it can't be pulled now. */
    var onPullStart: () -> Boolean = { false }
    /** How far down the finger has gone, in pixels, since then. */
    var onPull: (down: Float) -> Unit = {}
    /** [speed] in pixels per second, downwards. */
    var onPullEnd: (down: Float, speed: Float) -> Unit = { _, _ -> }

    /** Whether the finger came down on the video: then it isn't for pull to refresh. */
    var touchedVideo = false
        private set

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    /** The finger may still turn out to be pulling. */
    private var mayPull = false
    private var pulling = false
    private var downX = 0f
    private var downY = 0f
    private var pulledFrom = 0f
    private var speed: VelocityTracker? = null

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (ignoresTouches && !pulling) return false
        // On the screen, not in this view, which moves along with the finger.
        val y = event.rawY
        val onScreen = MotionEvent.obtain(event).apply { setLocation(event.rawX, event.rawY) }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchedVideo = pullBox?.contains(event.x, event.y) == true
                mayPull = touchedVideo
                pulling = false
                downX = event.rawX
                downY = y
                speed?.recycle()
                speed = VelocityTracker.obtain()
            }
            MotionEvent.ACTION_POINTER_DOWN -> mayPull = false
            MotionEvent.ACTION_MOVE -> if (mayPull && isPull(event)) {
                pulling = true
                pulledFrom = y
                cancelInPage(event)
            }
        }
        speed?.addMovement(onScreen)
        onScreen.recycle()
        if (!pulling) return super.dispatchTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_UP -> {
                pulling = false
                speed?.computeCurrentVelocity(1000)
                onPullEnd(y - pulledFrom, speed?.yVelocity ?: 0f)
            }
            // By the system: back to where it was.
            MotionEvent.ACTION_CANCEL -> {
                pulling = false
                onPullEnd(0f, 0f)
            }
            else -> onPull(y - pulledFrom)
        }
        return true
    }

    /** The first clear movement decides: only down, and not after a press held for double speed. */
    private fun isPull(event: MotionEvent): Boolean {
        val right = abs(event.rawX - downX)
        val down = event.rawY - downY
        if (right <= touchSlop && abs(down) <= touchSlop) return false
        mayPull = false
        val held = event.eventTime - event.downTime > ViewConfiguration.getLongPressTimeout()
        return down > right && !held && onPullStart()
    }

    private fun cancelInPage(event: MotionEvent) {
        val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
        super.dispatchTouchEvent(cancel)
        cancel.recycle()
    }
}

/**
 * The bar with what's playing, while the user looks around YouTube in a [BrowsePage].
 *
 * The page with the player isn't laid out again or moved to another view, either of which
 * would interrupt the video: the whole of it is drawn smaller, over the bar, and cut down
 * to the video. So as far as YouTube knows nothing has changed.
 */
class MiniPlayer(
    /** Under [frame], which draws the video on it. */
    private val bar: View,
    private val frame: PlayerFrame,
    control: (command: String) -> Unit,
    private val onOpen: () -> Unit,
    onQueue: () -> Unit,
    private val onClose: () -> Unit,
) {

    private val slot = bar.findViewById<View>(R.id.miniVideo)
    private val title = bar.findViewById<TextView>(R.id.miniTitle)
    private val channel = bar.findViewById<TextView>(R.id.miniChannel)
    private val playPause = bar.findViewById<ImageView>(R.id.miniPlayPause)
    private val next = bar.findViewById<ImageView>(R.id.miniNext)
    private val queue = bar.findViewById<TextView>(R.id.miniQueue)
    private val close = bar.findViewById<ImageView>(R.id.miniClose)
    private val progress = bar.findViewById<ProgressBar>(R.id.miniProgress)

    private var info = PlaybackInfo()
    /** Of the player in [frame], in pixels. */
    private var video = RectF()
    /** 0 in full, 1 in the bar. */
    private var minimized = 0f
    private var animator: ValueAnimator? = null
    private var bottom = 0
    private var covered = false

    private val updateProgress = object : Runnable {
        override fun run() {
            bar.removeCallbacks(this)
            if (!bar.isVisible) return
            progress.isVisible = info.durationMs > 0
            if (info.durationMs > 0) {
                progress.progress = (info.positionAt(SystemClock.elapsedRealtime()) * progress.max / info.durationMs).toInt()
            }
            if (info.playing) bar.postDelayed(this, PROGRESS_MS)
        }
    }

    init {
        bar.setOnClickListener { onOpen() }
        bar.setOnTouchListener(::onBarTouch)
        playPause.setOnClickListener { control(if (info.playing) PlaybackCommand.PAUSE else PlaybackCommand.PLAY) }
        next.setOnClickListener { control(PlaybackCommand.NEXT) }
        queue.setOnClickListener { onQueue() }
        close.setOnClickListener { onClose() }
        bar.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> place() }
        frame.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> place() }
    }

    fun show(info: PlaybackInfo, queued: Int) {
        this.info = info
        title.text = info.title
        channel.text = info.channel
        channel.isVisible = info.channel.isNotEmpty()
        playPause.setImageResource(if (info.playing) R.drawable.ic_pause else R.drawable.ic_play)
        playPause.contentDescription =
            bar.context.getString(if (info.playing) R.string.mini_pause else R.string.mini_play)
        next.isVisible = info.hasNext
        queue.isVisible = queued > 0
        queue.text = queued.toString()
        updateProgress.run()
    }

    fun setColors(background: Int, foreground: Int) {
        bar.setBackgroundColor(background)
        title.setTextColor(foreground)
        queue.setTextColor(foreground)
        val tint = ColorStateList.valueOf(foreground)
        for (icon in listOf(playPause, next, close)) icon.imageTintList = tint
        queue.compoundDrawableTintList = tint
    }

    /** [box] is where the player is: left, top, width and height, as parts of the page's width. */
    fun setVideo(box: List<Float>) {
        video = inFrame(box)
        place()
    }

    fun setPullBox(box: List<Float>?) {
        frame.pullBox = box?.let(::inFrame)
    }

    private fun inFrame(box: List<Float>): RectF {
        val (left, top, width, height) = box.map { it * frame.width }
        return RectF(left, top, left + width, top + height)
    }

    /** [above] is what's free under the bar, in pixels; [covered] when there's no place for it now. */
    fun setPlace(above: Int, covered: Boolean) {
        bottom = above
        this.covered = covered
        place()
    }

    private var barTouchedAt = 0f

    /** Up opens it and down closes it. */
    @SuppressLint("ClickableViewAccessibility")
    private fun onBarTouch(view: View, event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) barTouchedAt = event.rawY
        if (event.actionMasked != MotionEvent.ACTION_UP) return false
        val moved = (event.rawY - barTouchedAt) / view.resources.displayMetrics.density
        if (abs(moved) < SWIPE_DP) return false
        view.isPressed = false
        if (moved < 0) onOpen() else onClose()
        return true
    }

    /** The video goes along with a finger that has moved [down] this many pixels. */
    fun pull(down: Float) {
        animator?.cancel()
        bar.isVisible = true
        minimized = (down / pullLength()).coerceIn(0f, 1f)
        place()
    }

    /** Whether a finger that lets go now leaves it in the bar. */
    fun pullsThrough(down: Float, speed: Float): Boolean {
        val density = bar.resources.displayMetrics.density
        return speed > FLING_DP * density || speed > -FLING_DP * density && down > pullLength() * PULL_ENOUGH
    }

    private fun pullLength() = (frame.height - bottom - slot.height - video.top).coerceAtLeast(1f)

    /** From the page in full to the bar. */
    fun minimize() {
        bar.isVisible = true
        frame.isVisible = true
        frame.ignoresTouches = true
        frame.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        updateProgress.run()
        animateTo(1f)
    }

    /** The page in full, whether or not it was in the bar. */
    fun expand(onDone: () -> Unit) {
        val wasInBar = bar.isVisible
        frame.isVisible = true
        frame.ignoresTouches = false
        frame.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        covered = false
        if (!wasInBar) minimized = 0f
        animateTo(0f) {
            bar.isVisible = false
            onDone()
        }
    }

    /** Neither: only the page being browsed is left. */
    fun close() {
        animator?.cancel()
        minimized = 0f
        place()
        bar.isVisible = false
        // Not gone: it keeps its size, so the next video is laid out right from the start.
        frame.isInvisible = true
    }

    private fun animateTo(target: Float, onEnd: () -> Unit = {}) {
        animator?.cancel()
        animator = null
        if (minimized == target) {
            place()
            return onEnd()
        }
        var cancelled = false
        animator = ValueAnimator.ofFloat(minimized, target).apply {
            duration = MOVE_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                minimized = it.animatedValue as Float
                place()
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationCancel(animation: android.animation.Animator) {
                    cancelled = true
                }
            })
            doOnEnd { if (!cancelled) onEnd() }
            start()
        }
    }

    private fun place() {
        bar.translationY = -bottom.toFloat()
        bar.alpha = if (covered) 0f else minimized
        bar.isClickable = !covered
        for (button in listOf(playPause, next, queue, close)) button.isEnabled = !covered
        frame.alpha = if (covered && minimized == 1f) 0f else 1f
        frame.pivotX = 0f
        frame.pivotY = 0f
        if (minimized == 0f || video.isEmpty || slot.width == 0 || bar.width == 0) {
            frame.clipBounds = null
            frame.scaleX = 1f
            frame.scaleY = 1f
            frame.translationX = 0f
            frame.translationY = 0f
            return
        }
        fun between(full: Float, mini: Float) = full + (mini - full) * minimized
        val small = min(slot.width / video.width(), slot.height / video.height())
        val scale = between(1f, small)
        frame.scaleX = scale
        frame.scaleY = scale
        // Both are children of the same view, so in the same coordinates.
        val x = bar.left + slot.left + (slot.width - video.width() * small) / 2 - video.left * small
        val y = bar.top + bar.translationY + slot.top + (slot.height - video.height() * small) / 2 - video.top * small
        frame.translationX = between(0f, x - frame.left)
        frame.translationY = between(0f, y - frame.top)
        frame.clipBounds = Rect(
            between(0f, video.left).toInt(),
            between(0f, video.top).toInt(),
            between(frame.width.toFloat(), video.right).toInt(),
            between(frame.height.toFloat(), video.bottom).toInt(),
        )
    }

    private companion object {
        const val MOVE_MS = 220L
        const val PROGRESS_MS = 500L
        const val SWIPE_DP = 24
        const val FLING_DP = 500
        const val PULL_ENOUGH = 0.25f
    }
}
