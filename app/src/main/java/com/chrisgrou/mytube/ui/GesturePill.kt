package com.chrisgrou.mytube.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import com.chrisgrou.mytube.R
import kotlin.math.roundToInt

/** What a gesture is changing: an icon, a thin line filled up to the value, and the value. */
class GesturePill(context: Context) : LinearLayout(context) {

    private val icon = ImageView(context)
    private val line = Line(context)
    private val text = TextView(context).apply {
        setTextColor(context.getColor(R.color.white))
        textSize = 15f
        // Digits of one width, so that the pill doesn't tremble as they change.
        fontFeatureSettings = "tnum"
        gravity = Gravity.END
        minWidth = dp(40)
    }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundResource(R.drawable.bg_gesture_pill)
        minimumHeight = dp(44)
        setPadding(dp(16), 0, dp(18), 0)
        addView(icon, LayoutParams(dp(22), dp(22)))
        addView(line, LayoutParams(dp(150), dp(4)).apply { marginStart = dp(12); marginEnd = dp(12) })
        addView(text)
        visibility = GONE
    }

    /** [fraction] is how much of the line is filled, from 0 to 1. */
    fun show(@DrawableRes iconId: Int, fraction: Float, @ColorRes color: Int, value: CharSequence) {
        icon.setImageResource(iconId)
        line.fraction = fraction
        line.color = context.getColor(color)
        text.text = value
        animate().cancel()
        alpha = 1f
        visibility = VISIBLE
    }

    fun hide() {
        if (visibility != VISIBLE) return
        animate().alpha(0f).setDuration(200).withEndAction { visibility = GONE }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()

    private class Line(context: Context) : View(context) {
        var fraction = 0f
            set(value) {
                field = value
                invalidate()
            }
        var color = 0

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(canvas: Canvas) {
            val radius = height / 2f
            paint.color = 0x4DFFFFFF
            canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), radius, radius, paint)
            paint.color = color
            canvas.drawRoundRect(0f, 0f, width * fraction, height.toFloat(), radius, radius, paint)
        }
    }
}
