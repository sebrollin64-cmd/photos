package com.example.photos

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Level over the preview: a line that stays parallel to the horizon,
 * white when the phone is tilted, green when it is straight (portrait or landscape).
 */
class LevelView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    View(context, attrs), SensorEventListener {

    private val sensors = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val density = resources.displayMetrics.density

    /** Tilt compared with the nearest straight position, in degrees. */
    private var tilt = 0f
    /** Rotation of that straight position: 0 (portrait), 90 or -90 (landscape)… */
    private var base = 0f
    private var flat = false
    private val gravity = FloatArray(3)
    private var started = false

    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 2.5f * density; strokeCap = Paint.Cap.ROUND }
    private val marks = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 2.5f * density; strokeCap = Paint.Cap.ROUND; color = 0x99FFFFFF.toInt()
    }

    fun start() {
        if (started) return
        val sensor = sensors.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        sensors.registerListener(this, sensor, SensorManager.SENSOR_DELAY_UI)
        started = true
    }

    fun stop() {
        if (!started) return
        sensors.unregisterListener(this)
        started = false
    }

    override fun onSensorChanged(event: SensorEvent) {
        // Smooth the values so the line doesn't shake
        for (i in 0..2) gravity[i] = gravity[i] * 0.8f + event.values[i] * 0.2f
        val (x, y, z) = gravity.toList()
        val norm = sqrt(x * x + y * y + z * z).coerceAtLeast(0.1f)
        flat = abs(z) / norm > 0.9f // lying on a table: no horizon to show
        val angle = Math.toDegrees(atan2(x.toDouble(), y.toDouble())).toFloat()
        base = ((angle / 90f).roundToInt() * 90).toFloat()
        tilt = angle - base
        invalidate()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    override fun onDraw(canvas: Canvas) {
        if (flat || !started) return
        val cx = width / 2f
        val cy = height / 2f
        val half = 70 * density
        val gap = 14 * density
        val straight = abs(tilt) < 1.0f
        line.color = if (straight) 0xFF4CAF50.toInt() else 0xFFFFFFFF.toInt()
        // Fixed marks of the straight position
        canvas.save()
        canvas.rotate(base, cx, cy)
        canvas.drawLine(cx - half - 30 * density, cy, cx - half - 12 * density, cy, marks)
        canvas.drawLine(cx + half + 12 * density, cy, cx + half + 30 * density, cy, marks)
        // Moving line, parallel to the real horizon
        canvas.rotate(tilt, cx, cy)
        canvas.drawLine(cx - half, cy, cx - gap, cy, line)
        canvas.drawLine(cx + gap, cy, cx + half, cy, line)
        canvas.restore()
    }
}
