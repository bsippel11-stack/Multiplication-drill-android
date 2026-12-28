package com.bsippel.audiobooks

import android.content.Context
import org.json.JSONObject

/**
 * The shared, per-profile record of books deleted on purpose, so a "delete everywhere" on one device removes the book
 * from the others too. Lives next to the listener files at <books folder>/.audiobooks-listeners/library.json:
 *   { "deleted": { "<book id>": <epoch seconds> } }
 *
 * A book that comes back on the seedbox (re-added) clears its own tombstone, so a re-add is never undone.
 */
object Library {
    private const val FILE = "library.json"
    private fun dir(s: Settings) = "${s.booksFolder}/${ProgressSync.DIR}"
    private fun path(s: Settings) = "${dir(s)}/$FILE"

    private fun read(server: Server, path: String): MutableMap<String, Long> {
        val out = HashMap<String, Long>()
        if (!server.exists(path)) return out
        val txt = server.streamFrom(path, 0).use { it.readBytes().toString(Charsets.UTF_8) }
        val del = runCatching { JSONObject(txt).optJSONObject("deleted") }.getOrNull() ?: return out
        del.keys().forEach { out[it] = del.optLong(it) }
        return out
    }

    private fun write(server: Server, path: String, map: Map<String, Long>) {
        val del = JSONObject(); map.forEach { (k, v) -> del.put(k, v) }
        server.upload(JSONObject().put("deleted", del).toString().toByteArray(), path)
    }

    /** Records that [id] was deleted everywhere (call after its files are gone from the seedbox). */
    fun tombstone(c: Context, server: Server, id: String) {
        val s = Settings(c)
        server.mkdirs(dir(s))
        val p = path(s)
        val map = read(server, p)
        map[id] = maxOf(map[id] ?: 0L, System.currentTimeMillis() / 1000)
        write(server, p, map)
    }

    /**
     * On each sync: a tombstoned book that is back on the seedbox ([presentIds]) has its tombstone cleared; a tombstoned
     * book that is gone from the seedbox is removed from this phone. Returns how many local copies it removed.
     */
    fun reconcile(c: Context, server: Server, presentIds: Set<String>, note: (String) -> Unit = {}): Int {
        val s = Settings(c)
        val p = path(s)
        val map = read(server, p)
        if (map.isEmpty()) return 0
        val revived = map.keys.filter { it in presentIds }
        if (revived.isNotEmpty()) {
            revived.forEach { map.remove(it) }
            write(server, p, map)
            note("library: ${revived.size} book(s) are back on the seedbox")
        }
        var removed = 0
        for (id in map.keys) if (Store.get(c, id) != null) { Store.remove(c, id); removed++ }
        if (removed > 0) note("library: removed $removed book(s) deleted on another device")
        return removed
    }
}
