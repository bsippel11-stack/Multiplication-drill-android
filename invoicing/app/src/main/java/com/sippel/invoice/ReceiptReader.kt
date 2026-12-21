package com.sippel.invoice

import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.models.messages.Base64ImageSource
import com.anthropic.models.messages.ContentBlockParam
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.OutputConfig
import org.json.JSONObject
import java.time.Duration
import java.util.Base64

/**
 * Claude reads a receipt photo: the store, date, total and the items, so receipts can be
 * searched by product or dollar amount. Costs a fraction of a cent with Haiku.
 */
object ReceiptReader {

    data class Read(val store: String, val date: String, val total: String, val items: List<String>, val note: String = "",
                    /** One of [LogKind.RECEIPT_CATEGORIES], or "" if unsure. */
                    val category: String = "", val gallons: String = "")

    /** "car repair", "AUTO" → the app's own category names; "" if it's none of them. */
    fun category(s: String): String {
        val t = s.trim().lowercase()
        LogKind.RECEIPT_CATEGORIES.firstOrNull { it.lowercase() == t }?.let { return it }
        return when {
            t.isEmpty() -> ""
            "fuel" in t || "gas" in t -> "Gas"
            "car" in t || "truck" in t || "auto" in t || "repair" in t -> "Car repair"
            "tool" in t -> "Tools"
            "part" in t || "material" in t || "plumb" in t -> "Parts"
            "suppl" in t || "office" in t -> "Supplies"
            else -> "Other"
        }
    }

    private val SYSTEM = """
You read store receipts for a plumber. Read the photo and answer with only this JSON, nothing else:
{"store": "store name", "date": "YYYY-MM-DD or empty", "total": "the total paid as a number like 123.45, or empty",
 "items": ["each item as printed, with its price, e.g. 1/2in SharkBite coupling 2 @ 8.98 = 17.96"],
 "category": "Parts | Gas | Car repair | Tools | Supplies | Other",
 "gallons": "for fuel, the gallons as a number like 15.2; else empty",
 "note": "empty, or one short sentence if the photo is hard to read"}
Category: Parts = plumbing parts and materials for customers' jobs (pipe, fittings, valves, fixtures, water heaters).
Gas = fuel for the truck. Car repair = the truck: service, oil, tires, auto parts, car wash. Tools = tools and
equipment that last (drills, wrenches, drain snakes, blades, bits). Supplies = shop and office things not for one job
(gloves, rags, tape bought in bulk, paper). Other = anything else. A receipt with both: the category of most of the money.
""".trimIndent()

    /** Step-by-step report of the last read, for problem reports. */
    @Volatile var lastReport: String = ""

    /** Runs on a background thread. [jpeg]: the (shrunk) photo. Throws with a plain message if it can't. */
    fun read(apiKey: String, model: String, jpeg: ByteArray, baseUrl: String? = null): Read {
        val t0 = System.currentTimeMillis()
        val log = StringBuilder()
        fun note(s: String) { log.append("[").append((System.currentTimeMillis() - t0) / 100 / 10.0).append("s] ").append(s).append('\n') }
        note("receipt read · app ${BuildConfig.VERSION_NAME} · model $model · photo ${jpeg.size / 1024} KB")
        note("key: ${if (apiKey.startsWith("sk-ant-")) "starts sk-ant-" else "DOESN'T start with sk-ant-"}, ${apiKey.length} characters")
        val client = AnthropicOkHttpClient.builder().apiKey(apiKey).timeout(Duration.ofSeconds(60))
            .apply { if (baseUrl != null) baseUrl(baseUrl) }.build()
        try {
            val params = MessageCreateParams.builder()
                .model(model)
                .maxTokens(3000L)
                .system(SYSTEM)
                .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.LOW).build())
                .addUserMessageOfContentBlockParams(listOf(
                    ContentBlockParam.ofImage(Base64ImageSource.builder()
                        .data(Base64.getEncoder().encodeToString(jpeg))
                        .mediaType(Base64ImageSource.MediaType.IMAGE_JPEG).build()),
                    ContentBlockParam.ofText("Read this receipt."),
                ))
                .build()
            note("sending…")
            val m = client.messages().create(params)
            note("answer: stop_reason=${m.stopReason().map { it.toString() }.orElse("none")} usage=${m.usage().toString().take(200)}")
            val text = m.content().mapNotNull { b -> b.text().orElse(null)?.text() }.joinToString("\n")
            note("text: ${text.take(1500)}")
            val r = parse(text) ?: throw IllegalStateException("Couldn't understand Claude's reading of the receipt.")
            lastReport = log.toString()
            return r
        } catch (e: Throwable) {
            note("error: ${e.javaClass.name}: ${e.message}")
            lastReport = log.toString()
            throw e
        } finally {
            runCatching { client.close() }
        }
    }

    fun parse(text: String): Read? {
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val o = runCatching { JSONObject(text.substring(start, end + 1)) }.getOrNull() ?: return null
        val items = o.optJSONArray("items")?.let { a -> (0 until a.length()).map { a.optString(it).trim() }.filter { it.isNotEmpty() } }.orEmpty()
        val total = o.optString("total").replace("$", "").replace(",", "").trim().takeIf { it.toDoubleOrNull() != null }.orEmpty()
        val date = o.optString("date").trim().takeIf { Regex("\\d{4}-\\d{2}-\\d{2}").matches(it) }.orEmpty()
        val gallons = o.optString("gallons").trim().takeIf { it.toDoubleOrNull() != null }.orEmpty()
        return Read(o.optString("store").trim(), date, total, items, o.optString("note").trim(), category(o.optString("category")), gallons)
    }
}
