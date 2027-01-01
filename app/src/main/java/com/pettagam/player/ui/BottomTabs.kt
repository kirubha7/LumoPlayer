package com.pettagam.player.ui

import android.content.Context
import android.content.res.ColorStateList
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.transition.AutoTransition
import androidx.transition.TransitionManager
import com.pettagam.player.R

/**
 * The floating tab bar: Home, Downloads, Storage. The selected tab grows into a
 * logo-coloured pill with its name; the others show only their icon. Downloads can carry a count.
 */
class BottomTabs @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) :
    LinearLayout(context, attrs) {

    enum class Tab(val icon: Int, val label: Int) {
        HOME(R.drawable.ic_home, R.string.tab_home),
        DOWNLOADS(R.drawable.ic_download, R.string.tab_downloads),
        STORAGE(R.drawable.ic_pie, R.string.tab_storage),
    }

    private class Cell(val root: FrameLayout, val pill: LinearLayout, val icon: ImageView, val label: TextView, val badge: TextView)

    var onSelect: ((Tab) -> Unit)? = null
    var selected: Tab = Tab.HOME
        private set
    private val cells = HashMap<Tab, Cell>()

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        clipChildren = false
        for (tab in Tab.entries) addCell(tab)
        select(Tab.HOME, animate = false)
    }

    private fun addCell(tab: Tab) {
        val root = FrameLayout(context)
        val pill = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(12), 0, dp(14), 0)
        }
        val iconBox = FrameLayout(context)
        val icon = ImageView(context).apply {
            setImageResource(tab.icon)
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        iconBox.addView(icon, FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER))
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
        iconBox.addView(badge, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, dp(16), Gravity.TOP or Gravity.END).apply {
            topMargin = -dp(5)
            marginEnd = -dp(8)
        })
        iconBox.clipChildren = false
        pill.addView(iconBox, LayoutParams(dp(22), dp(22)))
        val label = TextView(context).apply {
            setText(tab.label)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(0xFFFFFFFF.toInt())
            maxLines = 1
        }
        pill.addView(label, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginStart = dp(6) })
        // The badge sticks out past the icon; without these it is cut off at the pill's padding
        // whenever the tab isn't selected (the pill is then only as wide as the icon).
        pill.clipChildren = false
        pill.clipToPadding = false
        root.clipChildren = false
        root.clipToPadding = false
        root.addView(pill, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, dp(42), Gravity.CENTER))
        root.contentDescription = context.getString(tab.label)
        root.isClickable = true
        root.isFocusable = true
        root.setOnClickListener { if (tab != selected) onSelect?.invoke(tab) }
        addView(root, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        cells[tab] = Cell(root, pill, icon, label, badge)
    }

    fun select(tab: Tab, animate: Boolean = true) {
        if (animate && isLaidOut) TransitionManager.beginDelayedTransition(this, AutoTransition().setDuration(180L))
        selected = tab
        val idle = ColorStateList.valueOf(context.getColor(R.color.tabs_icon))
        val white = ColorStateList.valueOf(0xFFFFFFFF.toInt())
        for ((t, cell) in cells) {
            val on = t == tab
            cell.pill.setBackgroundResource(if (on) R.drawable.bg_tab_selected else 0)
            cell.icon.imageTintList = if (on) white else idle
            cell.label.visibility = if (on) View.VISIBLE else View.GONE
            cell.root.isSelected = on
            (cell.root.layoutParams as LayoutParams).weight = if (on) 2.2f else 1f
        }
        requestLayout()
    }

    /** Shows a small count on the Downloads tab while downloads are queued or running. */
    fun setDownloadCount(count: Int) {
        val badge = cells[Tab.DOWNLOADS]?.badge ?: return
        badge.visibility = if (count > 0) VISIBLE else GONE
        badge.text = if (count > 9) "9+" else count.toString()
        cells[Tab.DOWNLOADS]?.root?.contentDescription = if (count > 0) {
            "${context.getString(R.string.tab_downloads)} ($count)"
        } else {
            context.getString(R.string.tab_downloads)
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
