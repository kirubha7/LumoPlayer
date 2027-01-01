package com.pettagam.player.ui

import android.app.Activity
import android.content.Context
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.annotation.StyleRes
import com.pettagam.player.R

/** The app's look: Android's own (Material), or one modelled on a desktop system. */
enum class Look(@StyleRes val theme: Int, @StringRes val label: Int, @StringRes val description: Int) {
    MATERIAL(R.style.Theme_Lumo, R.string.look_material, R.string.look_material_desc),
    WINDOWS(R.style.Theme_Lumo_Windows, R.string.look_windows, R.string.look_windows_desc),
    MAC(R.style.Theme_Lumo_Mac, R.string.look_mac, R.string.look_mac_desc),
    LINUX(R.style.Theme_Lumo_Linux, R.string.look_linux, R.string.look_linux_desc),
}

object AppTheme {

    private const val PREFS = "settings"
    private const val KEY_LOOK = "look"

    fun look(context: Context): Look {
        val name = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LOOK, null)
        return Look.entries.firstOrNull { it.name == name } ?: Look.MATERIAL
    }

    fun setLook(context: Context, look: Look) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_LOOK, look.name).apply()
    }

    /** Call before super.onCreate() so every view is built with the chosen look. */
    fun apply(activity: Activity) {
        activity.setTheme(look(activity).theme)
    }

    @DrawableRes
    fun folderIcon(look: Look): Int = when (look) {
        Look.WINDOWS -> R.drawable.ic_folder_windows
        Look.MAC -> R.drawable.ic_folder_mac
        Look.LINUX -> R.drawable.ic_folder_linux
        Look.MATERIAL -> R.drawable.ic_folder
    }

    /** Material's folder icon is a single shape tinted with the accent; the desktop ones have their own colours. */
    fun tintFolder(look: Look): Boolean = look == Look.MATERIAL
}
