package com.chrisgrou.mytube

import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import android.provider.Settings
import android.text.format.DateUtils
import android.view.Gravity
import android.view.View
import android.view.Window
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.view.isVisible
import com.chrisgrou.mytube.ui.LevelBar
import kotlin.math.abs
import kotlin.math.roundToInt

/** Carries out the gestures of [layout] and shows, while they last, what they're changing. */
class FullscreenControls(
    private val layout: PlayerGestureLayout,
    private val window: Window,
    private val playback: () -> PlaybackInfo,
    private val seekTo: (positionMs: Long) -> Unit,
) : PlayerGestureLayout.Listener {

    private val context = layout.context
    private val density = context.resources.displayMetrics.density
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val brightnessBar = LevelBar(context, R.drawable.ic_brightness)
    private val volumeBar = LevelBar(context, R.drawable.ic_volume_up)
    private val textSeek = TextView(context).apply {
        setBackgroundResource(R.drawable.bg_seek_indicator)
        setTextColor(context.getColor(R.color.white))
        textSize = 20f
        gravity = Gravity.CENTER
        setPadding((22 * density).roundToInt(), (12 * density).roundToInt(), (22 * density).roundToInt(), (12 * density).roundToInt())
    }

    /**
     * What was there when the drag began; null in between. Always worked out from
     * this rather than read back, which would be rounded: the volume only has some
     * fifteen steps, so a slow drag would never get past the first.
     */
    private var startLevel: Float? = null
    private var startPosition: Long? = null
    private var seekTarget = 0L

    init {
        val margin = (28 * density).roundToInt()
        show(brightnessBar, Gravity.START or Gravity.CENTER_VERTICAL, margin)
        show(volumeBar, Gravity.END or Gravity.CENTER_VERTICAL, margin)
        show(textSeek, Gravity.CENTER, 0)
        layout.listener = this
    }

    private fun show(view: View, gravity: Int, margin: Int) {
        view.isVisible = false
        val params = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, gravity
        )
        params.marginStart = margin
        params.marginEnd = margin
        layout.addView(view, params)
    }

    // A live stream has no length to move through.
    override fun canSeek() = playback().durationMs > 0

    override fun onDrag(drag: PlayerGestureLayout.Drag, fraction: Float) = when (drag) {
        PlayerGestureLayout.Drag.BRIGHTNESS -> {
            val start = startLevel ?: brightness().also { startLevel = it }
            // Not all the way to 0, which turns some screens off.
            val level = (start + fraction / FULL_RANGE).coerceIn(0.01f, 1f)
            window.attributes = window.attributes.apply { screenBrightness = level }
            showLevel(brightnessBar, level)
        }
        PlayerGestureLayout.Drag.VOLUME -> {
            val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val start = startLevel
                ?: (audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) / max.toFloat()).also { startLevel = it }
            val level = (start + fraction / FULL_RANGE).coerceIn(0f, 1f)
            // Flag 0: no system volume UI, this shows its own.
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, (level * max).roundToInt(), 0)
            showLevel(volumeBar, level)
        }
        PlayerGestureLayout.Drag.SEEK -> {
            val info = playback()
            val start = startPosition ?: info.positionAt(SystemClock.elapsedRealtime()).also { startPosition = it }
            val range = info.durationMs.coerceAtMost(SEEK_ACROSS_SCREEN_MS)
            seekTarget = (start + (fraction * range).toLong()).coerceIn(0, info.durationMs)
            showSeek(seekTarget - start, info.durationMs)
        }
    }

    override fun onDragEnd(drag: PlayerGestureLayout.Drag, cancelled: Boolean) {
        if (startPosition != null && !cancelled) seekTo(seekTarget)
        startLevel = null
        startPosition = null
        brightnessBar.isVisible = false
        volumeBar.isVisible = false
        textSeek.isVisible = false
    }

    private fun showLevel(bar: LevelBar, level: Float) {
        bar.level = level
        bar.isVisible = true
    }

    private fun showSeek(change: Long, duration: Long) {
        val sign = if (change < 0) "−" else "+"
        textSeek.text = context.getString(
            R.string.seek_indicator, sign + time(abs(change)), time(seekTarget), time(duration)
        )
        textSeek.isVisible = true
    }

    /** As YouTube writes it: 0:57, 12:48, 1:02:03. */
    private fun time(ms: Long) = DateUtils.formatElapsedTime(ms / 1000).removePrefix("0")

    /** This window's, or the system's as long as it has none of its own. */
    private fun brightness(): Float {
        val own = window.attributes.screenBrightness
        if (own >= 0f) return own
        return try {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f
        } catch (e: Settings.SettingNotFoundException) {
            0.5f
        }
    }

    private companion object {
        /** The part of the height to drag across for the whole range. */
        const val FULL_RANGE = 0.7f

        /** How far a drag across the whole width goes, unless the video is shorter. */
        const val SEEK_ACROSS_SCREEN_MS = 120_000L
    }
}
