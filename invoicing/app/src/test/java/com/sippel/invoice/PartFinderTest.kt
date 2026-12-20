package com.sippel.invoice

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.ServerSocket
import kotlin.concurrent.thread

class PartFinderTest {

    /** A one-route HTTP server: [answer] gets each request body, returns (status, body). Closes after each reply. */
    private class Fake(val answer: (String) -> Pair<Int, String>) : AutoCloseable {
        val socket = ServerSocket(0)
        val url = "http://127.0.0.1:${socket.localPort}"
        init {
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
                        }
                        val body = ByteArray(length).also { b -> var n = 0; while (n < length) n += input.read(b, n, length - n) }
                        val (status, reply) = answer(String(body))
                        val bytes = reply.toByteArray()
                        it.getOutputStream().write(("HTTP/1.1 $status X\r\nContent-Type: application/json\r\n" +
                            "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray() + bytes)
                        it.getOutputStream().flush()
                    }
                }
            }
        }
        override fun close() = socket.close()
    }

    @Test fun readsTheAnswer() {
        val p = PartFinder.parse("""Here you go:
            {"name": "Kohler Highline Classic", "store": "Home Depot", "url": "https://www.homedepot.com/p/123",
             "price": 229.0, "note": "Cheapest full Kohler toilet."}""")!!
        assertEquals("Kohler Highline Classic", p.name)
        assertEquals(Parts.Shop.HOME_DEPOT, p.shop)
        assertEquals(229.0, p.price!!, 0.0)
        val none = PartFinder.parse("""{"name": "", "store": "Ferguson", "url": "", "price": null, "note": "Not sold there."}""")!!
        assertEquals("", none.url)
        assertNull(none.price)
        assertEquals(Parts.Shop.FERGUSON, none.shop)
        assertNull(PartFinder.parse("no json here"))
    }

    /** A real-shaped answer; [searched] adds the web search blocks (server_tool_use + results) a real search returns. */
    private fun message(stop: String, text: String, searched: Boolean = false) = JSONObject()
        .put("id", "msg_1").put("type", "message").put("role", "assistant").put("model", "claude-haiku-5-5")
        .put("content", org.json.JSONArray().put(JSONObject().put("type", "text").put("text", text)).apply {
            if (searched) {
                put(JSONObject().put("type", "server_tool_use").put("id", "srvtoolu_1").put("name", "web_search")
                    .put("input", JSONObject().put("query", "kohler toilet")))
                put(JSONObject().put("type", "web_search_tool_result").put("tool_use_id", "srvtoolu_1")
                    .put("content", org.json.JSONArray().put(JSONObject().put("type", "web_search_result")
                        .put("url", "https://www.homedepot.com/p/1").put("title", "Kohler").put("encrypted_content", "abc")
                        .put("page_age", JSONObject.NULL))))
            }
        })
        .put("stop_reason", stop).put("stop_sequence", JSONObject.NULL)
        .put("usage", JSONObject().put("input_tokens", 10).put("output_tokens", 5))
        .toString()

    /** The real SDK against a stand-in server: request shape, the pause/resume loop, and the answer. */
    @Test fun asksClaudeThroughTheSdk() {
        val bodies = mutableListOf<JSONObject>()
        Fake { raw ->
            bodies += JSONObject(raw)
            200 to (if (bodies.size == 1) message("pause_turn", "Searching…", searched = true)
            else message("end_turn", """{"name": "Kohler Highline", "store": "Home Depot", "url": "https://www.homedepot.com/p/9", "price": 199, "note": "Lowest price."}"""))
        }.use { server ->
            val pick = PartFinder.find("sk-ant-test", PartFinder.HAIKU, "cheapest kohler toilet at home depot",
                server.url)
            assertEquals("Kohler Highline", pick.name)
            assertEquals("https://www.homedepot.com/p/9", pick.url)
            assertEquals(2, bodies.size)
            val first = bodies[0]
            assertEquals("claude-haiku-5-5", first.getString("model"))
            val tool = first.getJSONArray("tools").getJSONObject(0)
            assertEquals("web_search_20260318", tool.getString("type"))
            assertTrue(tool.getJSONArray("allowed_domains").toString().contains("homedepot.com"))
            assertEquals("low", first.getJSONObject("output_config").getString("effort"))
            // The resume sends the paused answer back as the assistant's turn.
            val msgs = bodies[1].getJSONArray("messages")
            assertEquals(2, msgs.length())
            assertEquals("assistant", msgs.getJSONObject(1).getString("role"))
            val report = PartFinder.lastReport
            assertTrue(report, "stop_reason=pause_turn" in report && "answer 2 (resumed)" in report && "block: server_tool_use" in report && "picked: name=\"Kohler Highline\"" in report)
        }
    }

    @Test fun badKeyIsExplained() {
        Fake { 401 to """{"type":"error","error":{"type":"authentication_error","message":"invalid x-api-key"}}""" }.use { server ->
        try {
            PartFinder.find("sk-ant-bad", PartFinder.HAIKU, "x", server.url)
            fail("should have failed")
        } catch (e: PartFinder.Failed) {
            assertTrue(e.message!!, e.message!!.contains("API key"))
            val report = PartFinder.lastReport
            assertTrue(report, "http status: 401" in report && "UnauthorizedException" in report && "key: starts sk-ant-" in report)
        }
        }
    }
}
