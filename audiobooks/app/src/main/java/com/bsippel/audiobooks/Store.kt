package com.bsippel.audiobooks

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The library, kept in one JSON file on the phone. Every change goes through [update], so the sync
 * (background) and the player (saving your place) never overwrite each other.
 */
object Store {
    private val lock = Any()
    @Volatile private var cache: MutableMap<String, Book>? = null
    private val listeners = mutableListOf<() -> Unit>()

    private fun file(c: Context) = File(c.filesDir, "library.json")

    /** App storage (no permission needed; removed if the app is uninstalled). */
    fun appRoot(c: Context) = c.getExternalFilesDir("books") ?: File(c.filesDir, "books")
    /** The phone's "Audiobooks" folder, used when the app has file access (Setup). */
    fun publicRoot() = File(android.os.Environment.getExternalStorageDirectory(), "Audiobooks")
    fun canUsePublic() = android.os.Build.VERSION.SDK_INT >= 30 && runCatching { android.os.Environment.isExternalStorageManager() }.getOrDefault(false)

    /** Where a book's audio and cover go: where it already is, else the Audiobooks folder (with file access), else app storage. */
    fun folder(c: Context, id: String): File {
        val pub = File(publicRoot(), id)
        val app = File(appRoot(c), id)
        val dir = when {
            canUsePublic() && pub.isDirectory -> pub
            app.isDirectory -> app
            canUsePublic() -> pub
            else -> app
        }
        dir.mkdirs()
        return dir
    }

    private fun load(c: Context): MutableMap<String, Book> {
        cache?.let { return it }
        val map = linkedMapOf<String, Book>()
        val f = file(c)
        if (f.exists()) runCatching {
            val a = JSONObject(f.readText()).optJSONArray("books") ?: JSONArray()
            for (i in 0 until a.length()) Book.from(a.getJSONObject(i)).let { map[it.id] = it }
        }
        cache = map
        return map
    }

    private fun save(c: Context, map: Map<String, Book>) {
        val text = JSONObject().put("books", JSONArray().apply { map.values.forEach { put(it.json()) } }).toString()
        val f = file(c)
        val tmp = File(f.parentFile, f.name + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }

    fun all(c: Context): List<Book> = synchronized(lock) { load(c).values.toList() }
    fun get(c: Context, id: String): Book? = synchronized(lock) { load(c)[id] }

    /** Changes one book (or adds it when [change] gets null). Returns the saved book. */
    fun update(c: Context, id: String, change: (Book?) -> Book?): Book? {
        val result = synchronized(lock) {
            val map = load(c)
            val now = change(map[id])
            if (now == null) map.remove(id) else map[id] = now
            save(c, map)
            now
        }
        changed()
        return result
    }

    /** Changes every book at once (one save). */
    fun updateAll(c: Context, change: (Book) -> Book) {
        synchronized(lock) {
            val map = load(c)
            map.keys.toList().forEach { id -> map[id] = change(map.getValue(id)) }
            save(c, map)
        }
        changed()
    }

    fun put(c: Context, b: Book) { update(c, b.id) { b } }

    fun remove(c: Context, id: String) {
        update(c, id) { null }
        runCatching { folder(c, id).deleteRecursively() }
    }

    /** Called (on any thread) whenever the library changes; the screens refresh. */
    fun listen(l: () -> Unit) = synchronized(listeners) { listeners += l }
    fun unlisten(l: () -> Unit) = synchronized(listeners) { listeners -= l }
    private fun changed() = synchronized(listeners) { listeners.toList() }.forEach { runCatching { it() } }

    /** For tests: forget the cached library. */
    fun reset() = synchronized(lock) { cache = null }

    // Server paths you deleted from the phone only, so the next sync doesn't download them again.
    fun ignored(c: Context): Set<String> = c.getSharedPreferences("library", 0).getStringSet("ignored", emptySet()).orEmpty()
    fun ignore(c: Context, remotePath: String) {
        val p = c.getSharedPreferences("library", 0)
        p.edit().putStringSet("ignored", ignored(c) + remotePath).apply()
    }
    fun unignoreAll(c: Context) = c.getSharedPreferences("library", 0).edit().remove("ignored").apply()
}
