package com.bsippel.audiobooks

import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.models.beta.AnthropicBeta
import com.anthropic.models.beta.messages.BetaFallbacksParam
import com.anthropic.models.beta.messages.BetaMessage
import com.anthropic.models.beta.messages.BetaOutputConfig
import com.anthropic.models.beta.messages.BetaStopReason
import com.anthropic.models.beta.messages.BetaWebSearchTool20260318
import com.anthropic.models.beta.messages.MessageCreateParams
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Duration

/**
 * Finds a book's details (series and number, published date, publisher, the publisher's summary and a
 * cover picture): Claude with a web search first (with your API key), then Google Books (free, no key).
 */
object Lookup {
    data class Info(
        val title: String = "", val author: String = "", val narrator: String = "",
        val series: String = "", val seriesNumber: String = "", val published: String = "",
        val publisher: String = "", val summary: String = "", val coverUrl: String = "",
    )

    const val DEFAULT_MODEL = "claude-opus-5-6"
    val MODELS = listOf(
        "claude-opus-5-6" to "Claude Opus 5.6 (best, about 10–20¢ a book)",
        "claude-sonnet-5-6" to "Claude Sonnet 5.6 (about 5–10¢ a book)",
        "claude-haiku-5-5" to "Claude Haiku 5.5 (cheapest, about 2¢ a book)",
    )
    const val MAX_SEARCHES = 6L

    private val SYSTEM = """
You look up audiobooks for a personal audiobook library app. You get what is known about one audiobook file:
its file or folder name, the tags inside the file, and a guess from the name. Find the book with web searches
(Audible, Amazon, Goodreads, the publisher's or author's site) and answer with only this JSON, nothing else:
{"title": "the book's own title, without series or book number",
 "author": "author(s)", "narrator": "narrator(s) of the audiobook, or empty",
 "series": "series name, or empty if it isn't in a series", "seriesNumber": "its number in the series as text, e.g. 5 or 2.5, or empty",
 "published": "release date of the audiobook as YYYY-MM-DD (or YYYY-MM or YYYY if that is all you find)",
 "publisher": "the audiobook's publisher",
 "summary": "the publisher's summary (the blurb) as plain text, paragraphs separated by a blank line, no HTML",
 "coverUrl": "a direct link to a large cover image (.jpg/.png), e.g. the Audible/Amazon product image on m.media-amazon.com, or empty"}
Use the names and tags to pick the right book (for a numbered series, the right number). If you can't find it,
fill in what the names and tags show and leave the rest empty.
""".trimIndent()

    @Volatile var lastReport = ""

    /** Asks Claude. Runs on a background thread. Throws with a short message when it can't. */
    fun claude(apiKey: String, model: String, about: String, baseUrl: String? = null): Info {
        val log = StringBuilder()
        val t0 = System.currentTimeMillis()
        fun note(s: String) { log.append("[").append((System.currentTimeMillis() - t0) / 100 / 10.0).append("s] ").append(s).append('\n') }
        note("Claude book lookup · model $model · key ${if (apiKey.startsWith("sk-ant-")) "starts sk-ant-" else "doesn't start with sk-ant-"}, ${apiKey.length} characters")
        note("about: ${about.take(600)}")
        try {
            val client = AnthropicOkHttpClient.builder().apiKey(apiKey).timeout(Duration.ofSeconds(180))
                .apply { if (baseUrl != null) baseUrl(baseUrl) }.build()
            val params = MessageCreateParams.builder()
                .model(model)
                .maxTokens(8000L)
                .system(SYSTEM)
                .outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.LOW).build())
                .addTool(BetaWebSearchTool20260318.builder().maxUses(MAX_SEARCHES).build())
                .addUserMessage(about)
            // If Claude's safety check declines (very unlikely for a book), the server retries on another model.
            if (model.startsWith("claude-opus") || model.startsWith("claude-sonnet")) {
                params.addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01).fallbacks(BetaFallbacksParam.ofDefault())
            }
            var m: BetaMessage = client.beta().messages().create(params.build())
            note("answer: ${describe(m)}")
            var resumes = 0
            while (m.stopReason().orElse(null) == BetaStopReason.PAUSE_TURN && resumes < 3) {
                params.addMessage(m)
                m.container().ifPresent { params.container(it.id()) }
                m = client.beta().messages().create(params.build())
                resumes++
                note("answer ${resumes + 1}: ${describe(m)}")
            }
            when (m.stopReason().orElse(null)) {
                BetaStopReason.REFUSAL -> throw IllegalStateException("Claude declined to look this book up.")
                BetaStopReason.PAUSE_TURN -> throw IllegalStateException("The search took too long.")
                else -> {}
            }
            val text = m.content().mapNotNull { b -> b.text().orElse(null)?.text() }.joinToString("\n")
            return parse(text) ?: throw IllegalStateException("Couldn't read Claude's answer.")
        } catch (e: Throwable) {
            note("error: ${e.javaClass.name}: ${e.message}")
            if (e is AnthropicServiceException) note("http status: ${e.statusCode()}")
            throw e
        } finally {
            lastReport = log.toString()
        }
    }

    private fun describe(m: BetaMessage) = buildString {
        append("stop=").append(m.stopReason().map { it.toString() }.orElse("none"))
        append(" usage=").append(m.usage().toString().replace(Regex("\\s+"), " ").take(240))
        m.content().forEach { b ->
            b.text().ifPresent { append("\n    text: ").append(it.text().take(800)) }
        }
    }

    /** The JSON object in Claude's answer (it may have words or ``` around it). */
    fun parse(text: String): Info? {
        val start = text.indexOf('{'); val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val o = runCatching { JSONObject(text.substring(start, end + 1)) }.getOrNull() ?: return null
        fun s(k: String) = o.optString(k).takeUnless { it == "null" }.orEmpty().trim()
        return Info(s("title"), s("author"), s("narrator"), s("series"), s("seriesNumber").removePrefix("#").removePrefix("Book ").trim(),
            s("published"), s("publisher"), stripHtml(s("summary")), s("coverUrl"))
    }

    fun stripHtml(s: String): String = s
        .replace(Regex("(?i)<br\\s*/?>"), "\n").replace(Regex("(?i)</p>\\s*<p[^>]*>"), "\n\n")
        .replace(Regex("<[^>]+>"), "")
        .replace("&amp;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">")
        .replace(Regex("[ \t]+"), " ").replace(Regex("\n{3,}"), "\n\n").trim()

    // ---------- Google Books (free) ----------

    fun googleBooks(title: String, author: String): Info? {
        val q = buildString {
            append("intitle:").append(title)
            if (author.isNotBlank()) append(" inauthor:").append(author)
        }
        val url = "https://www.googleapis.com/books/v1/volumes?maxResults=5&printType=books&q=" + URLEncoder.encode(q, "UTF-8")
        val body = get(url)?.toString(Charsets.UTF_8) ?: return null
        return parseGoogle(body)
    }

    fun parseGoogle(body: String): Info? {
        val items = runCatching { JSONObject(body).optJSONArray("items") }.getOrNull() ?: return null
        if (items.length() == 0) return null
        // The first result with a description, else the first.
        val v = (0 until items.length()).map { items.getJSONObject(it).optJSONObject("volumeInfo") ?: JSONObject() }
            .let { list -> list.firstOrNull { it.optString("description").isNotBlank() } ?: list.first() }
        val authors = v.optJSONArray("authors")?.let { a -> (0 until a.length()).joinToString(", ") { a.getString(it) } }.orEmpty()
        val img = v.optJSONObject("imageLinks")?.let { it.optString("thumbnail").ifBlank { it.optString("smallThumbnail") } }.orEmpty()
            .replace("http://", "https://").replace("&edge=curl", "")
        return Info(title = v.optString("title"), author = authors, published = v.optString("publishedDate"),
            publisher = v.optString("publisher"), summary = stripHtml(v.optString("description")),
            coverUrl = if (img.isBlank()) "" else "$img&fife=w800")
    }

    // ---------- pictures ----------

    /** Downloads a picture to [to]; false if it isn't a picture. */
    fun saveImage(url: String, to: File): Boolean {
        if (!url.startsWith("http")) return false
        val bytes = get(url, image = true) ?: return false
        if (bytes.size < 1000) return false
        val opts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        if (opts.outWidth < 60) return false
        to.writeBytes(bytes)
        return true
    }

    private fun get(url: String, image: Boolean = false): ByteArray? = runCatching {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000; c.readTimeout = 30_000
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Android) Audiobooks")
        try {
            if (c.responseCode !in 200..299) return null
            if (image && c.contentType?.startsWith("image") == false) return null
            c.inputStream.use { it.readBytes() }
        } finally { c.disconnect() }
    }.getOrNull()
}
