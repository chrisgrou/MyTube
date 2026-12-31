package com.chrisgrou.mytube

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.view.Surface
import android.view.WindowManager
import java.util.function.IntConsumer
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * How the phone is held, from gravity: degrees clockwise from upright, or [FLAT].
 *
 * Android's own OrientationEventListener has nothing to say once the phone leans back by
 * more than about 63°, as it does when held low or lying down, and that's where turning it
 * upright went unnoticed. Here upright is recognized up to about 78°. Sideways isn't that
 * easy to get to, so that a phone put down doesn't turn the video.
 *
 * Some phones let the user keep the sensors from an app, which then hears nothing, or only
 * zeros: see [works]. What Android itself makes of them is still told, from Android 13.
 */
class PhoneAngle(context: Context, private val onAngle: (degrees: Int) -> Unit) : SensorEventListener {

    private val sensors = context.getSystemService(SensorManager::class.java)
    private val sensor = sensors.getDefaultSensor(Sensor.TYPE_GRAVITY)
        ?: sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    /** Whether there have been any real readings. */
    var works = false
        private set

    /** Whether Android says what it makes of the sensors. */
    var asksAndroid = false
        private set

    private val windows = context.getSystemService(WindowManager::class.java)
    private val mainThread = context.mainExecutor
    private val onProposed = IntConsumer { rotation ->
        if (!works) when (rotation) {
            Surface.ROTATION_0 -> onAngle(0)
            Surface.ROTATION_90 -> onAngle(270)
            Surface.ROTATION_270 -> onAngle(90)
        }
    }

    fun start() {
        works = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            asksAndroid = try {
                windows.addProposedRotationListener(mainThread, onProposed)
                true
            } catch (e: UnsupportedOperationException) {
                // Not the kind of window it's told to. It's only the second best anyway.
                false
            }
        }
        sensor?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
    }

    fun stop() {
        if (asksAndroid && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            windows.removeProposedRotationListener(onProposed)
        }
        asksAndroid = false
        sensors.unregisterListener(this)
    }

    override fun onSensorChanged(event: SensorEvent) {
        val (x, y, z) = event.values
        if (!works && max(hypot(x, y), abs(z)) < 1f) return
        works = true
        onAngle(degrees(x, y))
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    companion object {
        const val FLAT = -1
        private const val MIN_GRAVITY = 2f
        private const val MIN_GRAVITY_SIDEWAYS = 3.5f

        /** [x] to the right of the screen and [y] to its top, in m/s². */
        fun degrees(x: Float, y: Float): Int {
            val inScreen = hypot(x, y)
            val isSideways = abs(x) > abs(y)
            if (inScreen < (if (isSideways) MIN_GRAVITY_SIDEWAYS else MIN_GRAVITY)) return FLAT
            val degrees = 90 - Math.toDegrees(atan2(y, -x).toDouble()).roundToInt()
            return (degrees + 360) % 360
        }
    }
}
