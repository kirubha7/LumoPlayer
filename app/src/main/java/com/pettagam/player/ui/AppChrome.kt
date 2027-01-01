package com.pettagam.player.ui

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
import com.pettagam.player.DashboardActivity
import com.pettagam.player.MainActivity
import com.pettagam.player.R
import com.pettagam.player.download.DownloadActivity
import com.pettagam.player.download.DownloadEngine
import com.pettagam.player.download.DownloadTask
import kotlinx.coroutines.launch

/**
 * The frame shared by the main screens: the logo-gradient header under the status bar and the
 * bottom bar. Switching tabs swaps screens without an animation,
 * and the library (MainActivity) always stays underneath, so Back from another tab returns to it.
 */
object AppChrome {

    /** Before setContentView: draw behind the system bars, with light status bar icons on the gradient. */
    fun edgeToEdge(activity: AppCompatActivity) {
        activity.enableEdgeToEdge(statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT))
    }

    /**
     * After setContentView. [scrolling] gets bottom padding so its last row clears the tabs.
     * [onLocalTab] handles tabs the current screen can show itself (the library's Home);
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

        val castBar: View? = activity.findViewById(R.id.castBar)
        val density = activity.resources.displayMetrics.density
        val headerBottom = header.paddingBottom
        val barHeight = (64 * density).toInt()
        val clearance = barHeight + (8 * density).toInt()
        val castBarSpace = ((60 + 10) * density).toInt()
        var lastBars = androidx.core.graphics.Insets.NONE
        var lastIme = 0
        fun applyPadding() {
            val extra = if (castBar?.visibility == View.VISIBLE) castBarSpace else 0
            scrolling.setPadding(
                scrolling.paddingLeft,
                scrolling.paddingTop,
                scrolling.paddingRight,
                maxOf(lastBars.bottom + clearance + extra, lastIme),
            )
        }
        (scrolling as? ViewGroup)?.clipToPadding = false
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, 0, bars.right, 0)
            header.setPadding(0, bars.top, 0, headerBottom)
            // The bar reaches the screen's bottom edge; its tabs sit above the navigation bar.
            tabs.setPadding(0, 0, 0, bars.bottom)
            // Hide the tabs while the keyboard is open, so they don't sit on top of it.
            val keyboard = ime.bottom > bars.bottom
            tabs.visibility = if (keyboard) View.GONE else View.VISIBLE
            castBar?.let { bar ->
                // Sits just above the tabs.
                (bar.layoutParams as ViewGroup.MarginLayoutParams).bottomMargin =
                    barHeight + bars.bottom + (10 * density).toInt()
                bar.requestLayout()
                bar.translationY = if (keyboard) bar.height.toFloat() * 3 else 0f
            }
            lastBars = bars
            lastIme = ime.bottom
            applyPadding()
            insets
        }

        // While casting: a small controller above the tabs. Tap it for the full remote.
        if (castBar != null) {
            castBar.findViewById<View>(R.id.castBarThumbFrame).clipToOutline = true
            val title = castBar.findViewById<android.widget.TextView>(R.id.castBarTitle)
            val device = castBar.findViewById<android.widget.TextView>(R.id.castBarDevice)
            val play = castBar.findViewById<android.widget.ImageButton>(R.id.castBarPlay)
            castBar.setOnClickListener {
                activity.startActivity(
                    Intent(activity, com.pettagam.player.player.PlayerActivity::class.java)
                        .putExtra(com.pettagam.player.player.PlayerActivity.EXTRA_CAST_REMOTE, true)
                )
            }
            play.setOnClickListener { com.pettagam.player.cast.CastManager.togglePlay() }
            castBar.findViewById<View>(R.id.castBarClose).setOnClickListener { com.pettagam.player.cast.CastManager.stop() }
            activity.lifecycleScope.launch {
                activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    com.pettagam.player.cast.CastManager.state.collect { cast ->
                        val show = cast != null
                        if ((castBar.visibility == View.VISIBLE) != show) {
                            castBar.visibility = if (show) View.VISIBLE else View.GONE
                            applyPadding()
                        }
                        if (cast != null) {
                            title.text = cast.item.title
                            device.text = cast.error ?: if (cast.starting) {
                                activity.getString(R.string.cast_connecting, cast.device.name)
                            } else {
                                activity.getString(R.string.cast_playing_on, cast.device.name)
                            }
                            val playing = cast.status?.playing == true
                            play.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play_arrow)
                            play.contentDescription = activity.getString(if (playing) R.string.pause else R.string.play)
                            com.pettagam.player.cast.CastThumbs.load(
                                activity.lifecycleScope, castBar.findViewById(R.id.castBarThumb), cast.item.uri,
                            )
                        }
                    }
                }
            }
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
            BottomTabs.Tab.HOME ->
                Intent(activity, MainActivity::class.java).putExtra(MainActivity.EXTRA_TAB, tab.name)
            BottomTabs.Tab.DOWNLOADS -> Intent(activity, DownloadActivity::class.java)
            BottomTabs.Tab.STORAGE -> Intent(activity, DashboardActivity::class.java)
            BottomTabs.Tab.SETTINGS -> Intent(activity, com.pettagam.player.settings.SettingsActivity::class.java)
        }.addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        activity.startActivity(intent, ActivityOptions.makeCustomAnimation(activity, 0, 0).toBundle())
        if (activity !is MainActivity) {
            activity.finish()
            @Suppress("DEPRECATION")
            activity.overridePendingTransition(0, 0)
        }
    }
}
