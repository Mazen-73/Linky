package com.mazen.linky

import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import kotlin.math.sin

class WavyProgressBar(context: Context, attrs: AttributeSet) : View(context, attrs) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.primary)
        style = Paint.Style.STROKE
        strokeWidth = 10f
        strokeCap = Paint.Cap.ROUND   // rounded ends
        strokeJoin = Paint.Join.ROUND
    }

    private val path = Path()
    private var offset = 0f

    // gap between the wave and the screen edges (in dp)
    private val sideMargin = 24f * resources.displayMetrics.density

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val startX = sideMargin
        val endX = width - sideMargin
        if (endX <= startX) return

        val centerY = height / 2f
        val amplitude = height / 3f
        val frequency = 0.05f

        path.reset()
        path.moveTo(startX, centerY + amplitude * sin(offset))

        var x = startX
        while (x <= endX) {
            val y = centerY + amplitude * sin((x - startX) * frequency + offset)
            path.lineTo(x, y)
            x += 1f
        }

        canvas.drawPath(path, paint)

        offset += 0.1f
        postInvalidateOnAnimation()
    }
}