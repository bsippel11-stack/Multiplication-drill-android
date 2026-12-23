package com.bsippel.audiobooks

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.File
import java.io.FileNotFoundException

/**
 * Hands book covers to Android Auto, which can't read the app's own files: content://…covers/<book id>.
 * Read-only, and only cover pictures.
 */
class CoverProvider : ContentProvider() {
    override fun onCreate() = true

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("read only")
        val id = uri.lastPathSegment ?: throw FileNotFoundException()
        val f = Store.get(context!!, id)?.cover?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isFile }
            ?: throw FileNotFoundException(id)
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri) = "image/*"
    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0

    companion object {
        fun uri(c: Context, b: Book): Uri? = b.cover.takeIf { it.isNotBlank() && File(it).exists() }
            ?.let { Uri.parse("content://${c.packageName}.covers/${Uri.encode(b.id)}?v=${File(it).lastModified()}") }
    }
}
