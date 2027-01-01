package com.lumo.player.ui

import android.app.Activity
import android.app.ActivityOptions
import android.content.Intent
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.appbar.MaterialToolbar
import com.lumo.player.DashboardActivity
import com.lumo.player.MainActivity
import com.lumo.player.R
import com.lumo.player.download.DownloadActivity
import com.lumo.player.download.DownloadEngine
import com.lumo.player.download.DownloadTask
import kotlinx.coroutines.launch

/**
 * The frame shared by the main screens: the logo-gradient header under the status bar and the
 * floating tabs above the navigation bar. Switching tabs swaps screens without an animation,
 * and the library (MainActivity) always stays underneath, so Back from another tab returns to it.
 */
object AppChrome {

    /** Before setContentView: draw behind the system bars, with light status bar icons on the gradient. */
    fun edgeToEdge(activity: AppCompatActivity) {
        activity.enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT))
    }

    /**
     * After setContentView. [scrolling] gets bottom padding so its last row clears the tabs.
     * [onLocalTab] handles tabs the current screen can show itself (the library's Home and Videos);
     * return true when handled.
     */
    fun attach(
        activity: AppCompatActivity,
        current: BottomTabs.Tab,
        scrolling: View,
        onLocalTab: ((BottomTabs.Tab) -> Boolean)? = null,
    ): BottomTabs {
        val toolbar = activity.findViewById<MaterialToolbar>(R.id.toolbar)
        activity.setSupportActionBar(toolbar)
        val root: View = activity.findViewById(R.id.root)
        val header: View = activity.findViewById(R.id.header)
        val tabs: BottomTabs = activity.findViewById(R.id.bottomTabs)
        tabs.select(current, animate = false)
        tabs.onSelect = { tab -> if (onLocalTab?.invoke(tab) != true) open(activity, tab) }

        val density = activity.resources.displayMetrics.density
        val headerBottom = header.paddingBottom
        val tabsMargin = (18 * density).toInt()
        val clearance = ((60 + 18 + 14) * density).toInt()
        (scrolling as? ViewGroup)?.clipToPadding = false
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, 0, bars.right, 0)
            header.setPadding(0, bars.top, 0, headerBottom)
            (tabs.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin = tabsMargin + bars.bottom
            tabs.requestLayout()
            // Hide the tabs while the keyboard is open, so they don't sit on top of it.
            tabs.visibility = if (ime.bottom > bars.bottom) View.GONE else View.VISIBLE
            scrolling.setPadding(
                scrolling.paddingLeft,
                scrolling.paddingTop,
                scrolling.paddingRight,
                maxOf(bars.bottom + clearance, ime.bottom),
            )
            insets
        }

        activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
                DownloadEngine.tasks.collect { list ->
                    tabs.setDownloadCount(
                        list.count { it.state == DownloadTask.State.RUNNING || it.state == DownloadTask.State.QUEUED }
                    )
                }
            }
        }
        return tabs
    }

    /** Opens the screen for [tab]. Screens other than the library close as they are left. */
    fun open(activity: Activity, tab: BottomTabs.Tab) {
        val intent = when (tab) {
            BottomTabs.Tab.HOME, BottomTabs.Tab.VIDEOS ->
                Intent(activity, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, tab.name)
            BottomTabs.Tab.DOWNLOADS -> Intent(activity, DownloadActivity::class.java)
            BottomTabs.Tab.STORAGE -> Intent(activity, DashboardActivity::class.java)
        }.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        activity.startActivity(intent, ActivityOptions.makeCustomAnimation(activity, 0, 0).toBundle())
        if (activity !is MainActivity) {
            activity.finish()
            @Suppress("DEPRECATION")
            activity.overridePendingTransition(0, 0)
        }
    }
}
