package com.pettagam.player.settings

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.pettagam.player.R
import com.pettagam.player.ui.AppChrome
import com.pettagam.player.ui.AppTheme
import com.pettagam.player.ui.BottomTabs

/** Settings: four groups (Video, Downloads, Appearance, About), each opening its own page. */
class SettingsActivity : AppCompatActivity() {

    private var appliedLook = com.pettagam.player.ui.Look.MATERIAL

    override fun onCreate(savedInstanceState: Bundle?) {
        AppTheme.apply(this)
        appliedLook = AppTheme.look(this)
        super.onCreate(savedInstanceState)
        AppChrome.edgeToEdge(this)
        setContentView(R.layout.activity_settings)
        AppChrome.attach(this, BottomTabs.Tab.SETTINGS, findViewById(R.id.scroll))
        supportActionBar?.setTitle(R.string.tab_settings)

        val cards = findViewById<LinearLayout>(R.id.settingsCards)
        val version = try {
            packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
        } catch (_: Exception) {
            ""
        }
        listOf(
            Card(SettingsPageActivity.PAGE_VIDEO, R.drawable.ic_smart_display, R.string.settings_video, getString(R.string.settings_video_summary)),
            Card(SettingsPageActivity.PAGE_DOWNLOADS, R.drawable.ic_download, R.string.settings_downloads, getString(R.string.settings_downloads_summary)),
            Card(SettingsPageActivity.PAGE_APPEARANCE, R.drawable.ic_palette, R.string.settings_appearance, getString(R.string.settings_appearance_summary)),
            Card(SettingsPageActivity.PAGE_ABOUT, R.drawable.ic_info, R.string.settings_about, getString(R.string.settings_about_summary, version)),
        ).forEach { card ->
            val view = LayoutInflater.from(this).inflate(R.layout.item_settings_card, cards, false)
            view.findViewById<ImageView>(R.id.cardIcon).setImageResource(card.icon)
            view.findViewById<TextView>(R.id.cardTitle).setText(card.title)
            view.findViewById<TextView>(R.id.cardSummary).text = card.summary
            view.setOnClickListener {
                startActivity(Intent(this, SettingsPageActivity::class.java).putExtra(SettingsPageActivity.EXTRA_PAGE, card.page))
            }
            cards.addView(view)
        }
    }

    override fun onStart() {
        super.onStart()
        // The theme may have been changed on the Appearance page.
        if (AppTheme.look(this) != appliedLook) recreate()
    }

    private class Card(val page: String, val icon: Int, val title: Int, val summary: String)
}
