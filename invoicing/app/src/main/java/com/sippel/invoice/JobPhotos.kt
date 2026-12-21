package com.sippel.invoice

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Photos of a job (before/after, the old water heater's tag…). Each is kept on the phone,
 * shrunk to 1600 px, and goes up to Google Drive › Sippel Job Photos › address › "#number name" through
 * the sheet script. The camera's full-size original stays in Pictures › Sippel Jobs.
 */
object JobPhotos {

    data class Photo(val id: String = newId(), val jobId: String, val at: Long = System.currentTimeMillis(),
                     val note: String = "", val original: String = "", val link: String = "",
                     /** The Drive folders it's filed in ("address/#job"), so it moves if the job's address or name changes. */
                     val place: String = "") {
        fun toJson(): JSONObject = JSONObject().put("id", id).put("job", jobId).put("at", at).put("note", note)
            .put("original", original).put("link", link).put("place", place)

        companion object {
            fun fromJson(o: JSONObject) = Photo(o.getString("id"), o.getString("job"), o.optLong("at"), o.optString("note"),
                o.optString("original"), o.optString("link"), o.optString("place"))
        }
    }

    private fun dir(c: Context) = File(c.filesDir, "jobphotos").apply { mkdirs() }
    private fun index(c: Context) = File(dir(c), "index.json")
    fun file(c: Context, id: String) = File(dir(c), "$id.jpg")

    @Synchronized fun all(c: Context): List<Photo> = runCatching {
        val a = JSONArray(index(c).readText())
        (0 until a.length()).map { Photo.fromJson(a.getJSONObject(it)) }
    }.getOrDefault(emptyList())

    fun forJob(c: Context, jobId: String) = all(c).filter { it.jobId == jobId }.sortedBy { it.at }
    fun forJobs(c: Context, ids: Set<String>) = all(c).filter { it.jobId in ids }.sortedByDescending { it.at }

    @Synchronized private fun write(c: Context, list: List<Photo>) {
        val a = JSONArray(); list.forEach { a.put(it.toJson()) }
        val tmp = File(dir(c), "index.json.tmp"); tmp.writeText(a.toString())
        if (!tmp.renameTo(index(c))) { index(c).delete(); tmp.renameTo(index(c)) }
    }

    @Synchronized fun update(c: Context, id: String, change: (Photo) -> Photo?) =
        write(c, all(c).mapNotNull { if (it.id == id) change(it) else it })

    /** Shrinks and keeps a photo for [jobId]. Runs on a background thread. */
    fun add(c: Context, jobId: String, source: Uri, original: String = source.toString()): Photo {
        val p = Photo(jobId = jobId, original = original)
        val bytes = c.contentResolver.openInputStream(source)?.use { it.readBytes() } ?: error("The photo couldn't be opened.")
        file(c, p.id).writeBytes(Receipts.shrink(bytes, 1600))
        synchronized(this) { write(c, all(c) + p) }
        return p
    }

    fun delete(c: Context, id: String) { update(c, id) { null }; file(c, id).delete() }

    /** When a deleted job is gone for good. */
    fun deleteJob(c: Context, jobId: String) = forJob(c, jobId).forEach { delete(c, it.id) }

    fun thumbnail(c: Context, id: String, side: Int): Bitmap? {
        val f = file(c, id)
        if (!f.exists()) return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        var s = 1
        while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= side) s *= 2
        return BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s })
    }

    /** Photos not in Google Drive yet, or in the wrong folder there, whose job still exists. */
    fun pending(c: Context, store: Store) = all(c).filter { p ->
        val j = store.job(p.jobId) ?: return@filter false
        if (p.link.isEmpty()) file(c, p.id).exists() else p.place != place(j)
    }

    private fun clean(s: String) = s.trim().replace(Regex("[\\\\/]"), "-").replace(Regex("\\s+"), " ")

    /** The job's folder in Drive: "#12202026-01 Jane Smith". */
    fun folder(j: Job) = clean("#" + j.shownNumber() + " " + j.invoice.name.trim())

    /** The address folder above it: "123 Main St, Crystal Lake" (every job at a house together). */
    fun addressFolder(j: Job): String {
        val a = clean(listOf(j.invoice.street, j.invoice.city).map { it.trim() }.filter { it.isNotEmpty() }.joinToString(", "))
        return a.ifEmpty { "No address" }
    }

    fun place(j: Job) = addressFolder(j) + "/" + folder(j)

    fun name(p: Photo) = "${dateOf(p.at)} ${timeOf(p.at).replace(":", ".")} ${p.id.take(5)}.jpg"

    /** Uploads the photo, or (already in Drive) moves it to the job's folder. */
    fun body(c: Context, p: Photo, j: Job): JSONObject {
        val o = JSONObject().put("id", p.id).put("folder", folder(j))
            .put("path", JSONArray().put(addressFolder(j)).put(folder(j))).put("name", name(p))
        if (p.link.isNotEmpty()) o.put("link", p.link)
        else o.put("image", java.util.Base64.getEncoder().encodeToString(file(c, p.id).readBytes()))
        return JSONObject().put("photos", JSONArray().put(o))
    }
}
