package com.pettagam.player.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import java.util.Locale
import kotlin.math.min

/**
 * A document icon with the file's extension on it, drawn the way each desktop system does:
 * Windows (page with a folded corner and a coloured label), macOS (rounded page, coloured
 * extension text), GNOME (flat page with a coloured strip) or Material (coloured tile).
 */
class FileTypeIcon @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    var look: Look = Look.MATERIAL
        set(value) {
            field = value
            invalidate()
        }

    var extension: String = ""
        set(value) {
            field = value.uppercase(Locale.US).take(4)
            contentDescription = field
            invalidate()
        }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }
    private val path = Path()
    private val rect = RectF()

    override fun onDraw(canvas: Canvas) {
        // Pages are taller than wide (about 4:5), centred in the view.
        val h = min(height.toFloat(), width * 1.25f)
        val w = h * 0.8f
        val left = (width - w) / 2f
        val top = (height - h) / 2f
        val accent = colorFor(extension)
        when (look) {
            Look.WINDOWS -> drawWindows(canvas, left, top, w, h, accent)
            Look.MAC -> drawMac(canvas, left, top, w, h, accent)
            Look.LINUX -> drawLinux(canvas, left, top, w, h, accent)
            Look.MATERIAL -> drawMaterial(canvas, left, top, w, h, accent)
        }
    }

    private fun drawWindows(c: Canvas, l: Float, t: Float, w: Float, h: Float, accent: Int) {
        val fold = w * 0.3f
        page(l, t, w, h, fold, radius = w * 0.04f)
        fill.color = Color.WHITE
        c.drawPath(path, fill)
        stroke.color = Color.rgb(0xB8, 0xB8, 0xB8)
        stroke.strokeWidth = w * 0.035f
        c.drawPath(path, stroke)
        foldCorner(c, l, t, w, fold, Color.rgb(0xE3, 0xE3, 0xE3))
        // Coloured label across the lower-left, like Windows' file-type badges.
        rect.set(l - w * 0.06f, t + h * 0.56f, l + w * 0.78f, t + h * 0.86f)
        fill.color = accent
        c.drawRoundRect(rect, w * 0.05f, w * 0.05f, fill)
        label(c, rect, Color.WHITE, 0.62f)
    }

    private fun drawMac(c: Canvas, l: Float, t: Float, w: Float, h: Float, accent: Int) {
        val fold = w * 0.28f
        page(l, t, w, h, fold, radius = w * 0.1f)
        fill.color = Color.rgb(0xFA, 0xFA, 0xFA)
        c.drawPath(path, fill)
        stroke.color = Color.rgb(0xCF, 0xCF, 0xD4)
        stroke.strokeWidth = w * 0.03f
        c.drawPath(path, stroke)
        foldCorner(c, l, t, w, fold, Color.rgb(0xE6, 0xE6, 0xEB))
        // macOS prints the extension in bold, coloured letters near the bottom.
        rect.set(l, t + h * 0.6f, l + w, t + h * 0.9f)
        label(c, rect, accent, 0.58f)
    }

    private fun drawLinux(c: Canvas, l: Float, t: Float, w: Float, h: Float, accent: Int) {
        rect.set(l, t, l + w, t + h)
        val r = w * 0.1f
        fill.color = Color.rgb(0xF6, 0xF5, 0xF4)
        c.drawRoundRect(rect, r, r, fill)
        stroke.color = Color.rgb(0xC0, 0xBF, 0xBC)
        stroke.strokeWidth = w * 0.03f
        c.drawRoundRect(rect, r, r, stroke)
        // Flat coloured strip at the bottom, in the style of GNOME's icon themes.
        c.save()
        c.clipRect(l, t + h * 0.62f, l + w, t + h)
        fill.color = accent
        c.drawRoundRect(rect, r, r, fill)
        c.restore()
        rect.set(l, t + h * 0.62f, l + w, t + h)
        label(c, rect, Color.WHITE, 0.5f)
        // Three short "text lines" on the page.
        fill.color = Color.rgb(0xD5, 0xD3, 0xCF)
        for (i in 0..2) {
            val y = t + h * (0.18f + i * 0.13f)
            c.drawRoundRect(l + w * 0.18f, y, l + w * (if (i == 2) 0.6f else 0.82f), y + h * 0.055f, h * 0.03f, h * 0.03f, fill)
        }
    }

    private fun drawMaterial(c: Canvas, l: Float, t: Float, w: Float, h: Float, accent: Int) {
        rect.set(l, t + h * 0.1f, l + w, t + h * 0.9f)
        fill.color = accent
        c.drawRoundRect(rect, w * 0.18f, w * 0.18f, fill)
        label(c, rect, Color.WHITE, 0.32f)
    }

    /** Page outline with the top-right corner cut off for the fold. */
    private fun page(l: Float, t: Float, w: Float, h: Float, fold: Float, radius: Float) {
        path.reset()
        path.moveTo(l + radius, t)
        path.lineTo(l + w - fold, t)
        path.lineTo(l + w, t + fold)
        path.lineTo(l + w, t + h - radius)
        path.quadTo(l + w, t + h, l + w - radius, t + h)
        path.lineTo(l + radius, t + h)
        path.quadTo(l, t + h, l, t + h - radius)
        path.lineTo(l, t + radius)
        path.quadTo(l, t, l + radius, t)
        path.close()
    }

    private fun foldCorner(c: Canvas, l: Float, t: Float, w: Float, fold: Float, color: Int) {
        val corner = Path().apply {
            moveTo(l + w - fold, t)
            lineTo(l + w - fold, t + fold * 0.85f)
            quadTo(l + w - fold, t + fold, l + w - fold * 0.85f, t + fold)
            lineTo(l + w, t + fold)
            close()
        }
        fill.color = color
        c.drawPath(corner, fill)
    }

    /** The extension, sized to fit [area]. */
    private fun label(c: Canvas, area: RectF, color: Int, heightShare: Float) {
        if (extension.isEmpty()) return
        text.color = color
        text.textSize = area.height() * heightShare
        val maxWidth = area.width() * 0.86f
        val measured = text.measureText(extension)
        if (measured > maxWidth) text.textSize *= maxWidth / measured
        val baseline = area.centerY() - (text.descent() + text.ascent()) / 2f
        c.drawText(extension, area.centerX(), baseline, text)
    }

    companion object {
        /** One colour per kind of file, the same in every look. */
        fun colorFor(extension: String): Int = when (extension.lowercase(Locale.US)) {
            "mp4", "m4v" -> Color.rgb(0x2B, 0x7D, 0xE9)
            "mkv" -> Color.rgb(0x7B, 0x4F, 0xD6)
            "avi" -> Color.rgb(0xE8, 0x73, 0x1C)
            "webm" -> Color.rgb(0x1F, 0xA4, 0x63)
            "mov" -> Color.rgb(0x5B, 0x6B, 0x7F)
            "flv" -> Color.rgb(0xD9, 0x43, 0x3B)
            "3gp" -> Color.rgb(0x14, 0xA3, 0xB8)
            "ts", "m2ts", "mts" -> Color.rgb(0xB0, 0x3A, 0x9C)
            "wmv" -> Color.rgb(0x00, 0x78, 0xD4)
            "m4a", "mp3", "aac", "opus", "ogg", "flac", "wav" -> Color.rgb(0xE0, 0x45, 0x7B)
            else -> Color.rgb(0x5F, 0x6B, 0x7A)
        }
    }
}
