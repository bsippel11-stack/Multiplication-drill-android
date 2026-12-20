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

    /** What Claude found. [price] is from the search results, so it can be out of date. */
    data class Pick(val name: String, val shop: Parts.Shop?, val url: String, val price: Double?, val note: String)

    class Failed(message: String) : Exception(message)

    const val HAIKU = "claude-haiku-5-5"
    const val SONNET = "claude-sonnet-5-5"

    private val SYSTEM = """
You help a plumber in McHenry County, Illinois find parts at Home Depot (homedepot.com) and Ferguson (ferguson.com).
Search those sites for what they ask for. If they say "cheapest", pick the lowest-priced product that really is what
they asked for (a whole toilet, not a seat or a part for one). If they name no store, use Home Depot.
Pick one product and give the link to its own product page (not a search page).
Answer with only this JSON, nothing else:
{"name": "short product name with brand and model", "store": "Home Depot" or "Ferguson", "url": "product page link",
 "price": price in dollars as a number or null if not shown, "note": "one short sentence on why this one"}
If you can't find it, give "url": "" and say why in "note".
""".trimIndent()

    /** Runs on a background thread (it waits on the network). */
    fun find(apiKey: String, model: String, request: String, baseUrl: String? = null): Pick {
        val client = AnthropicOkHttpClient.builder()
            .apiKey(apiKey)
            .timeout(Duration.ofSeconds(90))
            .apply { if (baseUrl != null) baseUrl(baseUrl) }
            .build()
        try {
            val params = MessageCreateParams.builder()
                .model(model)
                .maxTokens(4000L)
                .system(SYSTEM)
                .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.LOW).build())
                .addTool(WebSearchTool20260318.builder()
                    .maxUses(3L)
                    .allowedDomains(listOf("homedepot.com", "ferguson.com"))
                    .build())
                .addUserMessage(request)
            var response: Message = client.messages().create(params.build())
            // A long search can pause; send it back as it is and the search picks up where it was.
            var resumes = 0
            while (response.stopReason().orElse(null) == StopReason.PAUSE_TURN && resumes < 4) {
                params.addMessage(response)
                response.container().ifPresent { params.container(it.id()) }
                response = client.messages().create(params.build())
                resumes++
            }
            when (response.stopReason().orElse(null)) {
                StopReason.REFUSAL -> throw Failed("Claude wouldn't search for that. Try wording it differently.")
                StopReason.PAUSE_TURN -> throw Failed("The search took too long. Try again, or say it more simply.")
                else -> {}
            }
            val text = response.content().mapNotNull { b -> b.text().orElse(null)?.text() }.joinToString("\n")
            return parse(text) ?: throw Failed("Couldn't understand Claude's answer. Try again.")
        } catch (e: UnauthorizedException) {
            throw Failed("The Claude API key isn't right. Check it in Settings.")
        } catch (e: PermissionDeniedException) {
            throw Failed("That API key can't use Claude: ${e.message}")
        } catch (e: RateLimitException) {
            throw Failed("Too many searches at once. Wait a minute and try again.")
        } catch (e: OverloadedException) {
            throw Failed("Claude is busy right now. Try again in a minute.")
        } catch (e: BadRequestException) {
            val m = e.message.orEmpty()
            throw Failed(if ("credit balance" in m) "Out of Claude credits. Add some at platform.claude.com › Billing." else "Claude said: $m")
        } catch (e: AnthropicServiceException) {
            throw Failed("Claude had a problem: ${e.message}")
        } catch (e: AnthropicIoException) {
            throw Failed("No connection to Claude. Check the internet.")
        } finally {
            client.close()
        }
    }

    /** Reads the JSON at the end of Claude's answer. */
    fun parse(text: String): Pick? {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val o = runCatching { JSONObject(text.substring(start, end + 1)) }.getOrNull() ?: return null
        val url = o.optString("url").trim().takeIf { it.startsWith("https://") }.orEmpty()
        val store = o.optString("store").lowercase()
        val shop = Parts.shopOf(url) ?: when {
            "ferguson" in store -> Parts.Shop.FERGUSON
            "home" in store -> Parts.Shop.HOME_DEPOT
            else -> null
        }
        val price = if (o.isNull("price")) null else o.optDouble("price").takeIf { !it.isNaN() && it > 0 }
        return Pick(o.optString("name").trim(), shop, url, price, o.optString("note").trim())
    }
}
