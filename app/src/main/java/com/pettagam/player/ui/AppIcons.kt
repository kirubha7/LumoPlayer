package com.pettagam.player.ui

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import com.pettagam.player.R
import java.util.Locale

/**
 * The app a video folder belongs to, shown as a small icon on the folder. Known folder names
 * (Instagram, WhatsApp, Telegram, InShot…) and app media folders (Android/media/<package>) map to
 * an installed app, whose own icon is used. Camera and Download get plain symbols, and the app's
 * own download folders get the Pettagam icon. Nothing is shown when no app matches.
 */
object AppIcons {

    /** Folder names, lower-case, to the apps that create them. */
    private val byName = mapOf(
        "instagram" to listOf("com.instagram.android"),
        "whatsapp" to listOf("com.whatsapp", "com.whatsapp.w4b"),
        "whatsapp video" to listOf("com.whatsapp", "com.whatsapp.w4b"),
        "whatsapp animated gifs" to listOf("com.whatsapp", "com.whatsapp.w4b"),
        "whatsapp business video" to listOf("com.whatsapp.w4b"),
        "telegram" to listOf("org.telegram.messenger", "org.telegram.messenger.web"),
        "telegram video" to listOf("org.telegram.messenger", "org.telegram.messenger.web"),
        "inshot" to listOf("com.camerasideas.instashot"),
        "snapchat" to listOf("com.snapchat.android"),
        "facebook" to listOf("com.facebook.katana"),
        "messenger" to listOf("com.facebook.orca"),
        "twitter" to listOf("com.twitter.android"),
        "tiktok" to listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill"),
        "sharechat" to listOf("in.mohalla.sharechat"),
        "moj" to listOf("in.mohalla.video"),
        "josh" to listOf("com.eterno.shortvideos"),
        "capcut" to listOf("com.lemon.lvoverseas"),
        "vn" to listOf("com.frontrow.vlog"),
        "signal" to listOf("org.thoughtcrime.securesms"),
        "youcut" to listOf("com.camerasideas.trimmer"),
        "kinemaster" to listOf("com.nexstreaming.app.kinemasterfree"),
        "vita" to listOf("com.vita.editor"),
    )

    /** The packages above, for the manifest's <queries> (Android 11+ hides other apps otherwise). */
    val knownPackages: Set<String> get() = byName.values.flatten().toSet()

    private val cache = HashMap<String, Drawable?>()

    /** The icon for a folder, or null. [name] is its display name and [path] its full path, if known. */
    fun forFolder(context: Context, name: String, path: String?): Drawable? {
        val key = "$name|$path"
        if (cache.containsKey(key)) return cache[key]
        val icon = lookup(context, name.lowercase(Locale.ROOT).trim(), path)
        cache[key] = icon
        return icon
    }

    private fun lookup(context: Context, name: String, path: String?): Drawable? {
        val p = path.orEmpty()
        // Our own downloads (and the old LumoPlayer folder) get our icon.
        // Playlist folders live inside Movies/Pettagam and get the same icon.
        if (name == "pettagam" || name == "lumoplayer" || p.contains("/Pettagam/") || p.endsWith("/Pettagam")) {
            return context.getDrawable(R.mipmap.ic_launcher)
        }
        // Android/media/<package>/… belongs to that app.
        Regex("/Android/media/([A-Za-z0-9_.]+)/").find("$p/")?.let { match ->
            appIcon(context, match.groupValues[1])?.let { return it }
        }
        byName[name]?.forEach { pkg -> appIcon(context, pkg)?.let { return it } }
        if (name == "camera" || p.contains("/DCIM/Camera")) return symbol(context, R.drawable.ic_badge_camera)
        if (name == "download" || name == "downloads") return symbol(context, R.drawable.ic_badge_download)
        return null
    }

    private fun appIcon(context: Context, pkg: String): Drawable? = try {
        context.packageManager.getApplicationIcon(pkg)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    private fun symbol(context: Context, res: Int): Drawable? = context.getDrawable(res)
}
