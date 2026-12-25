package com.mazen.linky.model

/**
 * Simplified view of the info yt-dlp returns for a link.
 */
data class LinkyVideoInfo(
    val title: String,
    val uploader: String,
    val thumbnailUrl: String?,
    val originalUrl: String,
    val videoFormats: List<FormatOption>,
    val hasAudioOnly: Boolean,
    val extractorArgs: String? = null,      // client that worked; reused by the download
    val infoJsonPath: String? = null        // saved JSON path so download skips re-extracting
)

/**
 * One selectable quality option for a video (one per resolution).
 */
data class FormatOption(
    val formatId: String,
    val label: String,       // e.g. "1080p"
    val sizeBytes: Long?,    // null when yt-dlp doesn't report a size
    val ext: String
)

/**
 * A file already saved under the app's Download folder.
 */
data class DownloadedFile(
    val name: String,
    val path: String,
    val sizeBytes: Long,
    val isAudio: Boolean
)