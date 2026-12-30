package com.chrisgrou.mytube

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * How the phone is held, from gravity: degrees clockwise from upright, or [FLAT].
 *
 * Android's own OrientationEventListener has nothing to say once the phone leans back by
 * more than about 63°, as it does when held low or lying down, and that's where turning it
 * upright went unnoticed. Here upright is recognized up to about 78°. Sideways isn't that
 * easy to get to, so that a phone put down doesn't turn the video.
 */
class PhoneAngle(context: Context, private val onAngle: (degrees: Int) -> Unit) : SensorEventListener {

    private val sensors = context.getSystemService(SensorManager::class.java)
    private val sensor = sensors.getDefaultSensor(Sensor.TYPE_GRAVITY)
        ?: sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    fun start() {
        sensor?.let { sensors.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
    }

    fun stop() = sensors.unregisterListener(this)

    override fun onSensorChanged(event: SensorEvent) = onAngle(degrees(event.values[0], event.values[1]))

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
