package com.pettagam.player.settings

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.pettagam.player.R
import com.pettagam.player.ui.ViewSettingsDialog
import com.pettagam.player.data.Prefs
import com.pettagam.player.download.DownloadEngine
import com.pettagam.player.ui.AppChrome
import com.pettagam.player.ui.AppTheme
import com.pettagam.player.ui.Look
import kotlinx.coroutines.launch

/** One page of settings. Every row here changes a real setting the player or downloader reads. */
class SettingsPageActivity : AppCompatActivity() {

    private lateinit var rows: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        AppTheme.apply(this)
        super.onCreate(savedInstanceState)
        AppChrome.edgeToEdge(this)
        setContentView(R.layout.activity_settings_page)
        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.setNavigationOnClickListener { finish() }

        val header = findViewById<View>(R.id.header)
        val scroll = findViewById<View>(R.id.scroll)
        val headerBottom = header.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.root)) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(bars.left, 0, bars.right, 0)
            header.setPadding(0, bars.top, 0, headerBottom)
            scroll.setPadding(0, 0, 0, bars.bottom)
            insets
        }

        rows = findViewById(R.id.settingsRows)
        build()
    }

    private fun build() {
        rows.removeAllViews()
        when (intent.getStringExtra(EXTRA_PAGE)) {
            PAGE_DOWNLOADS -> downloads()
            PAGE_APPEARANCE -> appearance()
            PAGE_ABOUT -> about()
            else -> video()
        }
    }

    // ---------------------------------------------------------------- pages

    private fun video() {
        supportActionBar?.setTitle(R.string.settings_video)
        switch(R.string.set_resume, R.string.set_resume_summary, Prefs.resumePlayback(this)) { Prefs.setResumePlayback(this, it) }
        val fits = listOf(R.string.resize_fit, R.string.resize_stretch, R.string.resize_crop).map(::getString)
        choice(R.string.set_screen_fit, R.string.set_screen_fit_summary, fits, Prefs.resizeMode(this).coerceIn(0, fits.size - 1)) {
            Prefs.setResizeMode(this, it)
        }
        val sizes = listOf(R.string.size_small, R.string.size_normal, R.string.size_large, R.string.size_extra_large).map(::getString)
        choice(R.string.subtitle_size, 0, sizes, Prefs.subtitleSize(this).coerceIn(0, sizes.size - 1)) {
            Prefs.setSubtitleSize(this, it)
        }
        val steps = listOf(5, 10, 15, 30)
        choice(
            R.string.set_double_tap, R.string.set_double_tap_summary,
            steps.map { getString(R.string.set_seconds, it) },
            steps.indexOf(Prefs.seekStepSeconds(this)).coerceAtLeast(0),
        ) { Prefs.setSeekStepSeconds(this, steps[it]) }
        switch(R.string.set_software_decoder, R.string.set_software_summary, Prefs.softwareDecoder(this)) { Prefs.setSoftwareDecoder(this, it) }
        switch(R.string.auto_pip, R.string.set_pip_summary, Prefs.autoPip(this)) { Prefs.setAutoPip(this, it) }
    }

    private fun downloads() {
        supportActionBar?.setTitle(R.string.settings_downloads)
        switch(R.string.download_wifi_only, R.string.set_wifi_summary, DownloadEngine.wifiOnly(this)) { DownloadEngine.setWifiOnly(this, it) }
        val heights = listOf(0, 2160, 1440, 1080, 720, 480, 360)
        val labels = heights.map { h ->
            when {
                h == 0 -> getString(R.string.quality_best)
                h >= 2160 -> "4K"
                h >= 1440 -> "2K"
                else -> "${h}p"
            }
        }
        choice(R.string.set_default_quality, R.string.set_default_quality_summary, labels, heights.indexOf(Prefs.defaultQuality(this)).coerceAtLeast(0)) {
            Prefs.setDefaultQuality(this, heights[it])
        }
        switch(R.string.set_offer_copied, R.string.set_offer_copied_summary, Prefs.offerCopiedLinks(this)) { Prefs.setOfferCopiedLinks(this, it) }
        info(R.string.set_save_to, getString(R.string.set_save_to_summary))
        val engine = DownloadEngine.engineVersion(this)
        action(R.string.download_update_engine, engine?.let { getString(R.string.set_engine_version, it) }) { updateDownloader() }
    }

    private fun appearance() {
        supportActionBar?.setTitle(R.string.settings_appearance)
        val looks = Look.entries
        val current = AppTheme.look(this)
        val row = action(R.string.theme, getString(current.description)) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.theme)
                .setSingleChoiceItems(looks.map { getString(it.label) }.toTypedArray(), looks.indexOf(current)) { dialog, which ->
                    dialog.dismiss()
                    if (looks[which] != current) {
                        AppTheme.setLook(this, looks[which])
                        recreate()
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        row.findViewById<TextView>(R.id.settingValue).apply {
            text = getString(current.label)
            visibility = View.VISIBLE
        }
        row.findViewById<View>(R.id.settingChevron).visibility = View.GONE
        action(R.string.view_settings, getString(R.string.set_view_summary)) {
            // Saved by the dialog itself; the library picks it up when it is next shown.
            ViewSettingsDialog.show(this) { }
        }
    }

    private fun about() {
        supportActionBar?.setTitle(R.string.settings_about)
        val version = try {
            packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
        } catch (_: Exception) {
            ""
        }
        info(R.string.app_name, getString(R.string.set_version, version))
        action(R.string.set_website, "kirubha7.github.io/Pettagam") { open("https://kirubha7.github.io/Pettagam/") }
        action(R.string.set_privacy, null) { open("https://kirubha7.github.io/Pettagam/privacy.html") }
        action(R.string.set_terms, null) { open("https://kirubha7.github.io/Pettagam/terms.html") }
        action(R.string.set_source, "github.com/kirubha7/Pettagam") { open("https://github.com/kirubha7/Pettagam") }
        info(R.string.set_licence, getString(R.string.set_licence_summary))
    }

    private fun updateDownloader() {
        toast(getString(R.string.download_updating))
        lifecycleScope.launch {
            try {
                val version = DownloadEngine.updateEngine(this@SettingsPageActivity)
                toast(
                    if (version != null) getString(R.string.download_updated, version)
                    else getString(R.string.download_up_to_date, DownloadEngine.engineVersion(this@SettingsPageActivity).orEmpty())
                )
                build()
            } catch (_: Exception) {
                toast(getString(R.string.download_update_failed))
            }
        }
    }

    // ---------------------------------------------------------------- rows

    private fun row(title: Int, summary: String?): View {
        val view = LayoutInflater.from(this).inflate(R.layout.item_setting_row, rows, false)
        view.findViewById<TextView>(R.id.settingTitle).setText(title)
        view.findViewById<TextView>(R.id.settingSummary).apply {
            text = summary
            visibility = if (summary.isNullOrEmpty()) View.GONE else View.VISIBLE
        }
        rows.addView(view)
        return view
    }

    private fun switch(title: Int, summary: Int, checked: Boolean, onChange: (Boolean) -> Unit) {
        val view = row(title, if (summary != 0) getString(summary) else null)
        val toggle = view.findViewById<MaterialSwitch>(R.id.settingSwitch)
        toggle.visibility = View.VISIBLE
        toggle.isChecked = checked
        view.setOnClickListener {
            toggle.isChecked = !toggle.isChecked
            onChange(toggle.isChecked)
        }
    }

    private fun choice(title: Int, summary: Int, labels: List<String>, selected: Int, onPick: (Int) -> Unit) {
        val view = row(title, if (summary != 0) getString(summary) else null)
        val value = view.findViewById<TextView>(R.id.settingValue)
        value.visibility = View.VISIBLE
        value.text = labels[selected]
        var current = selected
        view.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(title)
                .setSingleChoiceItems(labels.toTypedArray(), current) { dialog, which ->
                    current = which
                    value.text = labels[which]
                    onPick(which)
                    dialog.dismiss()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun action(title: Int, summary: String?, onClick: () -> Unit): View {
        val view = row(title, summary)
        view.findViewById<View>(R.id.settingChevron).visibility = View.VISIBLE
        view.setOnClickListener { onClick() }
        return view
    }

    private fun info(title: Int, summary: String) {
        row(title, summary).isClickable = false
    }

    private fun open(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
            toast(url)
        }
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    companion object {
        const val EXTRA_PAGE = "page"
        const val PAGE_VIDEO = "video"
        const val PAGE_DOWNLOADS = "downloads"
        const val PAGE_APPEARANCE = "appearance"
        const val PAGE_ABOUT = "about"
    }
}
