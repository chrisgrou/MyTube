package com.chrisgrou.mytube

import android.content.Context
import android.graphics.Typeface
import android.media.AudioManager
import android.os.SystemClock
import android.provider.Settings
import android.text.SpannableString
import android.text.format.DateUtils
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.Window
import android.widget.FrameLayout
import androidx.annotation.DrawableRes
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.chrisgrou.mytube.ui.GesturePill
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

    /** At the top, in the middle: out of the way of the fingers and of YouTube's controls. */
    private val pill = GesturePill(context)

    /**
     * What was there when the drag began; null in between. Always worked out from
     * this rather than read back, which would be rounded: the volume only has some
     * fifteen steps, so a slow drag would never get past the first.
     */
    private var startLevel: Float? = null
    private var startPosition: Long? = null
    private var seekTarget = 0L

    init {
        layout.addView(
            pill,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL,
            )
        )
        layout.listener = this
    }

    // A live stream has no length to move through.
    override fun canSeek() = playback().durationMs > 0

    override fun onDrag(drag: PlayerGestureLayout.Drag, fraction: Float) = when (drag) {
        PlayerGestureLayout.Drag.BRIGHTNESS -> {
            val start = startLevel ?: brightness().also { startLevel = it }
            // Not all the way to 0, which turns some screens off.
            val level = (start + fraction / FULL_RANGE).coerceIn(0.01f, 1f)
            window.attributes = window.attributes.apply { screenBrightness = level }
            showLevel(R.drawable.ic_brightness, level)
        }
        PlayerGestureLayout.Drag.VOLUME -> {
            val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val start = startLevel
                ?: (audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) / max.toFloat()).also { startLevel = it }
            val level = (start + fraction / FULL_RANGE).coerceIn(0f, 1f)
            // Flag 0: no system volume UI, this shows its own.
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, (level * max).roundToInt(), 0)
            showLevel(if (level == 0f) R.drawable.ic_volume_off else R.drawable.ic_volume_up, level)
        }
        PlayerGestureLayout.Drag.SEEK -> {
            val info = playback()
            val start = startPosition ?: info.positionAt(SystemClock.elapsedRealtime()).also { startPosition = it }
            seekTarget = (start + seekDistance(fraction, info.durationMs)).coerceIn(0, info.durationMs)
            showSeek(seekTarget - start, info.durationMs)
        }
    }

    override fun onDragEnd(drag: PlayerGestureLayout.Drag, cancelled: Boolean) {
        if (startPosition != null && !cancelled) seekTo(seekTarget)
        startLevel = null
        startPosition = null
        pill.hide()
    }

    /**
     * Gets faster the further the finger goes: a short drag is for finding the
     * right second, one across the whole width covers the whole video.
     */
    private fun seekDistance(fraction: Float, duration: Long): Long {
        val slow = duration.coerceAtMost(SEEK_SLOW_RANGE_MS)
        return (fraction * slow + fraction * abs(fraction) * (duration - slow)).toLong()
    }

    private fun showLevel(@DrawableRes icon: Int, level: Float) {
        placePill()
        pill.show(icon, level, R.color.white, "${(level * 100).roundToInt()}%")
    }

    private fun showSeek(change: Long, duration: Long) {
        placePill()
        val target = time(seekTarget)
        val text = SpannableString("$target  ${if (change < 0) "−" else "+"}${time(abs(change))}")
        text.setSpan(StyleSpan(Typeface.BOLD), 0, target.length, 0)
        text.setSpan(ForegroundColorSpan(context.getColor(R.color.text_secondary)), target.length, text.length, 0)
        val icon = if (change < 0) R.drawable.ic_fast_rewind else R.drawable.ic_fast_forward
        pill.show(icon, seekTarget / duration.toFloat(), R.color.youtube_red, text)
    }

    /** Upright, the camera may be where the pill goes. */
    private fun placePill() {
        val cutout = ViewCompat.getRootWindowInsets(layout)
            ?.getInsets(WindowInsetsCompat.Type.displayCutout())?.top ?: 0
        pill.translationY = cutout + 20 * density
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

        /** How far the whole width would go at the speed a drag starts with. */
        const val SEEK_SLOW_RANGE_MS = 120_000L
    }
}
