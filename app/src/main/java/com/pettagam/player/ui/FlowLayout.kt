package com.pettagam.player.ui

import android.content.Context
import android.util.AttributeSet
import android.view.ViewGroup

/** Lays children out left to right and wraps to a new line when a row is full (used for the info chips). */
class FlowLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : ViewGroup(context, attrs) {

    private val gap = (6 * resources.displayMetrics.density).toInt()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxWidth = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        var x = 0
        var y = 0
        var rowHeight = 0
        var widest = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            measureChild(child, widthMeasureSpec, heightMeasureSpec)
            val w = child.measuredWidth
            if (x > 0 && x + w > maxWidth) {
                x = 0
                y += rowHeight + gap
                rowHeight = 0
            }
            x += w + gap
            widest = maxOf(widest, x - gap)
            rowHeight = maxOf(rowHeight, child.measuredHeight)
        }
        val height = if (rowHeight == 0) 0 else y + rowHeight
        setMeasuredDimension(
            resolveSize(widest + paddingLeft + paddingRight, widthMeasureSpec),
            resolveSize(height + paddingTop + paddingBottom, heightMeasureSpec),
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val maxWidth = r - l - paddingLeft - paddingRight
        var x = 0
        var y = 0
        var rowHeight = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child.visibility == GONE) continue
            val w = child.measuredWidth
            if (x > 0 && x + w > maxWidth) {
                x = 0
                y += rowHeight + gap
                rowHeight = 0
            }
            child.layout(paddingLeft + x, paddingTop + y, paddingLeft + x + w, paddingTop + y + child.measuredHeight)
            x += w + gap
            rowHeight = maxOf(rowHeight, child.measuredHeight)
        }
    }
}
