package com.bsippel.audiobooks

import android.media.MediaMetadataRetriever
import java.io.File

/** What a downloaded audio file says about itself. */
data class Tags(
    val title: String = "", val artist: String = "", val album: String = "", val albumArtist: String = "",
    val composer: String = "", val year: String = "", val durationMs: Long = 0, val picture: ByteArray? = null,
) {
    companion object {
        fun read(f: File): Tags = runCatching {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(f.absolutePath)
                fun k(key: Int) = r.extractMetadata(key)?.trim().orEmpty()
                Tags(
                    title = k(MediaMetadataRetriever.METADATA_KEY_TITLE),
                    artist = k(MediaMetadataRetriever.METADATA_KEY_ARTIST),
                    album = k(MediaMetadataRetriever.METADATA_KEY_ALBUM),
                    albumArtist = k(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST),
                    composer = k(MediaMetadataRetriever.METADATA_KEY_COMPOSER),
                    year = k(MediaMetadataRetriever.METADATA_KEY_YEAR).ifBlank { k(MediaMetadataRetriever.METADATA_KEY_DATE).take(4) },
                    durationMs = k(MediaMetadataRetriever.METADATA_KEY_DURATION).toLongOrNull() ?: 0,
                    picture = r.embeddedPicture,
                )
            } finally { runCatching { r.release() } }
        }.getOrDefault(Tags())
    }

    fun describe() = listOf("title" to title, "artist" to artist, "album" to album, "album artist" to albumArtist,
        "composer" to composer, "year" to year).filter { it.second.isNotBlank() }.joinToString("; ") { "${it.first}: ${it.second}" }
}
