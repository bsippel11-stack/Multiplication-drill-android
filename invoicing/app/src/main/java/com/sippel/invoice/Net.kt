package com.sippel.invoice

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

class Reply(val code: Int, val type: String, val body: ByteArray) {
    fun text() = String(body, Charsets.UTF_8)

    /** What a web page says, in a line: its title and text without the HTML (for problem reports). */
    fun gist(max: Int = 400): String {
        val t = text()
        val title = Regex("(?is)<title>(.*?)</title>").find(t)?.groupValues?.get(1)?.trim().orEmpty()
        val body = t.replace(Regex("(?is)<(script|style)[^>]*>.*?</\\1>"), " ").replace(Regex("<[^>]+>"), " ")
            .replace("&nbsp;", " ").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&")
            .replace(Regex("\\s+"), " ").trim()
        return listOf(title, body.removePrefix(title).trim()).filter { it.isNotEmpty() }.joinToString(" · ").take(max)
    }
}

/** Plain HTTP, following redirects by hand (Google's script links redirect a POST to a GET). */
object Net {
    fun get(url: String, timeoutMs: Int = 15_000): Reply = send(url, null, null, timeoutMs)

    fun post(url: String, body: ByteArray, type: String, timeoutMs: Int = 60_000): Reply = send(url, body, type, timeoutMs)

    private fun send(url: String, body: ByteArray?, type: String?, timeoutMs: Int, hops: Int = 0): Reply {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = timeoutMs
            c.readTimeout = timeoutMs
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", "SippelPlumbing/2 (Android)")
            if (body != null) {
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", type)
                c.outputStream.use { it.write(body) }
            }
            val code = c.responseCode
            if (code in 300..399 && hops < 5) {
                val next = c.getHeaderField("Location") ?: error("Redirect without a location")
                val abs = URL(URL(url), next).toString()
                // 307/308 keep the POST; 301/302/303 become a GET, as browsers do.
                return if (code == 307 || code == 308) send(abs, body, type, timeoutMs, hops + 1)
                else send(abs, null, null, timeoutMs, hops + 1)
            }
            val stream = if (code >= 400) c.errorStream else c.inputStream
            return Reply(code, c.contentType ?: "", stream?.use { it.readBytes() } ?: ByteArray(0))
        } catch (e: IOException) {
            throw IOException("Couldn't reach ${URL(url).host}: ${e.message ?: e.javaClass.simpleName}", e)
        } finally {
            c.disconnect()
        }
    }
}
