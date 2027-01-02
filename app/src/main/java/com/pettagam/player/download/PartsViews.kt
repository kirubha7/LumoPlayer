package com.pettagam.player.download

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import androidx.core.graphics.ColorUtils
import com.google.android.material.color.MaterialColors
import com.pettagam.player.R
import kotlin.math.ceil
import kotlin.math.min

private fun View.accent() = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary, 0xFF6E1B2E.toInt())
private fun View.trackColor() = context.getColor(R.color.chip_background)

/** The row's thin progress bar, split into one short segment per part. */
class PartsBar @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private val track = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val gap = 2f * resources.displayMetrics.density
    private var fractions = FloatArray(0)

    init {
        track.color = trackColor()
        fill.color = accent()
    }

    private var animator: android.animation.ValueAnimator? = null

    /** Moves each segment to its new level over half a second, so progress flows between updates. */
    fun set(parts: List<PartProgress>) {
        val target = FloatArray(parts.size) { parts[it].fraction }
        contentDescription = parts.joinToString { "${(it.fraction * 100).toInt()}%" }
        val from = if (fractions.size == target.size) fractions.copyOf() else target
        animator?.cancel()
        animator = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 500L
            addUpdateListener { a ->
                val t = a.animatedValue as Float
                fractions = FloatArray(target.size) { i -> from[i] + (target[i] - from[i]) * t }
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val n = fractions.size
        if (n == 0) return
        val h = height.toFloat()
        val r = h / 2f
        val segment = (width - gap * (n - 1)) / n
        for (i in 0 until n) {
            val left = i * (segment + gap)
            rect.set(left, 0f, left + segment, h)
            canvas.drawRoundRect(rect, r, r, track)
            if (fractions[i] > 0f) {
                rect.set(left, 0f, left + segment * fractions[i], h)
                canvas.drawRoundRect(rect, r, r, fill)
            }
        }
    }
}

/** The whole file as a grid of blocks: downloaded, being received, or still waiting. */
class FileMapView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val density = resources.displayMetrics.density
    private val gap = 3f * density
    private val maxCell = 16f * density
    private var blocks = FloatArray(0)

    val doneColor get() = accent()
    val partialColor get() = ColorUtils.setAlphaComponent(accent(), 0x66)
    val waitingColor get() = trackColor()

    fun set(blocks: FloatArray) {
        val resize = blocks.size != this.blocks.size
        this.blocks = blocks
        if (resize) requestLayout()
        invalidate()
    }

    private fun columns(n: Int) = min(16, n.coerceAtLeast(1))

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val cols = columns(blocks.size)
        val cell = min(maxCell, (width - gap * (cols - 1)) / cols)
        val rows = ceil(blocks.size / cols.toFloat()).toInt().coerceAtLeast(1)
        setMeasuredDimension(width, (rows * cell + (rows - 1) * gap).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val cols = columns(blocks.size)
        val cell = min(maxCell, (width - gap * (cols - 1)) / cols)
        val r = 3f * density
        for ((i, f) in blocks.withIndex()) {
            val x = (i % cols) * (cell + gap)
            val y = (i / cols) * (cell + gap)
            paint.color = when {
                f >= 0.999f -> doneColor
                f > 0f -> partialColor
                else -> waitingColor
            }
            rect.set(x, y, x + cell, y + cell)
            canvas.drawRoundRect(rect, r, r, paint)
        }
    }
}

/** A small ring with the percentage inside, for one part. */
class PartRing @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    private val density = resources.displayMetrics.density
    private val stroke = 4f * density
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = stroke }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = stroke
        strokeCap = Paint.Cap.ROUND
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
        textSize = 10f * resources.displayMetrics.scaledDensity
    }
    private val oval = RectF()
    private var fraction = 0f

    init {
        track.color = trackColor()
        text.color = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface, 0xFF1D1B20.toInt())
    }

    private var animator: android.animation.ValueAnimator? = null
    private var target = -1f

    /** Sweeps the ring to its new level, so it moves smoothly between updates. */
    fun set(fraction: Float) {
        val next = fraction.coerceIn(0f, 1f)
        if (next == target) return
        val from = if (target < 0f) next else this.fraction
        target = next
        arc.color = if (next >= 0.999f) context.getColor(R.color.size_small) else accent()
        contentDescription = "${(next * 100).toInt()}%"
        animator?.cancel()
        animator = android.animation.ValueAnimator.ofFloat(from, next).apply {
            duration = 500L
            addUpdateListener {
                this@PartRing.fraction = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val size = min(width, height).toFloat()
        val half = stroke / 2f
        oval.set((width - size) / 2f + half, (height - size) / 2f + half, (width + size) / 2f - half, (height + size) / 2f - half)
        canvas.drawArc(oval, 0f, 360f, false, track)
        if (fraction > 0f) canvas.drawArc(oval, -90f, 360f * fraction, false, arc)
        val label = "${(fraction * 100).toInt()}%"
        canvas.drawText(label, width / 2f, height / 2f - (text.descent() + text.ascent()) / 2f, text)
    }
}
