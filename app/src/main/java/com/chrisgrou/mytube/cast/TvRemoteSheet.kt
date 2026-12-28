package com.chrisgrou.mytube.cast

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.format.DateUtils
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import androidx.annotation.IdRes
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import com.chrisgrou.mytube.PlaybackCommand
import com.chrisgrou.mytube.PlaybackInfo
import com.chrisgrou.mytube.R
import com.chrisgrou.mytube.downloadThumbnail
import com.chrisgrou.mytube.ui.createSheet
import com.google.android.material.button.MaterialButton
import kotlin.concurrent.thread

/**
 * The remote control for what's playing on the TV. Its owner keeps it up to date
 * with [show] and carries out what's pressed.
 */
class TvRemoteSheet(
    context: Context,
    private var info: PlaybackInfo,
    /** Whether the page on the phone is about the video that's on the TV. */
    private val isOnPage: (PlaybackInfo) -> Boolean,
    private val control: (command: String, value: Long) -> Unit,
    private val continueOnPhone: () -> Unit,
    private val castPage: () -> Unit,
    private val onClosed: () -> Unit,
) {
    private val sheet = createSheet(context, R.layout.sheet_tv_remote)
    private val mainHandler = Handler(Looper.getMainLooper())

    private val seekBar = view<SeekBar>(R.id.seekRemote)
    private val textPosition = view<TextView>(R.id.textRemotePosition)
    private val buttonPlay = view<ImageButton>(R.id.buttonRemotePlay)
    private val buttonSwitch = view<MaterialButton>(R.id.buttonRemoteSwitch)
    private val imageThumbnail = view<ImageView>(R.id.imageRemoteThumbnail)

    private var thumbnailVideoId = ""
    private var dragging = false

    private val tick = object : Runnable {
        override fun run() {
            showPosition()
            mainHandler.postDelayed(this, TICK_MS)
        }
    }

    init {
        onPress(R.id.buttonRemoteRewind) { control(PlaybackCommand.SEEK_BY, -SEEK_STEP_MS) }
        onPress(R.id.buttonRemoteForward) { control(PlaybackCommand.SEEK_BY, SEEK_STEP_MS) }
        onPress(R.id.buttonRemotePrevious) { control(PlaybackCommand.PREVIOUS, 0) }
        onPress(R.id.buttonRemoteNext) { control(PlaybackCommand.NEXT, 0) }
        onPress(R.id.buttonRemotePlay) {
            control(if (info.playing) PlaybackCommand.PAUSE else PlaybackCommand.PLAY, 0)
        }
        onPress(R.id.buttonRemoteQuieter) { control(PlaybackCommand.VOLUME_BY, -VOLUME_STEP) }
        onPress(R.id.buttonRemoteLouder) { control(PlaybackCommand.VOLUME_BY, VOLUME_STEP) }
        // Both end the connection, whose end closes the sheet.
        onPress(R.id.buttonRemoteDisconnect) { control(PlaybackCommand.DISCONNECT, 0) }
        onPress(R.id.buttonRemoteSwitch) { if (isOnPage(info)) continueOnPhone() else castPage() }

        seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onStartTrackingTouch(bar: SeekBar) {
                dragging = true
            }

            override fun onStopTrackingTouch(bar: SeekBar) {
                dragging = false
                control(PlaybackCommand.SEEK_TO, bar.progress * 1000L)
            }

            override fun onProgressChanged(bar: SeekBar, seconds: Int, fromUser: Boolean) {
                if (!fromUser) return
                textPosition.text = DateUtils.formatElapsedTime(seconds.toLong())
                // Moved without a finger, e.g. by a screen reader.
                if (!dragging) control(PlaybackCommand.SEEK_TO, seconds * 1000L)
            }
        })

        show(info)
        sheet.setOnDismissListener {
            mainHandler.removeCallbacks(tick)
            onClosed()
        }
        sheet.show()
        tick.run()
    }

    fun close() = sheet.dismiss()

    fun show(newInfo: PlaybackInfo) {
        info = newInfo
        val context = sheet.context
        view<TextView>(R.id.textRemoteTv).text = context.getString(R.string.remote_tv, info.tvName)
        view<TextView>(R.id.textRemoteTitle).text = info.title
        view<TextView>(R.id.textRemoteChannel).apply {
            text = info.channel
            isVisible = info.channel.isNotEmpty()
        }
        view<TextView>(R.id.textRemoteVolume).text =
            if (info.tvVolume > 0) context.getString(R.string.remote_volume_percent, info.tvVolume)
            else context.getString(R.string.remote_volume)

        buttonPlay.setImageResource(if (info.playing) R.drawable.ic_pause else R.drawable.ic_play)
        buttonPlay.contentDescription = context.getString(
            if (info.playing) R.string.playback_action_pause else R.string.playback_action_play
        )
        val onPage = isOnPage(info)
        buttonSwitch.setText(if (onPage) R.string.remote_to_phone else R.string.remote_play_this)
        buttonSwitch.setIconResource(if (onPage) R.drawable.ic_smartphone else R.drawable.ic_cast)

        val canSeek = info.durationMs > 0
        // The space stays, as the length is also unknown for a moment between two videos.
        view<View>(R.id.containerRemoteSeek).isInvisible = !canSeek
        view<View>(R.id.buttonRemoteRewind).isInvisible = !canSeek
        view<View>(R.id.buttonRemoteForward).isInvisible = !canSeek
        view<TextView>(R.id.textRemoteDuration).text = DateUtils.formatElapsedTime(info.durationMs / 1000)

        showPosition()
        loadThumbnail(info.videoId)
    }

    private fun showPosition() {
        if (dragging) return
        val seconds = (info.positionAt(SystemClock.elapsedRealtime()) / 1000).toInt()
        seekBar.max = (info.durationMs / 1000).toInt()
        seekBar.progress = seconds
        textPosition.text = DateUtils.formatElapsedTime(seconds.toLong())
    }

    private fun loadThumbnail(videoId: String) {
        if (videoId == thumbnailVideoId) return
        thumbnailVideoId = videoId
        imageThumbnail.setImageDrawable(null)
        thread(name = "remote-thumbnail") {
            val bitmap = downloadThumbnail(videoId) ?: return@thread
            mainHandler.post { if (videoId == thumbnailVideoId) imageThumbnail.setImageBitmap(bitmap) }
        }
    }

    private fun <T : View> view(@IdRes id: Int): T = sheet.findViewById(id)!!

    private fun onPress(@IdRes id: Int, action: () -> Unit) = view<View>(id).setOnClickListener { action() }

    private companion object {
        const val TICK_MS = 500L
        const val SEEK_STEP_MS = 10_000L
        // As in PlaybackService: SmartTube misreads a step of -1.
        const val VOLUME_STEP = 5L
    }
}
