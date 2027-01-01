package com.lumo.player.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.max
import kotlin.math.min

/**
 * Folders as blocks sized by the space they use (a squarified treemap). Each block shows the
 * folder's name and size when it fits. Tapping a block reports its index.
 */
class TreemapView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    class Block(val label: String, val detail: String, val value: Double, val color: Int)

    var onBlockClick: ((Int) -> Unit)? = null

    private var blocks: List<Block> = emptyList()
    private var rects: List<RectF> = emptyList()
    private val density = resources.displayMetrics.density
    private val gap = 4f * density
    private val radius = 10f * density
    private val pad = 8f * density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val title = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        typeface = Typeface.DEFAULT_BOLD
        textSize = 13f * resources.displayMetrics.scaledDensity
    }
    private val sub = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xE6FFFFFF.toInt()
        textSize = 11.5f * resources.displayMetrics.scaledDensity
    }
    private var pressed = -1

    fun set(blocks: List<Block>) {
        // Kept in the given order (largest first works best), so a tap's index matches the caller's list.
        this.blocks = blocks.map { if (it.value > 0.0) it else Block(it.label, it.detail, 1.0, it.color) }
        contentDescription = this.blocks.joinToString { "${it.label}, ${it.detail}" }
        layoutBlocks()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        layoutBlocks()
    }

    private fun layoutBlocks() {
        if (width == 0 || height == 0 || blocks.isEmpty()) {
            rects = emptyList()
            return
        }
        val total = blocks.sumOf { it.value }
        val area = width.toDouble() * height
        val sizes = blocks.map { it.value / total * area }
        val out = ArrayList<RectF>(sizes.size)
        squarify(sizes, 0, RectF(0f, 0f, width.toFloat(), height.toFloat()), out)
        rects = out
    }

    /** Classic squarified layout: fill rows along the shorter side while the worst aspect ratio improves. */
    private fun squarify(sizes: List<Double>, start: Int, box: RectF, out: MutableList<RectF>) {
        var i = start
        val area = RectF(box)
        while (i < sizes.size) {
            val side = min(area.width(), area.height()).toDouble()
            var end = i + 1
            var best = worst(sizes, i, end, side)
            while (end < sizes.size) {
                val next = worst(sizes, i, end + 1, side)
                if (next > best) break
                best = next
                end++
            }
            val rowSum = (i until end).sumOf { sizes[it] }
            if (area.width() >= area.height()) {
                val w = (rowSum / area.height()).toFloat()
                var y = area.top
                for (k in i until end) {
                    val h = (sizes[k] / w).toFloat()
                    out += RectF(area.left, y, area.left + w, y + h)
                    y += h
                }
                area.left += w
            } else {
                val h = (rowSum / area.width()).toFloat()
                var x = area.left
                for (k in i until end) {
                    val w = (sizes[k] / h).toFloat()
                    out += RectF(x, area.top, x + w, area.top + h)
                    x += w
                }
                area.top += h
            }
            i = end
        }
    }

    private fun worst(sizes: List<Double>, from: Int, to: Int, side: Double): Double {
        var sum = 0.0
        var hi = 0.0
        var lo = Double.MAX_VALUE
        for (k in from until to) {
            sum += sizes[k]
            hi = max(hi, sizes[k])
            lo = min(lo, sizes[k])
        }
        val s2 = side * side
        val sum2 = sum * sum
        return max(s2 * hi / sum2, sum2 / (s2 * lo))
    }

    override fun onDraw(canvas: Canvas) {
        val r = RectF()
        for ((i, rect) in rects.withIndex()) {
            val block = blocks[i]
            r.set(rect.left + gap / 2, rect.top + gap / 2, rect.right - gap / 2, rect.bottom - gap / 2)
            if (r.width() <= 0f || r.height() <= 0f) continue
            fill.color = block.color
            fill.alpha = if (i == pressed) 200 else 255
            canvas.drawRoundRect(r, radius, radius, fill)
            val textWidth = r.width() - pad * 2
            if (textWidth < 18 * density || r.height() < 24 * density) continue
            val name = TextUtils.ellipsize(block.label, title, textWidth, TextUtils.TruncateAt.END).toString()
            canvas.drawText(name, r.left + pad, r.top + pad - title.ascent(), title)
            if (r.height() >= 44 * density) {
                val detail = TextUtils.ellipsize(block.detail, sub, textWidth, TextUtils.TruncateAt.END).toString()
                canvas.drawText(detail, r.left + pad, r.top + pad - title.ascent() + title.descent() + 2 * density - sub.ascent(), sub)
            }
        }
    }

    private fun blockAt(x: Float, y: Float): Int = rects.indexOfFirst { it.contains(x, y) }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pressed = blockAt(event.x, event.y)
                invalidate()
                return pressed >= 0
            }
            MotionEvent.ACTION_UP -> {
                val hit = blockAt(event.x, event.y)
                val was = pressed
                pressed = -1
                invalidate()
                if (hit >= 0 && hit == was) {
                    performClick()
                    onBlockClick?.invoke(hit)
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                pressed = -1
                invalidate()
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }
}
