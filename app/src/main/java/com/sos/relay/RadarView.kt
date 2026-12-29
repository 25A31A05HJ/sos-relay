package com.sos.relay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.view.View

class RadarView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6f
        color = Color.rgb(255, 107, 44)
    }

    override fun onDraw(canvas: Canvas) {
        val phase = (SystemClock.uptimeMillis() % 3000) / 3000f
        for (i in 0..2) {
            val p = (phase + i / 3f) % 1f
            paint.alpha = ((1 - p) * 255).toInt()
            canvas.drawCircle(width / 2f, height / 2f, p * height / 2f, paint)
        }
        postInvalidateDelayed(32)
    }
}
