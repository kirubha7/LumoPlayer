package com.lumo.player.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.content.ContextCompat
import kotlin.math.roundToInt

/**
 * The brightness / volume bar shown while swiping: a rounded card with the percentage,
 * a vertical bar that fills smoothly, and an icon that changes with the level.
 * It fades and pops in when a swipe starts and fades out shortly after it ends.
 */
class LevelIndicator @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val density = resources.displayMetrics.density

    private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 0, 0, 0) }
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(70, 255, 255, 255) }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        textSize = 14f * density
        typeface = Typeface.DEFAULT_BOLD
    }

    private val card = RectF()
    private val track = RectF()
    private val fill = RectF()

    /** Level actually drawn; glides towards [target]. */
    private var shown = 0f
    private var target = 0f
    private var icons: List<Int> = emptyList()
    private var icon: Drawable? = null
    private var iconRes = 0
    private var iconPop = 1f

    private var levelAnimator: ValueAnimator? = null
    private val hideRunnable = Runnable {
        animate().alpha(0f).scaleX(0.9f).scaleY(0.9f).setDuration(220L).withEndAction {
            visibility = GONE
        }.start()
    }

    init {
        visibility = GONE
        alpha = 0f
    }

    /** Icons from lowest to highest level; the first one is used at 0%. */
    fun setIcons(vararg resIds: Int) {
        icons = resIds.toList()
    }

    /** Shows the indicator (if hidden) and moves the bar to [fraction] (0..1). */
    fun show(fraction: Float) {
        removeCallbacks(hideRunnable)
        if (visibility != VISIBLE || alpha < 1f) {
            if (visibility != VISIBLE) {
                visibility = VISIBLE
                shown = fraction // appear at the right level instead of sliding up from 0
                scaleX = 0.85f
                scaleY = 0.85f
            }
            animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(160L)
                .setInterpolator(DecelerateInterpolator()).withEndAction(null).start()
        }
        target = fraction.coerceIn(0f, 1f)
        updateIcon()

        levelAnimator?.cancel()
        levelAnimator = ValueAnimator.ofFloat(shown, target).apply {
            duration = 140L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                shown = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    /** Fades the indicator out after a short pause. */
    fun hideSoon(delayMs: Long = 700L) {
        removeCallbacks(hideRunnable)
        postDelayed(hideRunnable, delayMs)
    }

    fun hideNow() {
        removeCallbacks(hideRunnable)
        levelAnimator?.cancel()
        animate().cancel()
        alpha = 0f
        visibility = GONE
    }

    private fun updateIcon() {
        if (icons.isEmpty()) return
        val index = when {
            target <= 0f -> 0
            icons.size == 1 -> 0
            else -> 1 + ((target * (icons.size - 1)).toInt()).coerceAtMost(icons.size - 2)
        }
        val res = icons[index]
        if (res != iconRes) {
            iconRes = res
            icon = ContextCompat.getDrawable(context, res)?.mutate()
            // A little bounce whenever the icon changes (for example volume to mute).
            ValueAnimator.ofFloat(1.35f, 1f).apply {
                duration = 220L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    iconPop = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val radius = w / 2f
        card.set(0f, 0f, w, h)
        canvas.drawRoundRect(card, radius, radius, cardPaint)

        // Percentage at the top.
        val textTop = 14f * density
        canvas.drawText("${(target * 100f).roundToInt()}", w / 2f, textTop - textPaint.ascent(), textPaint)

        // Icon at the bottom.
        val iconSize = 24f * density
        val iconBottom = h - 14f * density
        val iconTop = iconBottom - iconSize
        icon?.let {
            val s = iconSize * iconPop
            val cx = w / 2f
            val cy = (iconTop + iconBottom) / 2f
            it.setBounds((cx - s / 2f).toInt(), (cy - s / 2f).toInt(), (cx + s / 2f).toInt(), (cy + s / 2f).toInt())
            it.draw(canvas)
        }

        // Bar in between, filling from the bottom.
        val barWidth = 8f * density
        val barTop = textTop - textPaint.ascent() + textPaint.descent() + 12f * density
        val barBottom = iconTop - 12f * density
        if (barBottom <= barTop) return
        track.set(w / 2f - barWidth / 2f, barTop, w / 2f + barWidth / 2f, barBottom)
        canvas.drawRoundRect(track, barWidth / 2f, barWidth / 2f, trackPaint)
        val filledTop = barBottom - (barBottom - barTop) * shown.coerceIn(0f, 1f)
        if (barBottom - filledTop > 0.5f) {
            fill.set(track.left, filledTop, track.right, barBottom)
            canvas.drawRoundRect(fill, barWidth / 2f, barWidth / 2f, fillPaint)
        }
    }
}
