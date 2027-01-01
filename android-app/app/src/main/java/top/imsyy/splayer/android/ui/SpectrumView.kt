package top.imsyy.splayer.android.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import kotlin.math.min

/**
 * 实时 FFT 频谱柱状图视图
 */
class SpectrumView(context: Context) : View(context) {
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private var levels = FloatArray(32)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        barPaint.shader = LinearGradient(
            0f, h.toFloat(), 0f, 0f,
            Color.parseColor("#FF5A5F"),
            Color.parseColor("#4FD1C5"),
            Shader.TileMode.CLAMP
        )
    }

    fun updateSpectrum(raw: FloatArray?) {
        if (raw == null || raw.isEmpty()) {
            for (i in levels.indices) {
                levels[i] *= 0.85f
            }
            invalidate()
            return
        }
        val bucketCount = levels.size
        val step = (raw.size / bucketCount).coerceAtLeast(1)
        for (i in 0 until bucketCount) {
            val start = i * step
            val end = min(raw.size, start + step)
            var sum = 0f
            for (j in start until end) {
                sum += raw[j]
            }
            val avg = if (end > start) sum / (end - start) else 0f
            val target = (avg * 2.2f).coerceIn(0.03f, 1.0f)
            levels[i] = levels[i] * 0.65f + target * 0.35f
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val count = levels.size
        if (count == 0 || width <= 0 || height <= 0) return
        val gap = 6f
        val barWidth = (width - gap * (count - 1)) / count
        for (i in 0 until count) {
            val barHeight = (levels[i] * height).coerceAtLeast(6f)
            val left = i * (barWidth + gap)
            rect.set(left, height - barHeight, left + barWidth, height.toFloat())
            canvas.drawRoundRect(rect, 6f, 6f, barPaint)
        }
    }
}
