package com.pettagam.player.ui

import android.content.Context
import android.content.res.ColorStateList
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.color.MaterialColors
import com.pettagam.player.R

/**
 * The bottom bar: Home, Downloads, Storage and Settings. Every tab shows its name under its icon;
 * the selected one gets a soft pill behind the icon and a bold name. Downloads can carry a count.
 */
class BottomTabs @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    LinearLayout(context, attrs) {

    enum class Tab(val icon: Int, val label: Int) {
        HOME(R.drawable.ic_home, R.string.tab_home),
        DOWNLOADS(R.drawable.ic_download, R.string.tab_downloads),
        STORAGE(R.drawable.ic_pie, R.string.tab_storage),
        SETTINGS(R.drawable.ic_settings, R.string.tab_settings),
    }

    private class Cell(val root: LinearLayout, val pill: FrameLayout, val icon: ImageView, val label: TextView, val badge: TextView)

    var onSelect: ((Tab) -> Unit)? = null
    var selected: Tab = Tab.HOME
        private set
    private val cells = HashMap<Tab, Cell>()

    init {
        orientation = HORIZONTAL
        clipChildren = false
        clipToPadding = false
        for (tab in Tab.entries) addCell(tab)
        select(Tab.HOME)
    }

    private fun addCell(tab: Tab) {
        val root = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            clipChildren = false
            clipToPadding = false
            isClickable = true
            isFocusable = true
            contentDescription = context.getString(tab.label)
            setOnClickListener { if (tab != selected) onSelect?.invoke(tab) }
        }
        val pill = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
        }
        val icon = ImageView(context).apply {
            setImageResource(tab.icon)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        pill.addView(icon, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
        val badge = TextView(context).apply {
            setBackgroundResource(R.drawable.bg_tab_badge)
            setTextColor(0xFFFFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
            minWidth = dp(16)
            setPadding(dp(3), 0, dp(3), 0)
            visibility = GONE
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        // Top-right of the icon, inside the pill, so nothing can cut it off.
        pill.addView(badge, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, dp(16), Gravity.TOP or Gravity.END).apply {
            topMargin = -dp(2)
            marginEnd = dp(6)
        })
        root.addView(pill, LayoutParams(dp(58), dp(30)))
        val label = TextView(context).apply {
            setText(tab.label)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            maxLines = 1
        }
        root.addView(label, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(3) })
        addView(root, LayoutParams(0, dp(64), 1f))
        cells[tab] = Cell(root, pill, icon, label, badge)
    }

    fun select(tab: Tab, @Suppress("UNUSED_PARAMETER") animate: Boolean = true) {
        selected = tab
        val idle = context.getColor(R.color.tabs_icon)
        val active = context.getColor(R.color.tab_selected)
        val onSurface = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface, active)
        for ((t, cell) in cells) {
            val on = t == tab
            cell.pill.setBackgroundResource(if (on) R.drawable.bg_tab_pill else 0)
            cell.icon.imageTintList = ColorStateList.valueOf(if (on) active else idle)
            cell.label.setTextColor(if (on) onSurface else idle)
            cell.label.setTypeface(null, if (on) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            cell.root.isSelected = on
        }
    }

    /** Shows a small count on the Downloads tab while downloads are queued or running. */
    fun setDownloadCount(count: Int) {
        val cell = cells[Tab.DOWNLOADS] ?: return
        cell.badge.visibility = if (count > 0) VISIBLE else GONE
        cell.badge.text = if (count > 9) "9+" else count.toString()
        cell.root.contentDescription = if (count > 0) {
            "${context.getString(R.string.tab_downloads)} ($count)"
        } else {
            context.getString(R.string.tab_downloads)
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
