package com.sippel.invoice

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** What topdf.php (or any URL) sent back. */
class Reply(val code: Int, val type: String, val disposition: String, val body: ByteArray) {
    val isPdf: Boolean
        get() = type.lowercase().contains("pdf") ||
            (body.size >= 4 && String(body, 0, 4, Charsets.ISO_8859_1) == "%PDF")

    /** The file name the server suggested, if any. */
    fun suggestedName(): String? {
        val m = Regex("filename\\*?=(?:UTF-8'')?\"?([^\";]+)\"?", RegexOption.IGNORE_CASE)
            .find(disposition) ?: return null
        return m.groupValues[1].trim().substringAfterLast('/').takeIf { it.isNotBlank() }
    }

    /** If the reply is a page that links to a PDF instead of being one, that link. */
    fun pdfLink(base: String): String? {
        val html = String(body, Charsets.UTF_8)
        val m = Regex("(?i)(?:href|src|location(?:\\.href)?)\\s*=\\s*[\"']([^\"']+?\\.pdf(?:\\?[^\"']*)?)[\"']")
            .find(html) ?: return null
        return runCatching { java.net.URL(java.net.URL(base), m.groupValues[1].replace(" ", "%20")).toString() }.getOrNull()
    }

    /** Text for showing when the reply isn't a PDF: HTML tags stripped. */
    fun text(): String = String(body, Charsets.UTF_8)
        .replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), "")
        .replace(Regex("(?i)<br\\s*/?>|</p>|</div>"), "\n")
        .replace(Regex("<[^>]+>"), "")
        .replace("&nbsp;", " ").replace("&amp;", "&")
        .lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
}

object Server {
    const val TOPDF = "https://sippelplumbing.com/topdf.php"

    fun get(url: String, timeoutMs: Int = 15_000): Reply = send(url, null, timeoutMs)

    fun postForm(url: String, body: String, timeoutMs: Int = 60_000): Reply = send(url, body, timeoutMs)

    private fun send(url: String, body: String?, timeoutMs: Int): Reply {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = timeoutMs
            c.readTimeout = timeoutMs
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", "SippelInvoice/1.0 (Android)")
            if (body != null) {
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = c.responseCode
            val stream = if (code >= 400) c.errorStream else c.inputStream
            val bytes = stream?.use { it.readBytes() } ?: ByteArray(0)
            return Reply(code, c.contentType ?: "", c.getHeaderField("Content-Disposition") ?: "", bytes)
        } catch (e: IOException) {
            throw IOException("Couldn't reach ${URL(url).host}: ${e.message ?: e.javaClass.simpleName}", e)
        } finally {
            c.disconnect()
        }
    }

    /** "Invoice - John Smith - 2026-12-20.pdf", safe for a file name. */
    fun fileName(inv: Invoice, date: String): String {
        val who = inv.name.trim().replace(Regex("[\\\\/:*?\"<>|]"), "").ifBlank { "Customer" }
        return "${inv.kind} - $who - $date.pdf"
    }
}
