package com.sippel.invoice

import android.content.Context
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale

/**
 * The parts you price often: a few questions pick the exact product (brand, size, fuel...), the
 * store follows the brand, and each one brings its standard fittings along (a water heater always
 * needs 2 ProPress dielectrics and 5 ft of copper). Each exact product is linked once, by you,
 * from the store's search; after that its page is opened in the background to read the price.
 */
object Parts {

    enum class Shop(val title: String) {
        HOME_DEPOT("Home Depot"), FERGUSON("Ferguson"), MENARDS("Menards"), LOWES("Lowe's"), ACE("Ace Hardware"),
        /** Anywhere else (Amazon, SupplyHouse...): its search is a Google Shopping search. */
        ONLINE("Online");

        /** The store's search; [cheapest]: sorted by price, low to high (Home Depot). */
        fun searchUrl(query: String, cheapest: Boolean = false): String {
            val q = URLEncoder.encode(query, "UTF-8")
            return when (this) {
                HOME_DEPOT -> "https://www.homedepot.com/s/" + q.replace("+", "%20") +
                    (if (cheapest) "?sortby=price&sortorder=asc" else "")
                FERGUSON -> "https://www.ferguson.com/search/?q=$q"
                MENARDS -> "https://www.menards.com/main/search.html?search=$q"
                LOWES -> "https://www.lowes.com/search?searchTerm=$q"
                ACE -> "https://www.acehardware.com/search?query=$q"
                ONLINE -> "https://www.google.com/search?tbm=shop&q=$q"
            }
        }

        companion object {
            fun of(name: String?) = entries.firstOrNull { it.name == name }
        }
    }

    class Question(val title: String, val options: List<String>, val askIf: (Map<String, String>) -> Boolean = { true })

    /** A fitting or pipe that always goes with the product. [shop] null: you pick when linking it. */
    class Extra(val key: String, val name: String, val qty: Int, val query: String, val shop: Shop? = null)

    class Product(
        val name: String,
        val questions: List<Question>,
        val shop: (Map<String, String>) -> Shop,
        val describe: (Map<String, String>) -> String,
        val query: (Map<String, String>) -> String,
        val extras: List<Extra> = emptyList(),
    ) {
        /** The questions still to ask, given the answers so far. */
        fun next(answers: Map<String, String>) = questions.firstOrNull { it.title !in answers && it.askIf(answers) }

        fun key(answers: Map<String, String>) =
            (listOf(name) + questions.filter { it.askIf(answers) }.map { answers[it.title].orEmpty() }).joinToString("|")

        /** Everything to price for one of these: the product, then its extras. */
        fun parts(answers: Map<String, String>): List<Part> =
            listOf(Part(key(answers), describe(answers), 1, query(answers), shop(answers))) +
                extras.map { Part(it.key, it.name, it.qty, it.query, it.shop) }
    }

    /** One thing to buy. */
    data class Part(val key: String, val name: String, val qty: Int, val query: String, val shop: Shop?, val cheapest: Boolean = false)

    private const val BRAND = "Brand"
    private const val SIZE = "Size"
    private const val FUEL = "Gas or electric"
    private const val VENT = "Venting"
    private const val HP = "Horsepower"

    val WATER_HEATER = Product(
        name = "Water heater",
        questions = listOf(
            Question(BRAND, listOf("Rheem", "Bradford White")),
            Question(SIZE, listOf("30 gal", "40 gal", "50 gal", "75 gal")),
            Question(FUEL, listOf("Gas", "Electric")),
            Question(VENT, listOf("Atmospheric", "Power vent", "Direct vent")) { it[FUEL] == "Gas" },
        ),
        // Bradford White is sold at Ferguson; Rheem at Home Depot.
        shop = { if (it[BRAND] == "Bradford White") Shop.FERGUSON else Shop.HOME_DEPOT },
        describe = { a ->
            "${a[BRAND]} ${a[SIZE]} ${a[FUEL]!!.lowercase()}" + (a[VENT]?.let { ", ${it.lowercase()}" } ?: "") + " water heater"
        },
        query = { a ->
            "${a[BRAND]} ${a[SIZE]!!.replace(" gal", " gallon")} ${a[FUEL]!!.lowercase()}" +
                (a[VENT]?.let { if (it == "Atmospheric") " atmospheric vent" else " ${it.lowercase()}" } ?: "") + " water heater"
        },
        extras = listOf(
            Extra("ProPress dielectric 3/4", "3/4\" ProPress dielectric", 2, "3/4 in. ProPress dielectric union"),
            Extra("Copper 3/4 5ft", "3/4\" copper pipe, 5 ft", 1, "3/4 in. x 5 ft. copper pipe"),
        ),
    )

    val DISPOSAL = Product(
        name = "Garbage disposal",
        questions = listOf(Question(HP, listOf("1/3 HP", "1/2 HP", "3/4 HP", "1 HP"))),
        shop = { Shop.HOME_DEPOT },
        describe = { "InSinkErator ${it[HP]} garbage disposal" },
        query = { "InSinkErator ${it[HP]} garbage disposal" },
    )

    val SUMP_PUMP = Product(
        name = "Sump pump",
        questions = listOf(Question(HP, listOf("1/3 HP", "1/2 HP", "3/4 HP"))),
        shop = { Shop.FERGUSON },
        describe = { "Zoeller ${it[HP]} sump pump" },
        query = { "Zoeller ${it[HP]} sump pump" },
        extras = listOf(
            Extra("PVC 1-1/2 10ft", "1-1/2\" PVC pipe, 10 ft", 1, "1-1/2 in. x 10 ft. PVC pipe"),
            Extra("PVC male adapter 1-1/2", "1-1/2\" PVC male threaded adapter", 1, "1-1/2 in. PVC male adapter MPT x slip"),
            Extra("Quiet check valve 1-1/2", "1-1/2\" quiet check valve", 1, "1-1/2 in. quiet check valve sump pump"),
        ),
    )

    val PRODUCTS = listOf(WATER_HEATER, DISPOSAL, SUMP_PUMP)

    /** McHenry County: Illinois 6.25% + RTA 0.75%. Changeable in Settings. */
    const val DEFAULT_TAX = "7.0"

    /** A priced line: the part, its price each, and where it came from. */
    data class Priced(val part: Part, val each: Double, val title: String, val shop: Shop?)

    data class Totals(val subtotal: Double, val tax: Double, val total: Double)

    fun totals(lines: List<Priced>, taxPercent: Double): Totals {
        val sub = round(lines.sumOf { it.each * it.part.qty })
        val tax = round(sub * taxPercent / 100)
        return Totals(sub, tax, round(sub + tax))
    }

    fun round(v: Double) = Math.round(v * 100) / 100.0

    fun money(v: Double) = "$" + String.format(Locale.US, "%,.2f", v)

    /** The tax rate as typed ("7", "7.25%"), or null. */
    fun taxRate(s: String): Double? = s.replace("%", "").trim().toDoubleOrNull()?.takeIf { it in 0.0..20.0 }

    /** What the page-reading script found. */
    data class Found(val price: Double?, val title: String, val url: String, val guess: Double?)

    /** Reads [PRICE_SCRIPT]'s answer (as evaluateJavascript hands it back: a JSON string inside quotes). */
    fun parseFound(raw: String?): Found? {
        if (raw.isNullOrBlank() || raw == "null") return null
        val inner = runCatching { org.json.JSONTokener(raw).nextValue() }.getOrNull()
        val o = when (inner) {
            is String -> runCatching { JSONObject(inner) }.getOrNull()
            is JSONObject -> inner
            else -> null
        } ?: return null
        fun d(k: String) = if (o.has(k) && !o.isNull(k)) o.optDouble(k).takeIf { !it.isNaN() && it > 0 } else null
        return Found(d("price"), o.optString("title"), o.optString("url"), d("guess"))
    }

    /**
     * Runs in the store's page: the product's price from its structured data (JSON-LD offers, the
     * same thing Google reads), else from price meta tags; else a guess from the first $ amount
     * shown in something called "price", for you to check.
     */
    val PRICE_SCRIPT = """
(function(){
 function num(v){ if(v==null) return null; var n=parseFloat(String(v).replace(/[^0-9.]/g,'')); return (isFinite(n)&&n>0)?n:null; }
 var out={title:document.title||'',url:location.href,price:null,guess:null};
 function offer(of){ if(!of) return null; if(Array.isArray(of)) of=of[0]; if(!of) return null;
   var p=num(of.price)||num(of.lowPrice); if(p) return p;
   var s=of.priceSpecification; if(s){ if(Array.isArray(s)) s=s[0]; if(s) return num(s.price); } return null; }
 function walk(o){ if(!o||typeof o!=='object') return null;
   if(Array.isArray(o)){ for(var i=0;i<o.length;i++){ var r=walk(o[i]); if(r) return r; } return null; }
   var t=o['@type']; var isP=(t==='Product')||(Array.isArray(t)&&t.indexOf('Product')>=0)||(t==='ProductGroup');
   if(isP){ var p=offer(o.offers); if(p){ if(o.name) out.title=o.name; return p; } }
   if(o['@graph']) return walk(o['@graph']); return null; }
 var s=document.querySelectorAll('script[type="application/ld+json"]');
 for(var i=0;i<s.length;i++){ try{ var p=walk(JSON.parse(s[i].textContent)); if(p){ out.price=p; return JSON.stringify(out); } }catch(e){} }
 var m=document.querySelector('meta[itemprop="price"],meta[property="product:price:amount"],meta[property="og:price:amount"]');
 if(m){ var p2=num(m.getAttribute('content')); if(p2){ out.price=p2; return JSON.stringify(out); } }
 var els=document.querySelectorAll('[itemprop="price"],[class*="price"],[class*="Price"],[data-testid*="price"],[data-automation-id*="price"]');
 for(var j=0;j<els.length&&j<80;j++){ var tx=(els[j].innerText||'').replace(/\s+/g,' ');
   var mm=tx.match(/\$\s?([0-9][0-9,]*(\.[0-9]{2})?)/); if(mm){ out.guess=num(mm[1]); if(out.guess) break; } }
 return JSON.stringify(out);
})()
""".trimIndent()

    // ---- Is it sold, and in stock at your store? ----

    enum class StockState { IN_STOCK, LIMITED, OUT, DISCONTINUED, UNKNOWN }

    /** What the product page says about your store. [qty]: how many, if it says. [detail]: the words on the page. */
    data class Stock(val state: StockState, val qty: Int? = null, val where: String = "", val detail: String = "") {
        val bad get() = state == StockState.OUT || state == StockState.DISCONTINUED
        fun text(): String = when (state) {
            StockState.IN_STOCK -> "✓ " + (qty?.let { "$it in stock" } ?: "In stock") + (if (where.isNotBlank()) " at $where" else " at your store")
            StockState.LIMITED -> "⚠ Limited stock" + (if (where.isNotBlank()) " at $where" else "") + (qty?.let { " ($it)" } ?: "")
            StockState.OUT -> "✗ Not in stock at your store" + (if (detail.isNotBlank()) " (\"$detail\")" else "")
            StockState.DISCONTINUED -> "✗ Discontinued / no longer sold" + (if (detail.isNotBlank()) " (\"$detail\")" else "")
            StockState.UNKNOWN -> "Stock not shown on the page"
        }
    }

    /**
     * Runs in the product page: the structured availability (InStock, OutOfStock, Discontinued)
     * and the lines about pickup stock ("12 in stock at Crystal Lake", "Out of Stock",
     * "This item is unavailable"). Only the top of the page is read, not reviews or Q&A.
     */
    val STOCK_SCRIPT = """
(function(){
 var out={schema:'',hits:[]};
 function walk(o){ if(!o||typeof o!=='object') return; if(Array.isArray(o)){ o.forEach(walk); return; }
   var of=o.offers; if(of){ if(Array.isArray(of)) of=of[0]; if(of&&of.availability) out.schema=String(of.availability); }
   if(o['@graph']) walk(o['@graph']); }
 document.querySelectorAll('script[type="application/ld+json"]').forEach(function(s){ try{ walk(JSON.parse(s.textContent)); }catch(e){} });
 var t=((document.body&&document.body.innerText)||'').replace(/\s+/g,' ');
 var cut=t.search(/Customer Reviews|Questions & Answers|Questions and Answers|Specifications/i); if(cut>2000) t=t.substring(0,cut);
 var res=[/\d+\s+in stock(\s+at\s+[A-Za-z .'-]{2,40})?/ig,/limited stock[^.|]{0,40}/ig,/out of stock[^.|]{0,40}/ig,
   /not (?:available|sold) (?:at|in)[^.|]{0,40}/ig,/unavailable at[^.|]{0,40}/ig,/(?:this (?:item|product) is (?:currently )?unavailable)/ig,
   /no longer (?:available|sold|carried)[^.|]{0,30}/ig,/discontinued/ig];
 res.forEach(function(r){ var m; var n=0; while((m=r.exec(t))&&n<3){ out.hits.push(m[0].trim()); n++; } });
 return JSON.stringify(out);
})()
""".trimIndent()

    /** Reads [STOCK_SCRIPT]'s answer (a JSON string inside quotes, as evaluateJavascript gives it). */
    fun parseStock(raw: String?): Stock {
        val inner = runCatching { org.json.JSONTokener(raw ?: "").nextValue() }.getOrNull()
        val o = when (inner) { is String -> runCatching { JSONObject(inner) }.getOrNull(); is JSONObject -> inner; else -> null }
            ?: return Stock(StockState.UNKNOWN)
        val schema = o.optString("schema").substringAfterLast('/').lowercase()
        val hits = o.optJSONArray("hits")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
        return stock(schema, hits)
    }

    fun stock(schema: String, hits: List<String>): Stock {
        val lower = hits.map { it.lowercase() }
        fun first(vararg words: String) = hits.firstOrNull { h -> words.any { h.lowercase().contains(it) } }
        val gone = first("no longer", "discontinued", "is unavailable", "currently unavailable")
        if (gone != null || schema == "discontinued") return Stock(StockState.DISCONTINUED, detail = gone.orEmpty().take(60))
        val count = hits.firstNotNullOfOrNull { Regex("(\\d+)\\s+in stock(?:\\s+at\\s+(.+))?", RegexOption.IGNORE_CASE).find(it) }
        val qty = count?.groupValues?.get(1)?.toIntOrNull()
        val where = count?.groupValues?.getOrNull(2).orEmpty().trim()
        if (qty != null && qty > 0) return Stock(if (lower.any { "limited" in it }) StockState.LIMITED else StockState.IN_STOCK, qty, where)
        val out = first("out of stock", "not available at", "not sold at", "not available in", "unavailable at")
        if (out != null || qty == 0 || schema == "outofstock" || schema == "soldout") return Stock(StockState.OUT, detail = out.orEmpty().take(60))
        if (lower.any { "limited stock" in it }) return Stock(StockState.LIMITED)
        return Stock(StockState.UNKNOWN)
    }

    /**
     * Your Home Depot store from the site's THD_LOCALIZER cookie ("1913+Crystal Lake - Crystal Lake, IL+"),
     * as "#1913 Crystal Lake, IL", and its zip. Null if no store is set.
     */
    fun homeDepotStore(cookies: String?): Pair<String, String>? {
        val raw = cookies?.split(';')?.map { it.trim() }?.firstOrNull { it.startsWith("THD_LOCALIZER=") }?.substringAfter('=') ?: return null
        val json = runCatching { JSONObject(java.net.URLDecoder.decode(raw, "UTF-8")) }.getOrNull() ?: return null
        val loc = json.optString("THD_LOCSTORE").replace('+', ' ').trim()
        val m = Regex("^(\\d+)\\s+(.*)$").find(loc) ?: return null
        val name = m.groupValues[2].substringAfter(" - ").ifBlank { m.groupValues[2] }.trim()
        return "#${m.groupValues[1]} $name" to json.optString("THD_STRFINDERZIP")
    }

    // ---- Looking for a new part, said plainly ----

    /** "find the cheapest Kohler toilet at Home Depot" → Kohler toilet, Home Depot, cheapest first. */
    data class Wish(val name: String, val shop: Shop?, val cheapest: Boolean)

    fun understand(text: String): Wish {
        var t = " " + text.trim().replace(Regex("[?.!]+$"), "") + " "
        val lower = t.lowercase()
        val shop = when {
            Regex("home ?depot|\\bhd\\b").containsMatchIn(lower) -> Shop.HOME_DEPOT
            "ferguson" in lower -> Shop.FERGUSON
            "menards" in lower -> Shop.MENARDS
            Regex("lowe'?s").containsMatchIn(lower) -> Shop.LOWES
            Regex("\\bace\\b").containsMatchIn(lower) -> Shop.ACE
            else -> null
        }
        val cheapest = Regex("cheapest|lowest[- ]price[d]?|least expensive|\\bcheap\\b|best price").containsMatchIn(lower)
        val drop = listOf(
            "(?:at|from|on|in) (?:the )?(?:home ?depot|hd|ferguson|menards|lowe'?s|ace(?: hardware)?)(?:'s)?(?: website| site)?",
            "home ?depot", "ferguson", "menards", "lowe'?s", "\\bace hardware\\b",
            "^\\s*(?:please )?(?:can you |could you )?(?:find|get|search(?: for)?|look(?: up| for)?|show)(?: me)?",
            "the cheapest", "cheapest", "lowest[- ]price[d]?", "least expensive", "best price(?: on| for)?", "\\bcheap\\b",
            "^\\s*(?:the|a|an)\\b",
        )
        for (d in drop) t = Regex(d, RegexOption.IGNORE_CASE).replace(t, " ")
        val name = t.replace(Regex("\\s+"), " ").trim().removePrefix("the ").removePrefix("a ").trim()
        return Wish(name.ifEmpty { text.trim() }, shop, cheapest)
    }

    // ---- Markup, remembered per category (Water heater, Sump pump...) ----

    /** A markup as typed: "25%" (on the cost) or "$150" (added). */
    data class Markup(val amount: Double, val percent: Boolean) {
        override fun toString() = if (percent) "${trimNum(amount)}%" else "$${trimNum(amount)}"
    }

    fun parseMarkup(s: String): Markup? {
        val t = s.trim()
        val n = t.replace("%", "").replace("$", "").replace(",", "").trim().toDoubleOrNull() ?: return null
        if (n < 0) return null
        return Markup(n, !t.contains("$"))
    }

    private fun trimNum(d: Double) = if (d == Math.floor(d)) d.toLong().toString() else d.toString()

    /** Cost with tax rounded up to the dollar, and your price: that plus the markup, in whole dollars. */
    fun sellPrice(costWithTax: Double, markup: Markup?): Pair<Long, Long> {
        val cost = Math.ceil(costWithTax - 0.000001).toLong()
        val m = markup ?: return cost to cost
        val price = if (m.percent) Math.ceil(cost * (1 + m.amount / 100) - 0.000001).toLong() else cost + Math.ceil(m.amount).toLong()
        return cost to price
    }

    private fun markups(c: Context) = c.applicationContext.getSharedPreferences("markup", Context.MODE_PRIVATE)

    fun markup(c: Context, category: String): Markup? = markups(c).getString(category.lowercase(), null)?.let(::parseMarkup)

    fun setMarkup(c: Context, category: String, m: Markup) = markups(c).edit().putString(category.lowercase(), m.toString()).apply()

    // ---- Remembered product links and prices ----

    /** A product page you picked; [name] is what you call it (the store's [title] can be long). */
    data class Link(val url: String, val title: String, val shop: Shop?, val price: Double?, val at: Long, val name: String = "")

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences("parts", Context.MODE_PRIVATE)

    fun link(c: Context, key: String): Link? {
        val s = prefs(c).getString(key, null) ?: return null
        val o = runCatching { JSONObject(s) }.getOrNull() ?: return null
        val url = o.optString("url").ifEmpty { return null }
        return Link(url, o.optString("title"), Shop.of(o.optString("shop")),
            if (o.has("price")) o.optDouble("price").takeIf { !it.isNaN() } else null, o.optLong("at"), o.optString("name"))
    }

    fun saveLink(c: Context, key: String, link: Link) {
        val o = JSONObject().put("url", link.url).put("title", link.title).put("at", link.at).put("name", link.name)
        link.shop?.let { o.put("shop", it.name) }
        link.price?.let { o.put("price", it) }
        prefs(c).edit().putString(key, o.toString()).apply()
    }

    fun forget(c: Context, keys: Collection<String>) = prefs(c).edit().apply { keys.forEach { remove(it) } }.apply()

    fun forgetAll(c: Context) = prefs(c).edit().clear().apply()

    fun linkedCount(c: Context) = prefs(c).all.size

    /** Every linked part, A to Z by name. */
    fun all(c: Context): List<Pair<String, Link>> =
        prefs(c).all.keys.mapNotNull { k -> link(c, k)?.let { k to it } }.sortedBy { label(it.first, it.second).lowercase() }

    /** What to show for a linked part. */
    fun label(key: String, l: Link) = l.name.ifBlank { if (key.startsWith(FAVORITE)) key.removePrefix(FAVORITE) else l.title }

    /** Parts you added yourself are kept under this prefix + their name. */
    const val FAVORITE = "fav|"

    /** Matches every word typed, in the name, the store's title or the store: "pvc 1-1/2", "ferguson valve". */
    fun matches(key: String, l: Link, search: String): Boolean {
        val hay = (label(key, l) + " " + l.title + " " + (l.shop?.title ?: "")).lowercase()
        return search.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }.all { it in hay }
    }

    /** The shop for a link's URL. */
    fun shopOf(url: String) = when {
        "homedepot.com" in url -> Shop.HOME_DEPOT
        "ferguson.com" in url -> Shop.FERGUSON
        "menards.com" in url -> Shop.MENARDS
        "lowes.com" in url -> Shop.LOWES
        "acehardware.com" in url -> Shop.ACE
        url.startsWith("http") -> Shop.ONLINE
        else -> null
    }
}
