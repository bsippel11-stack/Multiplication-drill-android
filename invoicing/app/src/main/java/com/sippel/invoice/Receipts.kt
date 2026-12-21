package com.sippel.invoice

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Receipt photos: the full photo stays in the phone's Pictures › Sippel Receipts; a shrunk copy
 * (about 1600 px, a few hundred KB) is kept by the app for Claude to read and for the Google Drive upload.
 */
object Receipts {
    /** Extra values a receipt keeps besides its form fields. */
    const val PHOTO = "photo"          // the full photo (content:// in Pictures)
    const val JOB_ID = "jobId"
    const val LINK = "photoLink"       // its copy in Google Drive, once uploaded
    const val ITEMS = "items"

    fun file(c: Context, id: String) = File(File(c.filesDir, "receipts"), "$id.jpg")

    /** Shrinks the photo (turned upright) and saves the app's copy. Returns the JPEG bytes. */
    fun keep(c: Context, id: String, photo: Uri): ByteArray {
        val bytes = c.contentResolver.openInputStream(photo)?.use { it.readBytes() } ?: error("The photo couldn't be opened.")
        val small = shrink(bytes, 1600)
        file(c, id).apply { parentFile?.mkdirs(); writeBytes(small) }
        return small
    }

    fun shrink(jpeg: ByteArray, maxSide: Int): ByteArray {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        var bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: error("The photo couldn't be read.")
        val rotate = runCatching {
            when (ExifInterface(jpeg.inputStream()).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        }.getOrDefault(0f)
        val scale = minOf(1f, maxSide.toFloat() / maxOf(bmp.width, bmp.height))
        if (rotate != 0f || scale < 1f) {
            val m = Matrix().apply { postScale(scale, scale); postRotate(rotate) }
            bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        }
        return ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
    }

    /** A small picture for the list. */
    fun thumbnail(c: Context, id: String, side: Int): Bitmap? {
        val f = file(c, id)
        if (!f.exists()) return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        var sample = 1
        while (maxOf(o.outWidth, o.outHeight) / (sample * 2) >= side) sample *= 2
        return BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    /**
     * Search: every word must be found in the store, items, job, notes or date; a number matches
     * the total or any price on the receipt ("45.99", "$45.99" or "45").
     */
    fun matches(r: LogEntry, query: String): Boolean {
        val words = query.lowercase().split(Regex("\\s+")).map { it.trim().removePrefix("$").replace(",", "") }.filter { it.isNotEmpty() }
        if (words.isEmpty()) return true
        val hay = listOf(r["store"], r["total"], r[ITEMS], r["job"], r["notes"], r["category"], r.date).joinToString(" ").lowercase().replace(",", "")
        return words.all { w ->
            val n = w.toDoubleOrNull()
            if (n != null) {
                val total = r["total"].toDoubleOrNull()
                (total != null && (total == n || (w.none { it == '.' } && total.toLong() == n.toLong()))) || w in hay
            } else w in hay
        }
    }
}
