package com.pettagam.player.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import com.google.android.material.color.MaterialColors
import kotlin.math.min

/** A donut split into coloured arcs, with a value and a label in the middle. The arcs sweep in. */
class DonutView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private val density = resources.displayMetrics.density
    private val stroke = 14f * density
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = stroke
        strokeCap = Paint.Cap.BUTT
    }
    private val value = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
        textSize = 15f * resources.displayMetrics.scaledDensity
    }
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 10f * resources.displayMetrics.scaledDensity
    }
    private val oval = RectF()
    private var fractions = FloatArray(0)
    private var colors = IntArray(0)
    private var center = ""
    private var caption = ""
    private var sweep = 1f

    init {
        value.color = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface, 0xFF1D1B20.toInt())
        label.color = MaterialColors.getColor(this, android.R.attr.textColorSecondary, 0xFF5F5B66.toInt())
    }

    fun set(fractions: FloatArray, colors: IntArray, center: String, caption: String) {
        this.fractions = fractions
        this.colors = colors
        this.center = center
        this.caption = caption
        contentDescription = "$center $caption"
        android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 600L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                sweep = it.animatedValue as Float
                invalidate()
            }
        }.start()
    }

    override fun onDraw(canvas: Canvas) {
        val size = min(width, height).toFloat()
        val half = stroke / 2f
        oval.set((width - size) / 2f + half, (height - size) / 2f + half, (width + size) / 2f - half, (height + size) / 2f - half)
        val gapDeg = if (fractions.size > 1) 1.5f else 0f
        var start = -90f
        for (i in fractions.indices) {
            val full = 360f * fractions[i]
            val draw = (full - gapDeg).coerceAtLeast(0.5f) * sweep
            arc.color = colors[i % colors.size]
            canvas.drawArc(oval, start * sweep + (-90f) * (1 - sweep), draw, false, arc)
            start += full
        }
        val cy = height / 2f
        canvas.drawText(center, width / 2f, cy + value.textSize * 0.2f, value)
        canvas.drawText(caption, width / 2f, cy + value.textSize * 0.2f + label.textSize * 1.4f, label)
    }
}
