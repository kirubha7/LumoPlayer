package com.pettagam.player.data

import android.content.Context

/** Reads the videos and applies the user's filters, the same way for every screen. */
object LibraryLoader {

    class Loaded(val all: List<Video>, val visible: List<Video>, val extras: VideoExtras)

    /** Call on a background thread. */
    fun load(context: Context, settings: ViewSettings): Loaded {
        val app = context.applicationContext
        val all = VideoRepository.loadVideos(app)
        val noMedia = if (settings.recognizeNoMedia) Library.findNoMediaDirs(all) else emptySet()
        val visible = Library.filter(all, settings.showHidden, settings.showAndroidFolder, noMedia)
        val history = Prefs.watchHistory(app)
        val extras = VideoExtras(
            Prefs.allPositions(app),
            history.lastPlayed,
            history.finished,
            FrameRates.cached(app, visible),
        )
        return Loaded(all, visible, extras)
    }
}
