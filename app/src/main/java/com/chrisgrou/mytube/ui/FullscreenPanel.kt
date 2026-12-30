package com.chrisgrou.mytube.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.SystemClock
import android.text.format.DateUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.drawable.RoundedBitmapDrawableFactory
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import com.chrisgrou.mytube.Chapter
import com.chrisgrou.mytube.PlaybackInfo
import com.chrisgrou.mytube.Prefs
import com.chrisgrou.mytube.R
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * What we add to the video in fullscreen.
 *
 * Its title and channel, with the channel's picture, at the top left, which come and go with YouTube's buttons.
 * The picture opens the channel.
 *
 * Its chapters: a column over its right side, which YouTube's own button for them opens.
 * A touch next to it closes it. Whether it's open is remembered. Only sideways, as upright it would cover all of the video.
 */
@SuppressLint("ViewConstructor")
class FullscreenPanel(
    context: Context,
    private val playback: () -> PlaybackInfo,
    private val seekTo: (positionMs: Long) -> Unit,
    onChannel: () -> Unit,
) : FrameLayout(context) {

    init {
        LayoutInflater.from(context).inflate(R.layout.view_fullscreen_panel, this)
    }

    private val prefs = Prefs(context)
    private val heading = findViewById<View>(R.id.fullscreenHeading)
    private val picture = findViewById<ImageView>(R.id.fullscreenPicture)
    private val title = findViewById<TextView>(R.id.fullscreenTitle)
    private val channel = findViewById<TextView>(R.id.fullscreenChannel)
    private val column = findViewById<View>(R.id.chaptersColumn)
    private val scroll = findViewById<ScrollView>(R.id.chaptersScroll)
    private val list = findViewById<LinearLayout>(R.id.chaptersList)

    private var chapters = emptyList<Chapter>()
    private var controlsShown = false
    private var current = -1
    /** Whether the list has been scrolled to [current]. */
    private var inView = false
    private var touchedAt = 0L
    private var chosen: Chapter? = null
    private var chosenAt = 0L

    private val follow = object : Runnable {
        override fun run() {
            removeCallbacks(this)
            if (!column.isVisible || !isAttachedToWindow) return
            markCurrent()
            postDelayed(this, FOLLOW_MS)
        }
    }

    init {
        picture.setOnClickListener { onChannel() }
        findViewById<View>(R.id.chaptersClose).setOnClickListener { setOpen(false) }
        update()
    }

    fun setVideo(info: PlaybackInfo) {
        if (title.text.toString() == info.title && channel.text.toString() == info.channel) return
        title.text = info.title
        channel.text = info.channel
        channel.isVisible = info.channel.isNotEmpty()
        update()
    }

    fun setChannelPicture(bitmap: Bitmap?) {
        picture.isVisible = bitmap != null
        picture.setImageDrawable(bitmap?.let {
            RoundedBitmapDrawableFactory.create(resources, it).apply { isCircular = true }
        })
        requestLayout()
    }

    fun setChapters(chapters: List<Chapter>) {
        if (chapters == this.chapters) return
        this.chapters = chapters
        current = -1
        touchedAt = 0
        chosen = null
        list.removeAllViews()
        for (chapter in chapters) {
            val row = LayoutInflater.from(context).inflate(R.layout.item_chapter, list, false)
            row.findViewById<TextView>(R.id.chapterTime).text = time(chapter.startMs)
            row.findViewById<TextView>(R.id.chapterTitle).text = chapter.title
            row.setOnClickListener {
                seekTo(chapter.startMs)
                chosen = chapter
                chosenAt = SystemClock.uptimeMillis()
                mark(chapters.indexOf(chapter), scrollToIt = false)
                inView = true
            }
            list.addView(row)
        }
        scroll.scrollTo(0, 0)
        update()
    }

    /** Whether YouTube's buttons are on the video at the moment. */
    fun setControlsShown(shown: Boolean) {
        controlsShown = shown
        update()
    }

    fun toggleChapters() = setOpen(!column.isVisible)

    private fun setOpen(open: Boolean) {
        prefs.chaptersOpen = open
        touchedAt = 0
        inView = false
        update()
    }

    private fun update() {
        val possible = chapters.isNotEmpty() &&
            resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val open = possible && prefs.chaptersOpen
        column.isVisible = open
        heading.isVisible = controlsShown && title.text.isNotEmpty()
        if (open) follow.run() else removeCallbacks(follow)
    }

    private fun markCurrent() {
        // A little ahead: after going to a chapter, the video may be just before its start.
        val position = playback().positionAt(SystemClock.elapsedRealtime()) + START_MARGIN_MS
        // Someone looking through the list isn't to be taken away from where they are.
        val left = SystemClock.uptimeMillis() - touchedAt > LEFT_ALONE_MS || touchedAt == 0L
        val index = chapters.indexOfLast { it.startMs <= position }
        // The one just pressed stays marked until the video has got there.
        chosen?.let {
            val waiting = SystemClock.uptimeMillis() - chosenAt < SEEK_MAX_MS
            if (waiting && index != chapters.indexOf(it)) return
            chosen = null
        }
        mark(index, scrollToIt = left)
    }

    private fun mark(index: Int, scrollToIt: Boolean) {
        if (index != current) {
            list.getChildAt(current)?.isSelected = false
            list.getChildAt(index)?.isSelected = true
            current = index
            inView = false
        }
        if (inView || !scrollToIt) return
        inView = true
        val row = list.getChildAt(index) ?: return
        // Its place is only known once it's been laid out.
        scroll.post { scroll.smoothScrollTo(0, row.top - (scroll.height - row.height) / 2) }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        update()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        update()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(follow)
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val density = resources.displayMetrics.density
        val width = min(COLUMN_DP * density, (right - left) * COLUMN_PART).roundToInt()
        // The camera may be on any side.
        val camera = ViewCompat.getRootWindowInsets(this)?.getInsets(WindowInsetsCompat.Type.displayCutout())
        val cutout = camera?.right ?: 0
        heading.translationX = (camera?.left ?: 0).toFloat()
        heading.translationY = (camera?.top ?: 0).toFloat()
        // YouTube's buttons are at the other end, or else the column.
        val taken = max((YOUTUBE_BUTTONS_DP * density).roundToInt(), if (column.isVisible) width + cutout else 0)
        val pictureWidth = if (picture.isVisible) (PICTURE_DP * density).roundToInt() else 0
        val room = right - left - taken - (camera?.left ?: 0) -
            heading.paddingLeft - heading.paddingRight - pictureWidth
        if (title.maxWidth != room) {
            title.maxWidth = room
            channel.maxWidth = room
            // Not possible in the middle of a layout.
            post { heading.requestLayout() }
        }
        if (column.layoutParams.width != width + cutout || column.paddingRight != cutout) {
            post {
                column.setPadding(0, 0, cutout, 0)
                column.layoutParams = LayoutParams(width + cutout, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END)
            }
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val onColumn = column.isVisible && event.x >= column.left
        if (event.actionMasked == MotionEvent.ACTION_DOWN && onColumn) {
            touchedAt = SystemClock.uptimeMillis()
            // Scrolling here isn't for the volume.
            parent?.requestDisallowInterceptTouchEvent(true)
        }
        return super.dispatchTouchEvent(event)
    }

    /**
     * What none of our views took. With the column open, a touch next to it only closes
     * it: passed on, one on YouTube's button for it would open it again. A swipe for the
     * volume and the like is taken over by [com.chrisgrou.mytube.PlayerGestureLayout].
     */
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> return column.isVisible && event.x < column.left
            MotionEvent.ACTION_UP -> setOpen(false)
        }
        return true
    }

    private fun time(ms: Long) = DateUtils.formatElapsedTime(ms / 1000).removePrefix("0")

    private companion object {
        const val YOUTUBE_BUTTONS_DP = 170
        /** With the space after it. */
        const val PICTURE_DP = 55
        const val COLUMN_DP = 300
        const val COLUMN_PART = 0.42f
        const val FOLLOW_MS = 500L
        const val START_MARGIN_MS = 500L
        const val SEEK_MAX_MS = 15_000L
        const val LEFT_ALONE_MS = 6_000L
    }
}
