package com.bsippel.audiobooks

import java.security.MessageDigest

/** A file on the server. [mtime] is seconds since 1970. */
data class RemoteFile(val path: String, val size: Long, val mtime: Long)

/** One book found on the server: a single file, or the audio files of a folder. */
data class Found(
    val id: String,
    /** What Delete removes on the server: the file, or the folder when [isDir]. */
    val path: String,
    val isDir: Boolean,
    /** Its audio, in listening order. */
    val files: List<RemoteFile>,
    /** A picture next to the audio (cover.jpg…), or null. */
    val picture: RemoteFile?,
    /** Guessed from the names; Claude and the file's own tags improve on it. */
    val guess: Names.Guess,
) {
    val size get() = files.sumOf { it.size }
    val newest get() = files.maxOfOrNull { it.mtime } ?: 0
}

/**
 * Works out the books in the server's download folder:
 * - an audio file directly in the folder is one book;
 * - a folder whose audio sits directly in it is one book (mp3 parts in order), and "CD 1", "Disc 2",
 *   "Part 3" folders inside it are parts of that same book;
 * - a folder holding several .m4b files (an author's or a series' pack) is one book per .m4b;
 * - other folders inside a folder (Book 1, Book 2…) are books of their own.
 * Files still being downloaded (changed in the last [QUIET_SECONDS]) wait for the next check.
 */
object Scan {
    val AUDIO = setOf("m4b", "m4a", "mp3", "aac", "ogg", "opus", "flac", "wav", "mp4")
    val PICTURES = setOf("jpg", "jpeg", "png", "webp")
    const val QUIET_SECONDS = 10 * 60L

    fun ext(path: String) = path.substringAfterLast('/').substringAfterLast('.', "").lowercase()
    fun isAudio(path: String) = ext(path) in AUDIO
    fun name(path: String) = path.trimEnd('/').substringAfterLast('/')
    fun parent(path: String) = path.trimEnd('/').substringBeforeLast('/', "")

    fun id(path: String): String =
        MessageDigest.getInstance("SHA-1").digest(path.toByteArray()).take(8).joinToString("") { "%02x".format(it) }

    private val DISC = Regex("""^(cd|disc|disk|part|pt|vol|volume)[\s._-]*\d+.*$|^\d{1,3}$""", RegexOption.IGNORE_CASE)
    fun isDiscFolder(name: String) = DISC.matches(name.trim())

    /** Sorts "Part 2" before "Part 10". */
    val natural = Comparator<String> { a, b ->
        val ra = Regex("""\d+|\D+""").findAll(a.lowercase()).map { it.value }.toList()
        val rb = Regex("""\d+|\D+""").findAll(b.lowercase()).map { it.value }.toList()
        for (i in 0 until minOf(ra.size, rb.size)) {
            val x = ra[i]; val y = rb[i]
            val c = if (x[0].isDigit() && y[0].isDigit()) {
                val xs = x.trimStart('0'); val ys = y.trimStart('0')
                if (xs.length != ys.length) xs.length - ys.length else xs.compareTo(ys)
            } else x.compareTo(y)
            if (c != 0) return@Comparator c
        }
        ra.size - rb.size
    }

    /**
     * [root] is the download folder; [all] every file under it (any depth). [now] in seconds.
     * Returns the books, and the ones skipped because they're still downloading.
     */
    fun books(root: String, all: List<RemoteFile>, now: Long): Pair<List<Found>, List<Found>> {
        val base = root.trimEnd('/')
        val files = all.filter { it.path.startsWith("$base/") }
        val found = mutableListOf<Found>()
        // Audio files right in the download folder.
        files.filter { parent(it.path) == base && isAudio(it.path) }.forEach { f ->
            found += Found(id(f.path), f.path, false, listOf(f), null, Names.guess(name(f.path), null))
        }
        // Each folder in it.
        val topDirs = files.map { it.path.removePrefix("$base/") }.filter { '/' in it }.map { "$base/" + it.substringBefore('/') }.distinct()
        for (d in topDirs) found += folder(d, files.filter { it.path.startsWith("$d/") }, null)
        val busy = found.filter { now - it.newest < QUIET_SECONDS }
        return (found - busy.toSet()) to busy
    }

    private fun folder(dir: String, under: List<RemoteFile>, authorHint: String?): List<Found> {
        val audio = under.filter { isAudio(it.path) }
        if (audio.isEmpty()) return emptyList()
        val direct = audio.filter { parent(it.path) == dir }
        val subDirs = audio.filter { parent(it.path) != dir }
            .map { dir + "/" + it.path.removePrefix("$dir/").substringBefore('/') }.distinct()
        val pictures = under.filter { ext(it.path) in PICTURES && parent(it.path) == dir }
        val picture = (pictures.firstOrNull { name(it.path).substringBeforeLast('.').lowercase() in setOf("cover", "folder", "front") }
            ?: pictures.maxByOrNull { it.size })
        val dirName = name(dir)
        val hint = authorHint ?: dirName.takeIf { Names.looksLikePerson(it) }

        // Only disc/part folders (or nothing else): the whole folder is one book.
        if (subDirs.isNotEmpty() && subDirs.all { isDiscFolder(name(it)) }) {
            val ordered = audio.sortedWith(compareBy(natural) { it.path })
            return listOf(Found(id(dir), dir, true, ordered, picture, Names.guess(dirName, authorHint)))
        }
        val out = mutableListOf<Found>()
        val wholeBooks = direct.filter { ext(it.path) in setOf("m4b", "m4a", "mp4") }
        if (direct.isNotEmpty()) {
            if (wholeBooks.size >= 2 && wholeBooks.size == direct.size) {
                // A pack: every .m4b is its own book.
                wholeBooks.sortedWith(compareBy(natural) { it.path }).forEach { f ->
                    out += Found(id(f.path), f.path, false, listOf(f), null, Names.guess(name(f.path), hint))
                }
            } else {
                val ordered = direct.sortedWith(compareBy(natural) { it.path })
                // A folder of its own (nothing else in it): Delete removes the folder. Otherwise only these files.
                val alone = subDirs.isEmpty()
                val guess = if (ordered.size == 1 && !alone) Names.guess(name(ordered[0].path), hint) else Names.guess(dirName, authorHint)
                out += Found(id(dir), dir, alone, ordered, picture, guess)
            }
        }
        for (s in subDirs) out += folder(s, under.filter { it.path.startsWith("$s/") }, hint)
        return out
    }
}

/** Best guesses at title / author / series from a file or folder name. */
object Names {
    data class Guess(val title: String, val author: String = "", val series: String = "", val number: String = "")

    private val NOISE = listOf(
        Regex("""\[[^\]]*]"""), Regex("""\((unabridged|abridged|audiobook|audio book|retail|m4b|mp3|\d+k(bps)?|\d{4})\)""", RegexOption.IGNORE_CASE),
        Regex("""\b(unabridged|audiobook)\b""", RegexOption.IGNORE_CASE), Regex("""\b\d{2,3}\s?kbps\b""", RegexOption.IGNORE_CASE),
    )

    fun clean(name: String): String {
        var s = name
        if (Scan.isAudio(s)) s = s.substringBeforeLast('.')
        s = s.replace('_', ' ')
        if (!s.contains(' ')) s = s.replace('.', ' ')
        NOISE.forEach { s = it.replace(s, " ") }
        return s.replace(Regex("""\s+"""), " ").trim().trim('-', ' ', '.')
    }

    /** "G.D. Brooks", "August Aird": 2–4 words, no digits, each starting with a capital. */
    fun looksLikePerson(s: String): Boolean {
        val w = clean(s).split(' ').filter { it.isNotBlank() }
        if (w.size !in 2..4 || clean(s).any { it.isDigit() }) return false
        if (w.any { it.lowercase() in setOf("the", "of", "and", "a", "book", "series", "universe", "saga", "chronicles") }) return false
        return w.all { it.first().isUpperCase() }
    }

    private val SERIES_NUMBER = listOf(
        Regex("""^(.+?)[\s,:;-]+(?:book|bk|vol\.?|volume|part|#)\s*(\d+(?:\.\d+)?)\b(.*)$""", RegexOption.IGNORE_CASE),
        Regex("""^(.+?\D)\s+(\d{1,2}(?:\.\d)?)$"""),
    )

    fun guess(name: String, authorHint: String?): Guess {
        val s = clean(name)
        val parts = s.split(Regex("""\s+[-–—]\s+""")).map { it.trim() }.filter { it.isNotEmpty() }
        var author = ""
        var title = s
        if (parts.size >= 2) {
            val first = parts.first(); val rest = parts.drop(1).joinToString(" - ")
            val last = parts.last(); val before = parts.dropLast(1).joinToString(" - ")
            when {
                looksLikePerson(first) && !looksLikePerson(rest) -> { author = first; title = rest }
                looksLikePerson(last) && !looksLikePerson(before) -> { author = last; title = before }
                authorHint != null && first.equals(authorHint, true) -> { author = first; title = rest }
                else -> { author = first; title = rest }
            }
        } else if (authorHint != null) author = authorHint
        var series = ""; var number = ""
        for (r in SERIES_NUMBER) {
            val m = r.find(title) ?: continue
            series = m.groupValues[1].trim().trim(',', ':', '-', ' ')
            number = m.groupValues[2]
            break
        }
        return Guess(title.ifBlank { s }, author, series, number)
    }
}
