package com.chrisgrou.mytube.ui

import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.withStyledAttributes
import androidx.core.view.isVisible
import com.chrisgrou.mytube.R
import kotlin.math.roundToInt

/** A line of the Settings screen: all of it can be pressed, also when it has a switch. */
class SettingRow(context: Context, attrs: AttributeSet) : LinearLayout(context, attrs) {

    private val summaryView: TextView
    private val switchView: SwitchCompat

    var summary: CharSequence
        get() = summaryView.text
        set(value) {
            summaryView.text = value
            summaryView.isVisible = value.isNotEmpty()
        }

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        val density = resources.displayMetrics.density
        minimumHeight = (68 * density).roundToInt()
        setPadding((16 * density).roundToInt(), (12 * density).roundToInt(), (16 * density).roundToInt(), (12 * density).roundToInt())
        LayoutInflater.from(context).inflate(R.layout.view_setting_row, this)
        summaryView = findViewById(R.id.rowSummary)
        switchView = findViewById(R.id.rowSwitch)

        context.withStyledAttributes(attrs, R.styleable.SettingRow) {
            findViewById<ImageView>(R.id.rowIcon).setImageDrawable(getDrawable(R.styleable.SettingRow_rowIcon))
            findViewById<TextView>(R.id.rowTitle).text = getString(R.styleable.SettingRow_rowTitle)
            summary = getString(R.styleable.SettingRow_rowSummary).orEmpty()
            val endIcon = getDrawable(R.styleable.SettingRow_rowEndIcon)
            findViewById<ImageView>(R.id.rowEndIcon).apply {
                setImageDrawable(endIcon)
                isVisible = endIcon != null
            }
            switchView.isVisible = getBoolean(R.styleable.SettingRow_rowHasSwitch, false)
        }
        context.withStyledAttributes(attrs = intArrayOf(android.R.attr.selectableItemBackground)) {
            background = getDrawable(0)
        }
    }

    /** For a row with a switch. */
    fun bindSwitch(checked: Boolean, onChanged: (Boolean) -> Unit) {
        switchView.isChecked = checked
        setOnClickListener {
            switchView.toggle()
            onChanged(switchView.isChecked)
        }
    }

    // Read out as one switch, not as a button with a switch in it.
    override fun getAccessibilityClassName(): CharSequence =
        if (switchView.visibility == View.VISIBLE) "android.widget.Switch" else "android.widget.Button"

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isCheckable = switchView.isVisible
        info.isChecked = switchView.isVisible && switchView.isChecked
    }
}
