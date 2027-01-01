package com.pettagam.player.data

import android.net.Uri

/** One video file found on the device. */
data class Video(
    val id: Long,
    val uri: Uri,
    val title: String,
    val path: String?,
    val folderId: String,
    val folderName: String,
    val durationMs: Long,
    val sizeBytes: Long,
    val dateModifiedSec: Long,
    /** When the file arrived on the phone (download, copy, recording). */
    val dateAddedSec: Long,
    val width: Int,
    val height: Int,
)

/** A folder that contains at least one video. */
data class Folder(
    val id: String,
    val name: String,
    val path: String?,
    val videos: List<Video>,
)

/** One entry of the list the player is asked to play. */
data class QueueItem(
    val uri: Uri,
    val title: String,
    val path: String?,
)

/**
 * Hands the playlist from the library screen to the player screen.
 * A folder can hold thousands of videos, which is too much to put inside an Intent.
 */
object PlayQueue {
    var items: List<QueueItem> = emptyList()
    var startIndex: Int = 0
}
