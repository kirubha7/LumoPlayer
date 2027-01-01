package com.lumo.player.download

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import com.google.android.material.color.MaterialColors

/**
 * Internet Download Manager-style bar: the whole file from start to end, with each piece filled
 * from its start as it downloads, and thin lines where one connection's part ends and the next begins.
 */
class SegmentBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val track = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val divider = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val density = resources.displayMetrics.density

    private var pieces: FloatArray = FloatArray(0)
    /** Where parts end, as fractions of the file (0..1), excluding the final 1.0. */
    private var boundaries: FloatArray = FloatArray(0)

    init {
        track.color = MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurfaceContainerHighest, 0x33808080)
        fill.color = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary, 0xFF2962FF.toInt())
        divider.color = MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurface, 0xFFFFFFFF.toInt())
        divider.strokeWidth = 2f * density
    }

    fun set(pieces: FloatArray, parts: List<PartProgress>) {
        this.pieces = pieces
        val total = parts.sumOf { it.total }.toFloat()
        var running = 0L
        boundaries = FloatArray((parts.size - 1).coerceAtLeast(0)) { i ->
            running += parts[i].total
            if (total > 0f) running / total else 0f
        }
        contentDescription = parts.joinToString { "${(it.fraction * 100).toInt()}%" }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val r = h / 2f
        rect.set(0f, 0f, w, h)
        canvas.drawRoundRect(rect, r, r, track)
        if (pieces.isNotEmpty()) {
            canvas.save()
            // Clip to the rounded track so filled ends stay rounded.
            val clip = android.graphics.Path().apply { addRoundRect(rect, r, r, android.graphics.Path.Direction.CW) }
            canvas.clipPath(clip)
            val slice = w / pieces.size
            for ((i, f) in pieces.withIndex()) {
                if (f <= 0f) continue
                val left = i * slice
                canvas.drawRect(left, 0f, left + slice * f.coerceIn(0f, 1f), h, fill)
            }
            canvas.restore()
        }
        for (b in boundaries) {
            val x = b * w
            canvas.drawLine(x, 0f, x, h, divider)
        }
    }
}
