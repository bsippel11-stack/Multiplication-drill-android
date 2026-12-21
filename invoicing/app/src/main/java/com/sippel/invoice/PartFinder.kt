package com.sippel.invoice

import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.BadRequestException
import com.anthropic.errors.OverloadedException
import com.anthropic.errors.PermissionDeniedException
import com.anthropic.errors.RateLimitException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.models.messages.Message
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.OutputConfig
import com.anthropic.models.messages.StopReason
import com.anthropic.models.messages.UserLocation
import com.anthropic.models.messages.WebSearchTool20260318
import org.json.JSONObject
import java.time.Duration

/**
 * Asks Claude to find a part ("the cheapest Kohler toilet at Home Depot") with a web search of
 * Home Depot's and Ferguson's sites. Claude only finds the product and its page; the app then
 * opens that page and reads today's price itself, as for every other part.
 *
 * Uses your own API key (Settings). About 2–3¢ a search on Claude Haiku 5.5.
 */
object PartFinder {

    /** One product Claude found. [price] is from the search results, so it can be out of date. [store]: as Claude named it. */
    data class Pick(val name: String, val shop: Parts.Shop?, val url: String, val price: Double?, val note: String,
                    val store: String = shop?.title.orEmpty(),
                    /** Latest estimated delivery to him, "2026-12-29"; "" when it's in stock nearby to pick up. */
                    val delivery: String = "",
                    /** "12 in stock at Crystal Lake", "in stock at Algonquin (6 mi)", "ships only"… */
                    val stock: String = "")

    /** Claude's answer: the products (cheapest first when price was asked for), and a note on the search. */
    data class Answer(val picks: List<Pick>, val note: String) {
        val found get() = picks.filter { it.url.isNotEmpty() }
    }

    class Failed(message: String, cause: Throwable? = null) : Exception(message, cause)

    const val HAIKU = "claude-haiku-5-5"
    const val SONNET = "claude-sonnet-5-5"

    /** Searches Claude may make per request ($10 per 1,000 searches, so at most 12 cents). 3 was too few (it ran out). */
    const val MAX_SEARCHES = 12L

    private val SYSTEM = """
You help a plumber in McHenry County, Illinois (Crystal Lake area) find parts to buy.
Where to look, in this order:
1. Home Depot (homedepot.com) and Ferguson (ferguson.com): his usual stores.
2. If it isn't there: Menards (menards.com), Lowe's (lowes.com), Ace Hardware (acehardware.com) and other stores near him.
3. Then online: SupplyHouse.com, the maker's own site, Amazon and other online sellers.
If he names a store, look there first.
His Home Depot store is given with the request. Only pick products the store still sells: never one that is
discontinued or whose page says "no longer available", "this item is unavailable" or "discontinued". If what he asked
for is discontinued, find its current replacement (same size and type, the maker's new model) and say so in "note".
Prefer products in stock for pickup at his store; if it isn't there, the closest stores that have it (say which and how far).
"Cheapest" means the lowest-priced product that really is what he asked for (a whole toilet, not a seat or a part for one).
If he asks for the best price, or to compare or list, give several options from different stores (up to 6), cheapest first.
Otherwise give the one best match (you may add one or two others if his usual stores don't have it).
You have up to $MAX_SEARCHES web searches in all: short searches, one at a time, like "Kohler toilet homedepot.com".
Every url must be the product's own page (homedepot.com/p/..., ferguson.com/product/..., etc.), not a search page.
Answer with only this JSON, nothing else:
{"options": [{"name": "short product name with brand and model", "store": "store name", "url": "product page link",
  "price": price in dollars as a number or null if not shown, "note": "one short sentence, e.g. replaces the discontinued XYZ",
  "stock": "what the store shows for pickup, e.g. 12 in stock at Crystal Lake / in stock at Algonquin, 6 mi / ships only / unknown",
  "delivery": "YYYY-MM-DD: the LATEST estimated delivery date to Crystal Lake, IL 60014 if it has to be shipped
   (use the store's estimate, or its shipping time counted from today); empty if it's in stock at a store nearby"}],
 "note": "one short sentence about the search"}
If you can't find it anywhere, give "options": [] and say why in "note".
""".trimIndent()

    /** Step-by-step report of the last search, for "Copy details". */
    @Volatile var lastReport: String = ""

    private fun describe(m: Message): String = buildString {
        append("stop_reason=").append(m.stopReason().map { it.toString() }.orElse("none"))
        append(" usage=").append(m.usage().toString().replace(Regex("\\s+"), " ").take(300))
        for (b in m.content()) {
            append("\n    block: ")
            when {
                b.isText() -> append("text: ").append(b.asText().text().take(1500))
                b.isThinking() -> append("thinking")
                b.isServerToolUse() -> append("server_tool_use: ").append(b.asServerToolUse()._input().toString().take(300))
                b.isWebSearchToolResult() -> append("web_search_tool_result: ").append(b.asWebSearchToolResult().content().toString().take(400))
                else -> append(b.toString().take(200))
            }
        }
    }

    /** Runs on a background thread (it waits on the network). */
    fun find(apiKey: String, model: String, request: String, baseUrl: String? = null, homeStore: String = ""): Answer {
        val log = StringBuilder()
        val t0 = System.currentTimeMillis()
        fun note(s: String) { log.append("[").append((System.currentTimeMillis() - t0) / 100 / 10.0).append("s] ").append(s).append('\n') }
        note("Claude part search · app ${BuildConfig.VERSION_NAME} · model $model")
        note("request: \"$request\"")
        note("key: ${if (apiKey.startsWith("sk-ant-")) "starts sk-ant-" else "DOESN'T start with sk-ant-"}, ${apiKey.length} characters")
        fun fail(msg: String, e: Throwable? = null): Nothing {
            if (e != null) {
                note("error: ${e.javaClass.name}: ${e.message}")
                if (e is AnthropicServiceException) note("http status: ${e.statusCode()}")
                e.stackTrace.take(10).forEach { log.append("    at ").append(it).append('\n') }
                e.cause?.let { note("caused by: ${it.javaClass.name}: ${it.message}") }
            }
            note("result: $msg")
            lastReport = log.toString()
            throw Failed(msg, e)
        }
        val client = try {
            AnthropicOkHttpClient.builder()
                .apiKey(apiKey)
                .timeout(Duration.ofSeconds(90))
                .apply { if (baseUrl != null) baseUrl(baseUrl) }
                .build()
        } catch (e: Throwable) { fail("Couldn't start the Claude connection.", e) }
        try {
            val params = MessageCreateParams.builder()
                .model(model)
                .maxTokens(4000L)
                .system(SYSTEM)
                .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.LOW).build())
                .addTool(WebSearchTool20260318.builder()
                    .maxUses(MAX_SEARCHES)
                    .userLocation(UserLocation.builder().city("Crystal Lake").region("Illinois").country("US")
                        .timezone("America/Chicago").build())
                    .build())
                .addUserMessage("Today is ${java.time.LocalDate.now()}. His Home Depot store: ${homeStore.ifBlank { "Crystal Lake, IL" }}. $request")
            note("sending…")
            var response: Message = client.messages().create(params.build())
            note("answer 1: " + describe(response))
            // A long search can pause; send it back as it is and the search picks up where it was.
            var resumes = 0
            while (response.stopReason().orElse(null) == StopReason.PAUSE_TURN && resumes < 4) {
                params.addMessage(response)
                response.container().ifPresent { params.container(it.id()) }
                response = client.messages().create(params.build())
                resumes++
                note("answer ${resumes + 1} (resumed): " + describe(response))
            }
            when (response.stopReason().orElse(null)) {
                StopReason.REFUSAL -> fail("Claude wouldn't search for that. Try wording it differently.")
                StopReason.PAUSE_TURN -> fail("The search took too long. Try again, or say it more simply.")
                StopReason.MAX_TOKENS -> fail("Claude's answer was cut off. Try again.")
                else -> {}
            }
            val text = response.content().mapNotNull { b -> b.text().orElse(null)?.text() }.joinToString("\n")
            val answer = parse(text) ?: fail("Couldn't understand Claude's answer. Try again.")
            if (Regex("usage limit|max_uses|ran out of searches", RegexOption.IGNORE_CASE).containsMatchIn(text))
                note("note: Claude used up its $MAX_SEARCHES searches")
            if (answer.picks.isEmpty()) note("picked: nothing. note=\"${answer.note}\"")
            for (p in answer.picks) note("picked: name=\"${p.name}\" store=${p.store} url=${p.url.ifEmpty { "(none)" }} price=${p.price} note=\"${p.note}\"")
            lastReport = log.toString()
            return answer
        } catch (e: Failed) {
            throw e
        } catch (e: UnauthorizedException) {
            fail("The Claude API key isn't right. Check it in Settings.", e)
        } catch (e: PermissionDeniedException) {
            fail("That API key can't use Claude: ${e.message}", e)
        } catch (e: RateLimitException) {
            fail("Too many searches at once. Wait a minute and try again.", e)
        } catch (e: OverloadedException) {
            fail("Claude is busy right now. Try again in a minute.", e)
        } catch (e: BadRequestException) {
            val m = e.message.orEmpty()
            fail(if ("credit balance" in m) "Out of Claude credits. Add some at platform.claude.com › Billing." else "Claude said: $m", e)
        } catch (e: AnthropicServiceException) {
            fail("Claude had a problem: ${e.message}", e)
        } catch (e: AnthropicIoException) {
            fail("No connection to Claude. Check the internet.", e)
        } catch (e: Throwable) {
            fail("Something went wrong in the app: ${e.javaClass.simpleName}: ${e.message}", e)
        } finally {
            runCatching { client.close() }
        }
    }

    /** Reads the JSON at the end of Claude's answer: {"options": [...], "note"}, or one product on its own. */
    fun parse(text: String): Answer? {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val o = runCatching { JSONObject(text.substring(start, end + 1)) }.getOrNull() ?: return null
        val list = o.optJSONArray("options")
        val picks = if (list != null) (0 until list.length()).mapNotNull { list.optJSONObject(it)?.let(::pick) }
            else listOf(pick(o))
        return Answer(picks.filter { it.url.isNotEmpty() || list == null }, o.optString("note").trim())
    }

    private fun pick(o: JSONObject): Pick {
        val url = o.optString("url").trim().takeIf { it.startsWith("https://") }.orEmpty()
        val store = o.optString("store").trim()
        val lower = store.lowercase()
        val shop = Parts.shopOf(url) ?: when {
            "ferguson" in lower -> Parts.Shop.FERGUSON
            "home" in lower -> Parts.Shop.HOME_DEPOT
            "menards" in lower -> Parts.Shop.MENARDS
            "lowe" in lower -> Parts.Shop.LOWES
            "ace" in lower -> Parts.Shop.ACE
            else -> null
        }
        val price = if (o.isNull("price")) null else o.optDouble("price").takeIf { !it.isNaN() && it > 0 }
        val delivery = o.optString("delivery").trim().takeIf { Regex("\\d{4}-\\d{2}-\\d{2}").matches(it) }.orEmpty()
        return Pick(o.optString("name").trim(), shop, url, price, o.optString("note").trim(), store.ifBlank { shop?.title.orEmpty() }, delivery,
            o.optString("stock").trim())
    }
}
