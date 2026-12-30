package com.chrisgrou.mytube.ui

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.annotation.LayoutRes
import androidx.core.view.isVisible
import com.chrisgrou.mytube.QueuedVideo
import com.chrisgrou.mytube.R
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog

/** A panel at the bottom of the screen that opens at its full height. */
fun createSheet(context: Context, @LayoutRes layout: Int) =
    BottomSheetDialog(context, R.style.Theme_MyTube_Sheet).apply {
        setContentView(layout)
        behavior.skipCollapsed = true
        behavior.setShouldRemoveExpandedCorners(false)
        behavior.state = BottomSheetBehavior.STATE_EXPANDED
    }

/** [selected] is the index of the option that's in use, or -1 for a list of actions. */
fun showChoiceSheet(
    context: Context,
    title: CharSequence,
    summary: CharSequence,
    options: List<String>,
    selected: Int = -1,
    onChosen: (index: Int) -> Unit,
) = showListSheet(context, title, summary) { container, sheet ->
    options.forEachIndexed { index, option ->
        val item = LayoutInflater.from(container.context).inflate(R.layout.item_choice, container, false) as TextView
        item.text = option
        item.isSelected = index == selected
        if (index == selected) item.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.ic_check, 0)
        item.setOnClickListener {
            sheet.dismiss()
            onChosen(index)
        }
        container.addView(item)
    }
}

fun showTextSheet(context: Context, title: CharSequence, lines: List<String>) =
    showListSheet(context, title, "") { container, _ ->
        lines.forEach { line ->
            val item = LayoutInflater.from(container.context).inflate(R.layout.item_choice, container, false) as TextView
            item.text = line
            container.addView(item)
        }
    }

/** [onPlay] closes it; [onRemove] leaves it open for as long as there are more. */
fun showQueueSheet(
    context: Context,
    videos: List<QueuedVideo>,
    onPlay: (QueuedVideo) -> Unit,
    onRemove: (QueuedVideo) -> Unit,
) = showListSheet(context, context.getString(R.string.queue_title), context.getString(R.string.queue_summary)) { container, sheet ->
    videos.forEach { video ->
        val item = LayoutInflater.from(container.context).inflate(R.layout.item_queued, container, false)
        item.findViewById<TextView>(R.id.queuedTitle).text = video.title.ifEmpty { video.id }
        item.findViewById<TextView>(R.id.queuedChannel).apply {
            text = video.channel
            isVisible = video.channel.isNotEmpty()
        }
        item.setOnClickListener {
            sheet.dismiss()
            onPlay(video)
        }
        item.findViewById<View>(R.id.queuedRemove).setOnClickListener {
            container.removeView(item)
            onRemove(video)
            if (container.childCount == 0) sheet.dismiss()
        }
        container.addView(item)
    }
}

private fun showListSheet(
    context: Context,
    title: CharSequence,
    summary: CharSequence,
    fill: (container: ViewGroup, sheet: BottomSheetDialog) -> Unit,
) {
    val sheet = createSheet(context, R.layout.sheet_list)
    sheet.findViewById<TextView>(R.id.textSheetTitle)!!.text = title
    sheet.findViewById<TextView>(R.id.textSheetSummary)!!.apply {
        text = summary
        isVisible = summary.isNotEmpty()
    }
    fill(sheet.findViewById<View>(R.id.containerSheetItems) as ViewGroup, sheet)
    sheet.show()
}
