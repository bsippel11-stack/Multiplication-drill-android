package com.bsippel.audiobooks

import org.json.JSONArray
import org.json.JSONObject

/** One audio file of a book, on the server and on the phone. */
data class BookFile(
    /** Full path on the server. */
    val remote: String,
    val size: Long,
    /** File name on the phone, inside the book's folder. */
    val local: String,
    /** Length in ms, once downloaded and read (0 until then). */
    val durationMs: Long = 0,
) {
    fun json() = JSONObject().put("remote", remote).put("size", size).put("local", local).put("durationMs", durationMs)

    companion object {
        fun from(o: JSONObject) = BookFile(o.getString("remote"), o.optLong("size"), o.getString("local"), o.optLong("durationMs"))
    }
}

/** A chapter, starting [startMs] into the whole book (not into its file). */
data class Chapter(val title: String, val startMs: Long) {
    fun json() = JSONObject().put("title", title).put("startMs", startMs)

    companion object {
        fun from(o: JSONObject) = Chapter(o.optString("title"), o.optLong("startMs"))
    }
}

/** SERVER: rTorrent is still downloading it to the seedbox; DOWNLOADING: coming to the phone. */
enum class Status { SERVER, DOWNLOADING, READY }

data class Book(
    /** Stable id from the server path. */
    val id: String,
    /** The file or folder on the server that is this book (what Delete removes). */
    val remotePath: String,
    val remoteIsDir: Boolean,
    val files: List<BookFile>,
    val title: String,
    val author: String = "",
    val narrator: String = "",
    val series: String = "",
    /** "5", "2.5"; "" if not in a series. */
    val seriesNumber: String = "",
    val published: String = "",
    val publisher: String = "",
    val summary: String = "",
    /** Cover picture file on the phone; "" if none found yet. */
    val cover: String = "",
    val chapters: List<Chapter> = emptyList(),
    val status: Status = Status.DOWNLOADING,
    /** Bytes downloaded so far (for the progress line). */
    val downloaded: Long = 0,
    /** Where listening stopped, in ms into the whole book. */
    val positionMs: Long = 0,
    val finished: Boolean = false,
    val lastPlayed: Long = 0,
    val added: Long = System.currentTimeMillis(),
    /** True once Claude / Google Books were asked, so it isn't asked again on every sync. */
    val lookedUp: Boolean = false,
    /** True once the user set the series by hand: lookups leave series and number alone. */
    val seriesFixed: Boolean = false,
    /** True once the user typed the title by hand: lookups leave it alone. */
    val titleFixed: Boolean = false,
    /** rTorrent's progress downloading it to the seedbox, while [status] is SERVER. */
    val serverPercent: Int = 0,
    /** The rTorrent torrent it came from ("" if unknown), so deleting it can take the torrent out too. */
    val torrent: String = "",
) {
    val durationMs get() = files.sumOf { it.durationMs }
    val size get() = files.sumOf { it.size }
    val started get() = positionMs > 0 || finished
    val ready get() = status == Status.READY

    /** "The War Game, Book 5" */
    val seriesLine get() = when {
        series.isBlank() -> ""
        seriesNumber.isBlank() -> series
        else -> "$series, Book $seriesNumber"
    }

    /** Where [file]'s audio starts in the whole book. */
    fun fileStart(file: Int): Long = files.take(file).sumOf { it.durationMs }

    /** (file index, ms into that file) for a position in the whole book. */
    fun locate(globalMs: Long): Pair<Int, Long> {
        var left = globalMs.coerceAtLeast(0)
        for ((i, f) in files.withIndex()) {
            if (left < f.durationMs || i == files.lastIndex) return i to (if (f.durationMs > 0) left.coerceAtMost(f.durationMs) else left)
            left -= f.durationMs
        }
        return 0 to 0
    }

    /** The chapter playing at [globalMs] (index into [chapters]), or -1 if there are none. */
    fun chapterAt(globalMs: Long): Int {
        if (chapters.isEmpty()) return -1
        var at = 0
        for ((i, c) in chapters.withIndex()) if (c.startMs <= globalMs) at = i else break
        return at
    }

    /** Where chapter [i] ends (the next chapter's start, or the end of the book). */
    fun chapterEnd(i: Int): Long = chapters.getOrNull(i + 1)?.startMs ?: durationMs

    fun json(): JSONObject = JSONObject()
        .put("id", id).put("remotePath", remotePath).put("remoteIsDir", remoteIsDir)
        .put("files", JSONArray().apply { files.forEach { put(it.json()) } })
        .put("title", title).put("author", author).put("narrator", narrator)
        .put("series", series).put("seriesNumber", seriesNumber)
        .put("published", published).put("publisher", publisher).put("summary", summary)
        .put("cover", cover)
        .put("chapters", JSONArray().apply { chapters.forEach { put(it.json()) } })
        .put("status", status.name).put("downloaded", downloaded)
        .put("positionMs", positionMs).put("finished", finished).put("lastPlayed", lastPlayed)
        .put("added", added).put("lookedUp", lookedUp).put("seriesFixed", seriesFixed).put("titleFixed", titleFixed).put("serverPercent", serverPercent).put("torrent", torrent)

    companion object {
        fun from(o: JSONObject): Book {
            fun list(name: String) = o.optJSONArray(name) ?: JSONArray()
            val files = list("files").let { a -> (0 until a.length()).map { BookFile.from(a.getJSONObject(it)) } }
            val chapters = list("chapters").let { a -> (0 until a.length()).map { Chapter.from(a.getJSONObject(it)) } }
            return Book(
                id = o.getString("id"), remotePath = o.optString("remotePath"), remoteIsDir = o.optBoolean("remoteIsDir"),
                files = files, title = o.optString("title"), author = o.optString("author"), narrator = o.optString("narrator"),
                series = o.optString("series"), seriesNumber = o.optString("seriesNumber"),
                published = o.optString("published"), publisher = o.optString("publisher"), summary = o.optString("summary"),
                cover = o.optString("cover"), chapters = chapters,
                status = runCatching { Status.valueOf(o.optString("status")) }.getOrDefault(Status.DOWNLOADING),
                downloaded = o.optLong("downloaded"), positionMs = o.optLong("positionMs"), finished = o.optBoolean("finished"),
                lastPlayed = o.optLong("lastPlayed"), added = o.optLong("added", System.currentTimeMillis()),
                seriesFixed = o.optBoolean("seriesFixed"), titleFixed = o.optBoolean("titleFixed"), serverPercent = o.optInt("serverPercent"), torrent = o.optString("torrent"),
                lookedUp = o.optBoolean("lookedUp"),
            )
        }
    }
}

/** How the library screen groups books: each series (in book order), then the books on their own. */
object Shelves {
    data class Shelf(val name: String, val books: List<Book>)

    /** "5" → 5.0, "2.5" → 2.5, "" → a big number (at the end). */
    fun number(s: String): Double = Regex("""\d+(\.\d+)?""").find(s)?.value?.toDoubleOrNull() ?: 9999.0

    /** A series name reduced to its core: "The War Game: A LitRPG Space Adventure" → "war game",
     *  "Hero Game Series" → "hero game". Two names with the same core are the same series. */
    fun core(name: String): String {
        var n = name.lowercase().replace('’', '\'').replace("&", " and ")
        n = n.split(':', '(', '[', '|', '—', '–').first()          // drop subtitles
        n = n.split(" - ").first()
        n = n.replace(Regex("""\b(book|volume|vol|part)\b.*$"""), "")  // "… Book 4"
        n = n.replace(Regex("""[^a-z0-9' ]"""), " ")
        val words = n.split(' ').filter { it.isNotBlank() }.toMutableList()
        while (words.size > 1 && words.first() in setOf("the", "a", "an")) words.removeAt(0)
        while (words.size > 1 && words.last() in setOf("series", "saga", "trilogy", "cycle", "chronicles", "novels", "books", "litrpg")) words.removeAt(words.size - 1)
        return words.joinToString(" ")
    }

    private fun person(a: String) = a.lowercase().replace(Regex("[^a-z]"), "")

    /** Same series when the authors match (or one is unknown) and one core name is the other, or starts with it
     *  word for word ("war game" and "war game space adventure"). "Hero Game" and "War Game" stay apart. */
    fun sameSeries(a: Book, b: Book): Boolean {
        // A series picked by hand joins any book with exactly that series name, whoever the author.
        if ((a.seriesFixed || b.seriesFixed) && a.series.trim().equals(b.series.trim(), ignoreCase = true)) return true
        val pa = person(a.author); val pb = person(b.author)
        if (pa.isNotEmpty() && pb.isNotEmpty() && pa != pb) return false
        val ca = core(a.series); val cb = core(b.series)
        if (ca.isEmpty() || cb.isEmpty()) return false
        if (ca == cb) return true
        val (short, long) = if (ca.length <= cb.length) ca to cb else cb to ca
        return short.contains(' ') && long.startsWith("$short ")
    }

    fun group(books: List<Book>): List<Shelf> {
        val groups = mutableListOf<MutableList<Book>>()
        for (b in books.filter { it.series.isNotBlank() }) {
            val g = groups.firstOrNull { g -> g.any { sameSeries(it, b) } }
            if (g != null) g.add(b) else groups.add(mutableListOf(b))
        }
        val series = groups.map { list ->
            val sorted = list.sortedWith(compareBy({ number(it.seriesNumber) }, { it.title.lowercase() }))
            // Show the name most books use; on a tie, the earliest book's. Without a subtitle after a colon.
            val counts = list.groupingBy { it.series.trim().substringBefore(':').trim() }.eachCount()
            val top = counts.values.max()
            val name = sorted.map { it.series.trim().substringBefore(':').trim() }.first { counts[it] == top }
            Shelf(name, sorted)
        }.sortedBy { it.name.lowercase().removePrefix("the ") }
        val alone = books.filter { it.series.isBlank() }.sortedBy { it.title.lowercase().removePrefix("the ") }
        return series + if (alone.isEmpty()) emptyList() else listOf(Shelf("Books", alone))
    }
}
