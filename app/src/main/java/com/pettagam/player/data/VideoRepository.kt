package com.pettagam.player.data

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import java.io.File

/** Reads the list of videos from Android's media index (MediaStore). */
object VideoRepository {

    private fun collection(): Uri =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // Includes SD cards and USB drives, not only internal storage.
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        }

    /** Call from a background thread. */
    fun loadVideos(context: Context): List<Video> {
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DATA,
            MediaStore.Video.Media.BUCKET_ID,
            MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DATE_MODIFIED,
            MediaStore.Video.Media.DATE_ADDED,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.HEIGHT,
        )
        val result = ArrayList<Video>()
        val baseUri = collection()
        val cursor = try {
            context.contentResolver.query(baseUri, projection, null, null, null)
        } catch (e: SecurityException) {
            null
        } ?: return result

        cursor.use { c ->
            val idCol = c.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
            val nameCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
            val dataCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DATA)
            val bucketIdCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.BUCKET_ID)
            val bucketNameCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
            val durationCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
            val sizeCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
            val dateCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_MODIFIED)
            val addedCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
            val widthCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.WIDTH)
            val heightCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.HEIGHT)

            while (c.moveToNext()) {
                val id = c.getLong(idCol)
                val path: String? = c.getString(dataCol)
                val name: String = c.getString(nameCol)
                    ?: path?.substringAfterLast('/')
                    ?: "Video $id"
                val parent: String? = path?.let { File(it).parent }
                val folderId: String = c.getString(bucketIdCol) ?: parent ?: "unknown"
                val folderName: String = c.getString(bucketNameCol)
                    ?: parent?.substringAfterLast('/')?.takeIf { it.isNotEmpty() && it != "0" }
                    ?: "Internal storage"
                result += Video(
                    id = id,
                    uri = ContentUris.withAppendedId(baseUri, id),
                    title = name,
                    path = path,
                    folderId = folderId,
                    folderName = folderName,
                    durationMs = c.getLong(durationCol),
                    sizeBytes = c.getLong(sizeCol),
                    dateModifiedSec = c.getLong(dateCol),
                    dateAddedSec = c.getLong(addedCol).takeIf { it > 0L } ?: c.getLong(dateCol),
                    width = c.getInt(widthCol),
                    height = c.getInt(heightCol),
                )
            }
        }
        return result
    }

    fun groupIntoFolders(videos: List<Video>): List<Folder> =
        videos.groupBy { it.folderId }
            .map { (id, list) ->
                val first = list.first()
                Folder(
                    id = id,
                    name = first.folderName,
                    path = first.path?.let { File(it).parent },
                    videos = list,
                )
            }
            .sortedBy { it.name.lowercase() }
}
