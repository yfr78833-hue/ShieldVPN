package com.shieldvpn.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import kotlin.math.max

class SpeedGraphView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val maxSamples = 42
    private val rxSamples = mutableListOf<Long>()
    private val txSamples = mutableListOf<Long>()

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#24303C")
        strokeWidth = 1.5f
    }

    private val rxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2563EB")
        style = Paint.Style.FILL
    }

    private val txPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#10B981")
        style = Paint.Style.FILL
    }

    fun addSample(rxBytesPerSec: Long, txBytesPerSec: Long) {
        rxSamples.add(rxBytesPerSec)
        txSamples.add(txBytesPerSec)
        if (rxSamples.size > maxSamples) rxSamples.removeAt(0)
        if (txSamples.size > maxSamples) txSamples.removeAt(0)
        invalidate()
    }

    fun clear() {
        rxSamples.clear()
        txSamples.clear()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // رسم خطوط الشبكة الخلفية
        for (i in 1..3) {
            val y = h * (i / 4f)
            canvas.drawLine(0f, y, w, y, gridPaint)
        }

        if (rxSamples.isEmpty()) return

        val maxVal = max(
            10240L,
            max(rxSamples.maxOrNull() ?: 0L, txSamples.maxOrNull() ?: 0L)
        ).toFloat()

        val slotW = w / maxSamples
        val barW = max(3f, slotW * 0.42f)

        val offset = maxSamples - rxSamples.size
        for (i in rxSamples.indices) {
            val x = (offset + i) * slotW
            val rxH = (rxSamples[i].toFloat() / maxVal) * (h * 0.88f)
            val txH = (txSamples[i].toFloat() / maxVal) * (h * 0.88f)

            if (rxH > 2f) {
                canvas.drawRect(x, h - rxH, x + barW, h, rxPaint)
            }
            if (txH > 2f) {
                canvas.drawRect(x + barW + 1f, h - txH, x + barW * 2f + 1f, h, txPaint)
            }
        }
    }
}
