package id.bench.jtxa9

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Color
import android.view.View
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/** Values are captured only from valid telemetry lines received from the instrument. */
data class MeasurementSample(val timeMs: Long, val voltage: Double, val current: Double, val power: Double)

class WaveformView(context: Context) : View(context) {
    private val samples = ArrayDeque<MeasurementSample>()
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF334155.toInt(); strokeWidth = 1f }
    private val voltagePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF38BDF8.toInt(); strokeWidth = 3f; style = Paint.Style.STROKE }
    private val currentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF4ADE80.toInt(); strokeWidth = 3f; style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 26f }
    var windowSeconds: Int = 30
        set(value) { field = value.coerceIn(5, 300); invalidate() }
    var paused = false

    fun add(sample: MeasurementSample) {
        if (paused) return
        samples.addLast(sample)
        val cutoff = sample.timeMs - windowSeconds * 1000L
        while (samples.isNotEmpty() && samples.first().timeMs < cutoff) samples.removeFirst()
        while (samples.size > 1800) samples.removeFirst()
        postInvalidate()
    }
    fun clear() { samples.clear(); invalidate() }
    fun snapshot(): List<MeasurementSample> = samples.toList()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val left = 56f; val right = width - 20f; val top = 42f; val bottom = height - 42f
        if (right <= left || bottom <= top) return
        for (i in 0..4) {
            val y = top + (bottom - top) * i / 4f
            canvas.drawLine(left, y, right, y, gridPaint)
        }
        for (i in 0..5) {
            val x = left + (right - left) * i / 5f
            canvas.drawLine(x, top, x, bottom, gridPaint)
        }
        canvas.drawText("V", 12f, top + 8f, voltagePaint)
        canvas.drawText("A", 12f, top + 38f, currentPaint)
        val list = samples.toList()
        if (list.size < 2) {
            canvas.drawText("Menunggu data serial…", left + 12f, (top + bottom) / 2f, textPaint)
            return
        }
        val t0 = list.first().timeMs.toFloat()
        val t1 = max(t0 + 1f, list.last().timeMs.toFloat())
        val maxV = max(1.0, list.maxOf { it.voltage }.let { if (it <= 0) 1.0 else it })
        val maxA = max(0.1, list.maxOf { it.current }.let { if (it <= 0) 0.1 else it })
        val pv = Path(); val pa = Path()
        list.forEachIndexed { i, s ->
            val x = left + (s.timeMs - t0) / (t1 - t0) * (right - left)
            val yv = bottom - (s.voltage / maxV).toFloat().coerceIn(0f, 1f) * (bottom - top)
            val ya = bottom - (s.current / maxA).toFloat().coerceIn(0f, 1f) * (bottom - top)
            if (i == 0) { pv.moveTo(x, yv); pa.moveTo(x, ya) } else { pv.lineTo(x, yv); pa.lineTo(x, ya) }
        }
        canvas.drawPath(pv, voltagePaint); canvas.drawPath(pa, currentPaint)
    }
}

class FaultDetector {
    data class Limits(var maxCurrent: Double = 5.0, var minVoltage: Double = 3.0, var maxVoltage: Double = 24.0, var maxPower: Double = 60.0)
    val limits = Limits()
    fun evaluate(s: MeasurementSample): List<String> = buildList {
        if (s.current > limits.maxCurrent) add("Arus melewati batas: %.3f A".format(Locale.US, s.current))
        if (s.voltage > 0.01 && s.voltage < limits.minVoltage) add("Tegangan rendah: %.3f V".format(Locale.US, s.voltage))
        if (s.voltage > limits.maxVoltage) add("Tegangan melewati batas: %.3f V".format(Locale.US, s.voltage))
        if (s.power > limits.maxPower) add("Daya melewati batas: %.3f W".format(Locale.US, s.power))
    }
}

object ReportFormat {
    fun timestamp(ms: Long) = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(ms))
    fun csv(samples: List<MeasurementSample>): String = buildString {
        append("timestamp,voltage_V,current_A,power_W\n")
        samples.forEach { append("${timestamp(it.timeMs)},${it.voltage},${it.current},${it.power}\n") }
    }
}

class SchematicView(context: Context) : android.widget.ImageView(context) {
    private val pinPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFF5252.toInt(); style = Paint.Style.FILL }
    private val pinText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 24f; isFakeBoldText = true }
    private val pins = mutableListOf<Pair<Float, Float>>()
    var onPinAdded: ((Int) -> Unit)? = null
    init { scaleType = ScaleType.FIT_CENTER; setBackgroundColor(0xFF0F172A.toInt()) }
    fun clearPins() { pins.clear(); invalidate() }
    override fun performClick(): Boolean { super.performClick(); return true }
    override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
        if (event.action == android.view.MotionEvent.ACTION_UP) {
            pins.add(Pair(event.x / width.coerceAtLeast(1), event.y / height.coerceAtLeast(1)))
            onPinAdded?.invoke(pins.size)
            invalidate(); performClick(); return true
        }
        return true
    }
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        pins.forEachIndexed { i, p ->
            val x = p.first * width; val y = p.second * height
            canvas.drawCircle(x, y, 13f, pinPaint)
            canvas.drawText((i + 1).toString(), x + 16f, y - 12f, pinText)
        }
    }
}
