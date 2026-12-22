package com.bsippel.audiobooks

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import kotlin.concurrent.thread

class LookupTest {
    private val answer = """{"title": "The War Game 5", "author": "August Aird", "narrator": "Jeff Hays",
        "series": "The War Game", "seriesNumber": "5", "published": "2025-03-04", "publisher": "Soundbooth Theater",
        "summary": "<p>The war goes on.</p><p>Second &amp; last.</p>", "coverUrl": "https://m.media-amazon.com/images/I/x.jpg"}"""

    @Test fun readsTheAnswer() {
        val i = Lookup.parse("Here it is:\n```json\n$answer\n```")!!
        assertEquals("The War Game", i.series); assertEquals("5", i.seriesNumber); assertEquals("Jeff Hays", i.narrator)
        assertEquals("The war goes on.\n\nSecond & last.", i.summary)
        assertEquals(null, Lookup.parse("no json here"))
    }

    @Test fun readsGoogleBooks() {
        val body = """{"items":[{"volumeInfo":{"title":"X"}},{"volumeInfo":{"title":"The Traveler","authors":["A B","C D"],
            "publisher":"Pub","publishedDate":"2021","description":"Good <b>book</b>.",
            "imageLinks":{"thumbnail":"http://books.google.com/books/content?id=1&printsec=frontcover&img=1&zoom=1&edge=curl"}}}]}"""
        val g = Lookup.parseGoogle(body)!!
        assertEquals("The Traveler", g.title); assertEquals("A B, C D", g.author); assertEquals("Good book.", g.summary)
        assertEquals("https://books.google.com/books/content?id=1&printsec=frontcover&img=1&zoom=1&fife=w800", g.coverUrl)
    }

    /** A fake Claude that answers like the real one does with a web search: tool-use blocks, results, then the text. */
    @Test fun asksClaudeWithWebSearch() {
        var request = ""
        var beta = ""
        val socket = ServerSocket(0)
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val c = runCatching { socket.accept() }.getOrNull() ?: break
                c.use {
                    val input = it.getInputStream().buffered()
                    var length = 0
                    while (true) {
                        val line = StringBuilder()
                        while (true) { val b = input.read(); if (b < 0 || b == '\n'.code) break; if (b != '\r'.code) line.append(b.toChar()) }
                        if (line.isEmpty()) break
                        if (line.startsWith("Content-Length:", true)) length = line.toString().substringAfter(':').trim().toInt()
                        if (line.startsWith("anthropic-beta:", true)) beta = line.toString().substringAfter(':').trim()
                    }
                    val bytes = ByteArray(length).also { b -> var n = 0; while (n < length) n += input.read(b, n, length - n) }
                    request = String(bytes)
                    val body = JSONObject()
                        .put("id", "msg_1").put("type", "message").put("role", "assistant").put("model", "claude-opus-5-6")
                        .put("content", org.json.JSONArray()
                            .put(JSONObject().put("type", "server_tool_use").put("id", "srvtoolu_1").put("name", "web_search")
                                .put("input", JSONObject().put("query", "The War Game 5 August Aird audiobook")))
                            .put(JSONObject().put("type", "web_search_tool_result").put("tool_use_id", "srvtoolu_1")
                                .put("content", org.json.JSONArray().put(JSONObject().put("type", "web_search_result")
                                    .put("url", "https://www.audible.com/pd/The-War-Game-5").put("title", "The War Game 5")
                                    .put("encrypted_content", "abc").put("page_age", JSONObject.NULL))))
                            .put(JSONObject().put("type", "text").put("text", answer).put("citations", JSONObject.NULL)))
                        .put("stop_reason", "end_turn").put("stop_sequence", JSONObject.NULL)
                        .put("usage", JSONObject().put("input_tokens", 900).put("output_tokens", 120)
                            .put("server_tool_use", JSONObject().put("web_search_requests", 1)))
                        .toString().toByteArray()
                    it.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\n" +
                        "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n").toByteArray() + body)
                    it.getOutputStream().flush()
                }
            }
        }
        try {
            val info = Lookup.claude("sk-ant-test", Lookup.DEFAULT_MODEL, "Server path: downloads/rtorrent/The War Game 5.m4b",
                baseUrl = "http://127.0.0.1:${socket.localPort}")
            assertEquals("The War Game", info.series)
            assertEquals("2025-03-04", info.published)
            val sent = JSONObject(request)
            assertEquals("claude-opus-5-6", sent.getString("model"))
            assertEquals("web_search_20260318", sent.getJSONArray("tools").getJSONObject(0).getString("type"))
            assertEquals("default", sent.getString("fallbacks"))
            assertTrue(beta, beta.contains("server-side-fallback-2026-07-01"))
        } finally { socket.close() }
    }
}
