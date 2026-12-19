package com.bsippel.yamaha.core

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLConnection

/** The little HTTP the receiver needs. Throws [IOException] on network errors and non-2xx replies. */
interface Http {
    fun get(url: String): String
    fun post(url: String, body: String, contentType: String): String
}

class HttpStatusException(val code: Int, url: String) : IOException("HTTP $code from $url")

/**
 * [Http] over HttpURLConnection. [open] lets the app bind requests to the Wi-Fi network,
 * so they still reach the receiver when mobile data is the phone's default route.
 */
class UrlHttp(
    private val timeoutMs: Int = 4000,
    /** Extra tries after a timeout or dropped connection (not after an HTTP error). */
    private val retries: Int = 0,
    private val open: (URL) -> URLConnection = { it.openConnection() },
) : Http {

    override fun get(url: String): String = retrying { request(url, null, null) }

    override fun post(url: String, body: String, contentType: String): String = retrying { request(url, body, contentType) }

    private fun retrying(block: () -> String): String {
        var tries = 0
        while (true) {
            try {
                return block()
            } catch (e: HttpStatusException) {
                throw e
            } catch (e: IOException) {
                if (tries++ >= retries) throw e
            }
        }
    }

    private fun request(url: String, body: String?, contentType: String?): String {
        val conn = open(URL(url)) as HttpURLConnection
        try {
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.useCaches = false
            if (body != null) {
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", contentType)
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            if (code !in 200..299) throw HttpStatusException(code, url)
            return conn.inputStream.use { input ->
                val bytes = input.readBytes()
                String(bytes, 0, minOf(bytes.size, 4_000_000), Charsets.UTF_8)
            }
        } finally {
            conn.disconnect()
        }
    }
}
