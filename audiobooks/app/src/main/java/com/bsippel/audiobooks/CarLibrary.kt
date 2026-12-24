package com.bsippel.audiobooks

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaConstants

/**
 * What Android Auto (and other car / watch players) can browse: Continue listening, Series, All books.
 * Only books on the phone (ready to play) show up; tapping one plays it from your saved place.
 */
object CarLibrary {
    const val ROOT = "root"
    const val CONTINUE = "continue"
    const val SERIES = "series"
    const val ALL = "all"
    private const val SHELF = "shelf:"
    private const val BOOK = "book:"

    fun bookId(mediaId: String): String? = mediaId.takeIf { it.startsWith(BOOK) }?.removePrefix(BOOK)
        // The playing queue's ids are "<book id>/<file>".
        ?: mediaId.takeIf { '/' in it && !it.startsWith(SHELF) }?.substringBeforeLast('/')

    /** The tabs along the top in the car, as grids of covers. */
    fun root(): MediaItem = folder(ROOT, "Audiobooks", null)

    fun children(parent: String, all: List<Book>, current: String, cover: (Book) -> Uri?): List<MediaItem>? {
        val books = all.filter { it.ready }
        fun items(list: List<Book>) = list.map { book(it, cover(it)) }
        return when {
            parent == ROOT -> listOf(folder(CONTINUE, "Continue", null), folder(SERIES, "Series", null), folder(ALL, "All books", null))
            parent == CONTINUE -> items(continueListening(books, current))
            parent == SERIES -> seriesShelves(books).map { s -> folder(SHELF + s.name, s.name, s.books.firstNotNullOfOrNull { cover(it) },
                "${s.books.size} books · ${s.books.map { it.author }.filter { it.isNotBlank() }.distinct().joinToString()}") }
            parent == ALL -> items(books.sortedBy { it.title.lowercase().removePrefix("the ") })
            parent.startsWith(SHELF) -> seriesShelves(books).firstOrNull { it.name == parent.removePrefix(SHELF) }?.let { items(it.books) }
            else -> null
        }
    }

    /** The book playing first, then the others you've started (most recent first), then a few new ones. */
    fun continueListening(books: List<Book>, current: String): List<Book> {
        val started = books.filter { it.started && !it.finished || it.id == current }
            .sortedWith(compareByDescending<Book> { it.id == current }.thenByDescending { it.lastPlayed })
        val fresh = books.filter { !it.started }.sortedByDescending { it.added }.take(5)
        return (started + fresh).distinctBy { it.id }.take(20)
    }

    fun seriesShelves(books: List<Book>) = Shelves.group(books.filter { it.series.isNotBlank() })

    /** Books whose title, series or author holds every word of [query] ("play the war game"). */
    fun search(query: String, all: List<Book>): List<Book> {
        val words = query.lowercase().split(Regex("[^a-z0-9]+")).filter { it.isNotBlank() && it !in setOf("the", "a", "play", "book", "audiobook", "by") }
        if (words.isEmpty()) return emptyList()
        return all.filter { it.ready }.filter { b ->
            val text = "${b.title} ${b.series} ${b.seriesNumber} ${b.author}".lowercase()
            words.all { it in text }
        }.sortedWith(compareByDescending<Book> { it.lastPlayed }.thenBy { Shelves.number(it.seriesNumber) })
    }

    fun book(b: Book, art: Uri?): MediaItem {
        val extras = Bundle()
        val percent = if (b.durationMs > 0) (b.positionMs.toDouble() / b.durationMs).coerceIn(0.0, 1.0) else 0.0
        extras.putInt(MediaConstants.EXTRAS_KEY_COMPLETION_STATUS, when {
            b.finished -> MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_FULLY_PLAYED
            b.positionMs > 0 -> MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_PARTIALLY_PLAYED
            else -> MediaConstants.EXTRAS_VALUE_COMPLETION_STATUS_NOT_PLAYED
        })
        if (b.positionMs > 0 && !b.finished) extras.putDouble(MediaConstants.EXTRAS_KEY_COMPLETION_PERCENTAGE, percent)
        return MediaItem.Builder().setMediaId(BOOK + b.id)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(b.title).setArtist(b.author)
                .setSubtitle(b.seriesLine.ifBlank { b.author }).setAlbumTitle(b.seriesLine.ifBlank { b.title })
                .setArtworkUri(art).setIsPlayable(true).setIsBrowsable(false)
                .setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK).setExtras(extras).build())
            .build()
    }

    private fun folder(id: String, title: String, art: Uri?, subtitle: String? = null): MediaItem {
        val extras = Bundle().apply {
            putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM)
            putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM)
        }
        return MediaItem.Builder().setMediaId(id)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setSubtitle(subtitle).setArtworkUri(art)
                .setIsPlayable(false).setIsBrowsable(true)
                .setMediaType(if (id.startsWith(SHELF)) MediaMetadata.MEDIA_TYPE_FOLDER_AUDIO_BOOKS else MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                .setExtras(extras).build())
            .build()
    }
}

/** Who asked the player for what (Android Auto, the lock screen, watches), so a pasted report shows if the car ever looked. */
object CarLog {
    private const val MAX = 40
    fun add(c: android.content.Context, line: String) {
        val p = c.getSharedPreferences("carlog", 0)
        val time = java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        val all = (p.getString("log", "").orEmpty().lines().filter { it.isNotBlank() } + "$time  $line").takeLast(MAX)
        p.edit().putString("log", all.joinToString("\n")).apply()
    }
    fun all(c: android.content.Context): String = c.getSharedPreferences("carlog", 0).getString("log", "").orEmpty()
    fun clear(c: android.content.Context) = c.getSharedPreferences("carlog", 0).edit().clear().apply()

    const val AUTO = "com.google.android.projection.gearhead"

    /** The report to paste: Android Auto's version, and the log. */
    fun report(c: android.content.Context): String {
        val auto = runCatching { c.packageManager.getPackageInfo(AUTO, 0).versionName }.getOrNull()
        return Problems.report("Android Auto check", null, what = "Android Auto connection log",
            likely = if (all(c).contains(AUTO)) "Android Auto did connect to the app (see below)."
                else "Android Auto never asked the app for its library: it isn't letting the app in (Unknown sources / launcher), or hasn't been restarted since.",
            extra = "Android Auto app: ${auto ?: "not found"}\nlog (oldest first):\n" + all(c).ifBlank { "(nothing yet)" })
    }
}
