package com.chrisgrou.mytube.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import androidx.annotation.DrawableRes
import com.chrisgrou.mytube.R
import kotlin.math.roundToInt

/** An upright bar that fills up with [level], from 0 to 1, with its percentage above it. */
class LevelBar(context: Context, @DrawableRes icon: Int) : View(context) {

    var level = 0f
        set(value) {
            field = value
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private val icon = context.getDrawable(icon)!!.mutate()
    private val outline = Path()
    private val emptyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xB3000000.toInt() }
    private val fullPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.white) }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.white)
        textSize = 16 * resources.displayMetrics.scaledDensity
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
        setShadowLayer(4 * density, 0f, 0f, 0xCC000000.toInt())
    }

    private val barTop get() = textPaint.textSize + 12 * density

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val height = (barTop + BAR_HEIGHT_DP * density).roundToInt()
        setMeasuredDimension((WIDTH_DP * density).roundToInt(), resolveSize(height, heightMeasureSpec))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val radius = BAR_WIDTH_DP * density / 2
        outline.reset()
        outline.addRoundRect(w / 2f - radius, barTop, w / 2f + radius, h.toFloat(), radius, radius, Path.Direction.CW)
        val iconHalf = (12 * density).roundToInt()
        val iconY = h - radius.roundToInt()
        icon.setBounds(w / 2 - iconHalf, iconY - iconHalf, w / 2 + iconHalf, iconY + iconHalf)
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawText("${(level * 100).roundToInt()}%", width / 2f, textPaint.textSize, textPaint)
        val fullTop = height - (height - barTop) * level
        canvas.save()
        canvas.clipPath(outline)
        canvas.drawRect(0f, barTop, width.toFloat(), height.toFloat(), emptyPaint)
        canvas.drawRect(0f, fullTop, width.toFloat(), height.toFloat(), fullPaint)
        canvas.restore()
        val onWhite = fullTop < icon.bounds.centerY()
        icon.setTint(context.getColor(if (onWhite) R.color.black else R.color.white))
        icon.draw(canvas)
    }

    private companion object {
        /** Wide enough for "100%". */
        const val WIDTH_DP = 64
        const val BAR_WIDTH_DP = 52
        const val BAR_HEIGHT_DP = 200
    }
}
