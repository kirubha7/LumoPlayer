package com.pettagam.player.ui

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import android.widget.ImageView
import com.pettagam.player.data.Video
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Loads video thumbnails off the main thread and keeps recent ones in memory. */
object ThumbnailLoader {

    private val dispatcher = Executors.newFixedThreadPool(3).asCoroutineDispatcher()

    // About 24 MB of thumbnails.
    private val cache = object : LruCache<Long, Bitmap>(24 * 1024) {
        override fun sizeOf(key: Long, value: Bitmap): Int = value.byteCount / 1024
    }

    fun load(scope: CoroutineScope, view: ImageView, video: Video) {
        view.tag = video.id
        val cached = cache.get(video.id)
        if (cached != null) {
            view.setImageBitmap(cached)
            return
        }
        view.setImageDrawable(null)
        val appContext = view.context.applicationContext
        scope.launch {
            val bitmap = withContext(dispatcher) {
                try {
                    decode(appContext, video)
                } catch (e: Exception) {
                    null
                }
            }
            if (bitmap != null) {
                cache.put(video.id, bitmap)
                // The row may have been recycled for another video while we were decoding.
                if (view.tag == video.id) view.setImageBitmap(bitmap)
            }
        }
    }

    private fun decode(context: Context, video: Video): Bitmap? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            context.contentResolver.loadThumbnail(video.uri, Size(384, 216), null)
        } else {
            @Suppress("DEPRECATION")
            MediaStore.Video.Thumbnails.getThumbnail(
                context.contentResolver,
                video.id,
                MediaStore.Video.Thumbnails.MINI_KIND,
                null,
            )
        }
}
