package com.sippel.invoice

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

/**
 * Prices a part, or a product with its fittings, when you ask: opens each product's page at
 * Home Depot or Ferguson (no login), reads the price off it, adds McHenry County tax and gives you
 * one number. The first time for a product, you pick it from the store's search; after that it's
 * looked up in the background.
 */
class PriceActivity : Activity() {

    private val main = Handler(Looper.getMainLooper())
    private val settings by lazy { Settings(this) }
    private val brand = Color.rgb(0x1D, 0x4E, 0x89)
    private val accent = Color.rgb(0x2E, 0x7D, 0x32)
    private val soft = Color.argb(0x22, 0x80, 0x80, 0x80)

    private lateinit var title: TextView
    private lateinit var info: TextView
    private lateinit var buttons: LinearLayout
    private lateinit var frame: FrameLayout
    private lateinit var web: WebView
    private lateinit var cover: LinearLayout
    private lateinit var coverText: TextView

    /** What's being priced, and what's been priced so far (same order). */
    private var parts: List<Parts.Part> = emptyList()
    private var priced: MutableList<Parts.Priced?> = mutableListOf()
    private var heading = ""
    private var describe = ""
    /** Has to be shipped: arrives by this day ("2026-12-29"), from where, and its page. "" = picked up locally. */
    private var arrives = ""
    private var orderStore = ""
    private var orderUrl = ""

    /** Called with what the price script found on the page, while waiting for one. */
    private var onPage: (() -> Unit)? = null
    private var poll: Runnable? = null

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Problems.install(this)
        title = TextView(this).apply { textSize = 20f; setTypeface(typeface, Typeface.BOLD); setTextColor(brand) }
        info = TextView(this).apply { textSize = 15f; setPadding(0, dp(4), 0, dp(4)) }
        buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(6))
            addView(title); addView(info); addView(buttons)
        }
        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.loadWithOverviewMode = true
            settings.useWideViewPort = true
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) { onPage?.invoke() }
            }
        }
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true)
        coverText = TextView(this).apply { textSize = 17f; gravity = Gravity.CENTER; setPadding(dp(20), dp(12), dp(20), dp(12)) }
        cover = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(resolveBackground())
            isClickable = true
            addView(ProgressBar(this@PriceActivity))
            addView(coverText)
            addView(button("Show the page", filled = false) { cover.visibility = View.GONE })
        }
        frame = FrameLayout(this).apply {
            addView(web, FrameLayout.LayoutParams(-1, -1))
            addView(cover, FrameLayout.LayoutParams(-1, -1))
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(top, LinearLayout.LayoutParams(-1, -2))
            addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        setContentView(root)
        root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val ime = insets.getInsets(WindowInsets.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            WindowInsets.CONSUMED
        }

        when (intent.getStringExtra(EXTRA_MODE)) {
            MODE_BROWSE -> browse(intent.getStringExtra(EXTRA_URL) ?: "https://www.homedepot.com/")
            MODE_NEW -> withTax { newPart() }
            MODE_PART -> withTax { onePart(intent.getStringExtra(EXTRA_KEY).orEmpty()) }
            else -> withTax { askProduct(intent.getIntExtra(EXTRA_PRODUCT, -1)) }
        }
    }

    override fun onDestroy() {
        stopPolling()
        web.destroy()
        super.onDestroy()
    }

    @Deprecated("Back button")
    override fun onBackPressed() {
        if (cover.visibility != View.VISIBLE && web.visibility == View.VISIBLE && web.canGoBack()) web.goBack()
        else @Suppress("DEPRECATION") super.onBackPressed()
    }

    private fun resolveBackground(): Int {
        val tv = TypedValue()
        return if (theme.resolveAttribute(android.R.attr.colorBackground, tv, true)) tv.data else Color.WHITE
    }

    // ---- Starting points ----

    /** Just the store's site, e.g. to set your Home Depot store (it's remembered in cookies). */
    private fun browse(url: String) {
        title.text = "Store website"
        info.text = "Pick your store on the site (Home Depot: top of the page). The app uses that store's prices."
        setButtons("Done" to { saveStore(); finish() })
        cover.visibility = View.GONE
        web.loadUrl(url)
    }

    /** Reads the Home Depot store picked on the site (its cookie) into Settings, for Claude. */
    private fun saveStore() {
        val s = Parts.homeDepotStore(android.webkit.CookieManager.getInstance().getCookie("https://www.homedepot.com")) ?: return
        settings.homeDepotStore = s.first + (if (s.second.isNotBlank()) " ${s.second}" else "")
        Problems.step("Home Depot store: ${s.first}")
        Toast.makeText(this, "Your Home Depot: ${s.first}", Toast.LENGTH_LONG).show()
    }

    private fun readStock(got: (Parts.Stock) -> Unit) = web.evaluateJavascript(Parts.STOCK_SCRIPT) { got(Parts.parseStock(it)) }

    /** Asks the tax rate the first time; McHenry County's is filled in. */
    private fun withTax(then: () -> Unit) {
        if (Parts.taxRate(settings.taxRate) != null) { then(); return }
        val e = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(Parts.DEFAULT_TAX)
            setSelection(text.length)
        }
        AlertDialog.Builder(this).setTitle("Sales tax rate (%)")
            .setMessage("McHenry County is 7.0% (Illinois 6.25% + RTA 0.75%). Check a receipt and change it if your store charges more. You can change it later in Settings.")
            .setView(e)
            .setPositiveButton("OK") { _, _ ->
                settings.taxRate = (Parts.taxRate(e.text.toString()) ?: 7.0).toString()
                then()
            }
            .setNegativeButton("Cancel") { _, _ -> finish() }
            .setCancelable(false).show()
    }

    private fun askProduct(index: Int) {
        val product = Parts.PRODUCTS.getOrNull(index)
        if (product == null) {
            AlertDialog.Builder(this).setTitle("Price what?")
                .setItems(Parts.PRODUCTS.map { it.name }.toTypedArray()) { _, i -> askProduct(i) }
                .setOnCancelListener { finish() }.show()
            return
        }
        title.text = product.name
        info.text = ""
        cover.visibility = View.GONE
        ask(product, mutableMapOf())
    }

    /** One question at a time; then prices the product and what goes with it. */
    private fun ask(product: Parts.Product, answers: MutableMap<String, String>) {
        val q = product.next(answers)
        if (q == null) {
            heading = product.name
            describe = product.parts(answers).first().name
            start(product.parts(answers))
            return
        }
        AlertDialog.Builder(this).setTitle("${product.name}: ${q.title.lowercase()}")
            .setItems(q.options.toTypedArray()) { _, i -> answers[q.title] = q.options[i]; ask(product, answers) }
            .setOnCancelListener { finish() }.show()
    }

    /** A part on your list: check its price now. */
    private fun onePart(key: String) {
        val l = Parts.link(this, key) ?: run { finish(); return }
        val name = Parts.label(key, l)
        heading = name
        describe = name
        start(listOf(Parts.Part(key, name, 1, name, l.shop)))
    }

    /** A part of your own: name it, pick the store, find it once. */
    private fun newPart() {
        title.text = "Add a part"
        cover.visibility = View.GONE
        val e = EditText(this).apply {
            hint = "e.g. find the cheapest Kohler toilet at Home Depot"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        AlertDialog.Builder(this).setTitle("What are you looking for?")
            .setMessage("Say it like you'd ask: the part, the store, and \"cheapest\" to sort by price.")
            .setView(e)
            .setPositiveButton("Search") { _, _ ->
                val said = e.text.toString().trim()
                if (said.isEmpty()) { finish(); return@setPositiveButton }
                val wish = Parts.understand(said)
                val go = { shop: Parts.Shop ->
                    val key = Parts.FAVORITE + wish.name
                    Parts.forget(this, listOf(key))
                    heading = wish.name
                    describe = wish.name
                    start(listOf(Parts.Part(key, wish.name, 1, wish.name, shop, wish.cheapest)))
                }
                if (settings.claudeKey.isNotBlank()) askClaude(said, wish, go)
                else if (wish.shop != null) go(wish.shop) else pickShop(wish.name, go)
            }
            .setNegativeButton("Cancel") { _, _ -> finish() }
            .setCancelable(false).show()
    }

    /** Claude searches the stores and picks the product; its page opens for you to check. */
    private fun askClaude(said: String, wish: Parts.Wish, searchMyself: (Parts.Shop) -> Unit) {
        title.text = "Asking Claude…"
        info.text = ""
        coverText.text = "Claude is searching Home Depot and Ferguson, then other stores if needed…\n\"$said\""
        cover.visibility = View.VISIBLE
        setButtons("Cancel" to { finish() })
        val key = settings.claudeKey
        val model = settings.claudeModel
        Thread {
            val r = runCatching { PartFinder.find(key, model, said, homeStore = settings.homeDepotStore) }
            main.post {
                if (isFinishing || isDestroyed) return@post
                val answer = r.getOrNull()
                val found = answer?.found.orEmpty()
                val usual = found.singleOrNull()?.takeIf { it.shop == Parts.Shop.HOME_DEPOT || it.shop == Parts.Shop.FERGUSON }
                if (usual != null) {
                    // One product at Home Depot or Ferguson: open it straight away to read today's price.
                    getSharedPreferences("claude", MODE_PRIVATE).edit().putString("last", PartFinder.lastReport).apply()
                    usePick(usual, wish)
                } else if (found.isNotEmpty()) {
                    getSharedPreferences("claude", MODE_PRIVATE).edit().putString("last", PartFinder.lastReport).apply()
                    showOptions(answer!!, wish, searchMyself)
                } else {
                    val why = (r.exceptionOrNull() as? PartFinder.Failed)?.message
                        ?: r.exceptionOrNull()?.let { "Something went wrong: ${it.message}" }
                        ?: "Claude couldn't find it" + (answer?.note?.takeIf { it.isNotBlank() }?.let { ": $it" } ?: ".")
                    // Not a PartFinder failure (e.g. it crashed before reporting): note it too.
                    r.exceptionOrNull()?.takeIf { it !is PartFinder.Failed }?.let { e ->
                        PartFinder.lastReport += "error outside the search: ${e.javaClass.name}: ${e.message}\n" +
                            e.stackTrace.take(10).joinToString("") { "    at $it\n" }
                    }
                    val failure = r.exceptionOrNull()
                    val report = Problems.report("Parts › Find a new part (Claude search: \"$said\")",
                        failure?.cause ?: failure, what = if (failure == null) why else null, extra = PartFinder.lastReport,
                        likely = if (failure != null) null else if ("usage limit" in why || "searches" in PartFinder.lastReport.substringAfterLast("note:", ""))
                            "Claude used up its ${PartFinder.MAX_SEARCHES} web searches before finding a product page."
                        else "Claude searched but didn't find a product that matched (no error in the app).")
                    Problems.save(this, report)
                    getSharedPreferences("claude", MODE_PRIVATE).edit().putString("last", report).apply()
                    AlertDialog.Builder(this).setTitle("No luck").setMessage(why)
                        .setPositiveButton("Search the store myself") { _, _ ->
                            if (wish.shop != null) searchMyself(wish.shop) else pickShop(wish.name, searchMyself)
                        }
                        .setNeutralButton("Copy details") { _, _ ->
                            copyReport(report)
                            finish()
                        }
                        .setNegativeButton("Cancel") { _, _ -> finish() }
                        .setCancelable(false).show()
                }
            }
        }.start()
    }

    /** Opens what Claude found to read today's price (Use this product), as one part. */
    private fun usePick(pick: PartFinder.Pick, wish: Parts.Wish) {
        restoreCover()
        // Replacing one product of a longer list (it was discontinued): only that one changes.
        replacing?.let { i ->
            replacing = null
            if (pick.delivery.isNotBlank()) { arrives = pick.delivery; orderStore = pick.store; orderUrl = pick.url }
            find(i, pick.shop ?: wish.shop ?: Parts.Shop.HOME_DEPOT, pick)
            return
        }
        val name = pick.name.ifBlank { wish.name }
        val shop = pick.shop ?: wish.shop ?: Parts.Shop.ONLINE
        val partKey = Parts.FAVORITE + name
        Parts.forget(this, listOf(partKey))
        heading = name
        describe = name
        arrives = pick.delivery
        orderStore = pick.store.ifBlank { shop.title }
        orderUrl = pick.url
        parts = listOf(Parts.Part(partKey, name, 1, wish.name, shop, wish.cheapest))
        priced = mutableListOf(null)
        find(0, shop, pick)
    }

    /** Several products (a price comparison, or not at his usual stores): pick one, or copy its link to order it. */
    private fun showOptions(answer: PartFinder.Answer, wish: Parts.Wish, searchMyself: (Parts.Shop) -> Unit) {
        val picks = answer.found
        Problems.step("Claude found ${picks.size} options")
        title.text = if (picks.size == 1) "Claude found this" else "Claude found ${picks.size} options"
        info.text = answer.note
        cover.visibility = View.VISIBLE
        cover.removeAllViews()
        cover.gravity = Gravity.TOP
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(24)) }
        cover.addView(ScrollView(this).apply { addView(col) }, LinearLayout.LayoutParams(-1, -1))
        fun text(s: String, size: Float, bold: Boolean = false) = TextView(this).apply {
            text = s; textSize = size
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(2), 0, dp(2))
        }
        if (picks.size > 1 && wish.cheapest) col.addView(text("Cheapest first. Prices are from the search; Use this reads today's price.", 13f))
        for (p in picks) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(soft) }
            }
            card.addView(text(p.name.ifBlank { wish.name }, 16f, bold = true))
            card.addView(text(listOfNotNull(p.store.ifBlank { null }, p.price?.let { "about " + Parts.money(it) }).joinToString(" · "), 15f))
            if (p.stock.isNotBlank()) card.addView(text("📦 " + p.stock, 13f))
            if (p.note.isNotBlank()) card.addView(text(p.note, 13f))
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            row.addView(button("Use this", filled = true) { usePick(p, wish) }, LinearLayout.LayoutParams(0, dp(46), 1f))
            row.addView(button("Copy link", filled = false) { copyLink(p.url) },
                LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginStart = dp(6) })
            row.addView(button("Browser", filled = false) { openInBrowser(p.url) },
                LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginStart = dp(6) })
            card.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
            col.addView(card, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        setButtons(
            "Search a store myself" to { restoreCover(); if (wish.shop != null) searchMyself(wish.shop) else pickShop(wish.name, searchMyself) },
            "Cancel" to { finish() },
        )
    }

    /** Copies a product's link, to open and order it in your own browser (where you're signed in). */
    private fun copyLink(url: String) {
        if (url.isBlank()) return
        getSystemService(android.content.ClipboardManager::class.java)
            .setPrimaryClip(android.content.ClipData.newPlainText("Product link", url))
        android.widget.Toast.makeText(this, "Link copied. Paste it in your browser to order.", android.widget.Toast.LENGTH_LONG).show()
    }

    private fun openInBrowser(url: String) {
        if (url.isBlank()) return
        try {
            startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: android.content.ActivityNotFoundException) { copyLink(url) }
    }

    private fun copyReport(report: String) {
        getSystemService(android.content.ClipboardManager::class.java)
            .setPrimaryClip(android.content.ClipData.newPlainText("Claude search report", report))
        android.widget.Toast.makeText(this, "Copied. Paste it to Claude.", android.widget.Toast.LENGTH_LONG).show()
    }

    private fun pickShop(name: String, then: (Parts.Shop) -> Unit) {
        val shops = Parts.Shop.entries
        AlertDialog.Builder(this).setTitle("Where do you buy $name?")
            .setItems(shops.map { it.title }.toTypedArray()) { _, i -> then(shops[i]) }
            .setOnCancelListener { finish() }.show()
    }

    // ---- Pricing, one part at a time ----

    private fun start(list: List<Parts.Part>) {
        parts = list
        priced = MutableList(list.size) { null }
        next()
    }

    /** Prices the first part not done yet; shows the total when all are. */
    private fun next() {
        val i = priced.indexOfFirst { it == null }
        if (i < 0) { results(); return }
        val part = parts[i]
        val link = Parts.link(this, part.key)
        if (link != null) fetch(i, link)
        else if (part.shop == null) pickShop(part.name) { s -> find(i, s) }
        else find(i, part.shop)
    }

    private fun step(i: Int) = if (parts.size > 1) " (${i + 1} of ${parts.size})" else ""

    /** Opens the product page you picked before, out of sight, and reads the price. */
    private fun fetch(i: Int, link: Parts.Link) {
        val part = parts[i]
        val shop = link.shop ?: Parts.shopOf(link.url)
        title.text = heading
        info.text = "Checking ${part.name}${step(i)}…"
        coverText.text = "Checking the price at ${shop?.title ?: "the store"}…\n${part.name}"
        cover.visibility = View.VISIBLE
        setButtons("Cancel" to { finish() })
        val started = System.currentTimeMillis()
        load(link.url) { found ->
            val price = found?.price
            if (price != null) {
                // Stock loads after the price: give the page a moment, then check it's still sold here.
                main.postDelayed({
                    readStock { stock ->
                        if (stock.bad) {
                            Problems.step("remembered product now ${stock.state}: ${link.url}")
                            cover.visibility = View.GONE
                            info.text = "${part.name}: ${stock.text()}"
                            setButtons(
                                "Find one in stock" to { Parts.forget(this, listOf(part.key)); findInStock(i, found.title.ifBlank { link.title }, stock) },
                                "Use it anyway (${Parts.money(price)})" to { keepFetched(i, link, found, price, shop) },
                                "Pick another product" to { Parts.forget(this, listOf(part.key)); next() },
                            )
                        } else keepFetched(i, link, found, price, shop)
                    }
                }, 1500)
                true
            } else if (System.currentTimeMillis() - started > TIMEOUT) {
                cover.visibility = View.GONE
                info.text = "Couldn't read the price of ${part.name} by itself. Find it on the page and type it in" +
                    (link.price?.let { " (last time: ${Parts.money(it)})" } ?: "") + "."
                setButtons(
                    "Type the price" to { typePrice(i, found?.guess ?: link.price, shop, linked = link) },
                    "Pick another product" to { Parts.forget(this, listOf(part.key)); next() },
                )
                true
            } else false
        }
    }

    /** The index of the part whose product is being replaced (discontinued / not in stock), if any. */
    private var replacing: Int? = null

    private fun keepFetched(i: Int, link: Parts.Link, found: Parts.Found, price: Double, shop: Parts.Shop?) {
        val part = parts[i]
        Parts.saveLink(this, part.key, link.copy(price = price, at = System.currentTimeMillis(),
            title = found.title.ifBlank { link.title }, name = link.name.ifBlank { part.name }))
        priced[i] = Parts.Priced(part, price, found.title.ifBlank { link.title }, shop)
        next()
    }

    /**
     * The product is discontinued or not at his store: Claude finds one that's sold and in stock
     * at his store or the closest one; without a Claude key, the store's search opens instead.
     */
    private fun findInStock(i: Int, pageTitle: String, stock: Parts.Stock) {
        val part = parts[i]
        val shop = part.shop ?: Parts.Shop.HOME_DEPOT
        if (settings.claudeKey.isBlank()) { find(i, shop); return }
        val why = if (stock.state == Parts.StockState.DISCONTINUED) "is discontinued" else "isn't in stock at my store"
        val said = "\"${pageTitle.take(120)}\" $why. Find the same kind of ${part.name} that Home Depot sells now and has in stock " +
            "at my store, or the closest store that has it."
        Problems.step("find in stock: ${part.name} ($why)")
        replacing = i
        askClaude(said, Parts.Wish(part.name, shop, part.cheapest)) { s -> replacing = null; find(i, s) }
    }

    /** The store's search, for you to open the right product the first time. */
    /** [pick]: what Claude found, opened instead of the store's search. */
    private fun find(i: Int, shop: Parts.Shop, pick: PartFinder.Pick? = null) {
        val part = parts[i]
        title.text = "Find: ${part.name}" + (if (part.qty > 1) " (you need ${part.qty})" else "")
        info.text = if (pick != null)
            "Claude picked this at ${pick.store.ifBlank { shop.title }}" + (pick.price?.let { " (about ${Parts.money(it)} in the search)" } ?: "") +
                (if (pick.note.isNotBlank()) ": ${pick.note}" else ".") + (if (pick.stock.isNotBlank()) " 📦 ${pick.stock}." else "") +
                " Check it, then tap Use this product for today's price and stock."
        else "${shop.title}${step(i)}: " + (if (part.cheapest && shop == Parts.Shop.HOME_DEPOT) "sorted cheapest first. " else if (part.cheapest) "use the site's Sort to put the cheapest first. " else "") +
            "Open the right product, then tap Use this product. The app remembers it."
        cover.visibility = View.GONE
        stopPolling()
        onPage = null
        web.loadUrl(pick?.url ?: shop.searchUrl(part.query, part.cheapest))
        setButtons(
            "Use this product" to {
                read { found ->
                    val p = found?.price
                    if (p != null) readStock { stock ->
                        Problems.step("stock on the page: ${stock.state} ${stock.detail}")
                        val b = AlertDialog.Builder(this).setTitle(if (stock.bad) "⚠ Can't get this one" else "Use this one?")
                            .setMessage("${found.title}\n\n${Parts.money(p)} each\n${stock.text()}" +
                                if (stock.bad) "\n\nFind one that's sold and in stock at your store or the closest one?" else "")
                        if (stock.bad) b.setPositiveButton("Find one in stock") { _, _ -> findInStock(i, found.title, stock) }
                            .setNeutralButton("Use it anyway") { _, _ -> keep(i, p, found.title, shop) }
                        else b.setPositiveButton("Use it") { _, _ -> keep(i, p, found.title, shop) }
                            .setNeutralButton("Type the price") { _, _ -> typePrice(i, p, shop) }
                        b.setNegativeButton("Back", null).show()
                    } else typePrice(i, found?.guess, shop,
                        "Couldn't read a price on this page. If it's the product's page, type its price; otherwise open the product first.")
                }
            },
            "Copy link" to { copyLink(web.url.orEmpty()) },
            "Skip" to { skip(i) },
        )
    }

    /** Remembers the page now showing as this part's product, at this price. */
    private fun keep(i: Int, price: Double, pageTitle: String, shop: Parts.Shop?) {
        val part = parts[i]
        val url = web.url.orEmpty()
        val s = Parts.shopOf(url) ?: shop
        Parts.saveLink(this, part.key, Parts.Link(url, pageTitle.ifBlank { web.title.orEmpty() }, s, price,
            System.currentTimeMillis(), part.name))
        priced[i] = Parts.Priced(part, price, pageTitle, s)
        next()
    }

    /** Asks for the price by hand. [linked]: the saved product (its page couldn't be read); else the page showing now is kept. */
    private fun typePrice(i: Int, guess: Double?, shop: Parts.Shop?, message: String? = null, linked: Parts.Link? = null) {
        val e = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            hint = "Price each"
            guess?.let { setText(String.format(Locale.US, "%.2f", it)); setSelection(text.length) }
        }
        AlertDialog.Builder(this).setTitle("${parts[i].name}: price each")
            .apply { if (message != null) setMessage(message) }
            .setView(e)
            .setPositiveButton("OK") { _, _ ->
                val p = e.text.toString().replace("$", "").replace(",", "").toDoubleOrNull() ?: return@setPositiveButton
                if (p <= 0) return@setPositiveButton
                if (linked != null) {
                    Parts.saveLink(this, parts[i].key, linked.copy(price = p, at = System.currentTimeMillis()))
                    priced[i] = Parts.Priced(parts[i], p, linked.title, linked.shop ?: shop)
                    next()
                } else keep(i, p, web.title.orEmpty(), shop)
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun skip(i: Int) {
        priced[i] = Parts.Priced(parts[i], 0.0, "skipped", null)
        next()
    }

    /** Loads [url] and keeps reading it every second until [done] says it's had enough. */
    private fun load(url: String, done: (Parts.Found?) -> Boolean) {
        stopPolling()
        var finished = false
        onPage = {
            if (!finished && poll == null) {
                val r = object : Runnable {
                    override fun run() {
                        read { f ->
                            if (finished) return@read
                            if (done(f)) { finished = true; stopPolling() } else main.postDelayed(this, 1000)
                        }
                    }
                }
                poll = r
                main.postDelayed(r, 800)
            }
        }
        web.loadUrl(url)
        // In case the page never says it's finished.
        main.postDelayed({ if (!finished && poll == null) onPage?.invoke() }, 8000)
    }

    private fun stopPolling() {
        poll?.let { main.removeCallbacks(it) }
        poll = null
    }

    private fun read(got: (Parts.Found?) -> Unit) = web.evaluateJavascript(Parts.PRICE_SCRIPT) { got(Parts.parseFound(it)) }

    // ---- The total ----

    private fun results() {
        stopPolling()
        onPage = null
        web.stopLoading()
        val lines = priced.filterNotNull()
        val rate = Parts.taxRate(settings.taxRate) ?: 7.0
        val t = Parts.totals(lines, rate)
        title.text = heading
        info.text = ""
        buttons.removeAllViews()
        cover.visibility = View.VISIBLE
        cover.removeAllViews()
        cover.gravity = Gravity.TOP
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(24)) }
        cover.addView(ScrollView(this).apply { addView(col) }, LinearLayout.LayoutParams(-1, -1))

        fun text(s: String, size: Float, bold: Boolean = false, color: Int? = null) = TextView(this).apply {
            text = s; textSize = size
            if (bold) setTypeface(typeface, Typeface.BOLD)
            color?.let { setTextColor(it) }
            setPadding(0, dp(3), 0, dp(3))
        }
        // The price, your labor and what to do next come first (right after "Use it"); the parts list is below.
        val details = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for ((i, p) in priced.withIndex()) {
            p ?: continue
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), dp(8), dp(10), dp(8))
                background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(soft) }
                setOnClickListener { relink(i) }
            }
            val qty = if (p.part.qty > 1) "${p.part.qty} × " else ""
            row.addView(text(qty + p.part.name, 16f, bold = true))
            row.addView(text(
                if (p.title == "skipped") "Skipped" else
                    "${Parts.money(p.each)}${if (p.part.qty > 1) " each = ${Parts.money(p.each * p.part.qty)}" else ""}" +
                        (p.shop?.let { " · ${it.title}" } ?: ""), 15f))
            if (p.title.isNotBlank() && p.title != "skipped") row.addView(text(p.title, 12f))
            details.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        }
        details.addView(text("Tap a part to pick a different product.", 13f))
        details.addView(text("Parts: ${Parts.money(t.subtotal)}", 16f), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        details.addView(text("Tax ${trim(rate)}%: ${Parts.money(t.tax)}", 16f))

        col.addView(text("Parts cost with tax: ${Parts.money(t.total)}", 18f, bold = true))

        // Shipped parts: the visit can't be before they arrive.
        val shipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val shipText = text("", 15f)
        fun showShip() {
            shipText.text = if (arrives.isNotBlank()) "📦 Has to ship: arrives by ${niceDay(arrives)}" else "Picked up locally (not shipped)"
        }
        showShip()
        shipRow.addView(shipText, LinearLayout.LayoutParams(0, -2, 1f))
        shipRow.addView(button(if (arrives.isBlank()) "It ships" else "Change", filled = false) {
            val c = java.util.Calendar.getInstance()
            if (arrives.isNotBlank()) runCatching { val (y, m, d) = arrives.split("-").map { it.toInt() }; c.set(y, m - 1, d) }
            else c.add(java.util.Calendar.DAY_OF_MONTH, 5)
            android.app.DatePickerDialog(this, { _, y, m, d ->
                arrives = "%04d-%02d-%02d".format(y, m + 1, d)
                if (orderStore.isBlank()) orderStore = parts.firstOrNull()?.shop?.title.orEmpty()
                showShip()
            }, c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH), c.get(java.util.Calendar.DAY_OF_MONTH))
                .apply { setTitle("Arrives by"); datePicker.minDate = System.currentTimeMillis() - 1000 }.show()
        }, LinearLayout.LayoutParams(-2, dp(44)))
        if (arrives.isNotBlank()) shipRow.addView(button("✕", filled = false) { arrives = ""; showShip() }, LinearLayout.LayoutParams(dp(48), dp(44)))
        col.addView(shipRow)

        // Labor (the markup): one line on the quote for the whole category, parts cost rounded up plus labor.
        val category = heading
        col.addView(text("Your labor for $category", 15f, bold = true, color = brand), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        col.addView(text("Added on top of the parts cost. Remembered for $category next time.", 13f))
        val saved = Parts.markup(this, category)
        var percent = saved?.percent ?: true
        val markRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val markField = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            textSize = 18f
            hint = "0"
            setText(saved?.let { s -> if (s.amount == Math.floor(s.amount)) s.amount.toLong().toString() else s.amount.toString() } ?: "")
        }
        markRow.addView(markField, LinearLayout.LayoutParams(0, -2, 1f))
        val pct = button("%", filled = false) {}
        val dol = button("$ added", filled = false) {}
        markRow.addView(pct, LinearLayout.LayoutParams(dp(70), dp(50)).apply { marginStart = dp(6) })
        markRow.addView(dol, LinearLayout.LayoutParams(dp(100), dp(50)).apply { marginStart = dp(6) })
        col.addView(markRow)
        val priceText = text("", 26f, bold = true, color = brand)
        val priceNote = text("", 13f)
        col.addView(priceText)
        col.addView(priceNote)

        fun markup() = markField.text.toString().toDoubleOrNull()?.let { Parts.Markup(it, percent) }
        fun sell() = Parts.sellPrice(t.total, markup())
        fun redraw() {
            for ((b, on) in listOf(pct to percent, dol to !percent)) {
                b.background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(if (on) brand else soft) }
                b.setTextColor(if (on) Color.WHITE else brand)
            }
            val (cost, price) = sell()
            priceText.text = "$category: $$price"
            priceNote.text = "Parts $$cost (rounded up) + labor ${markup()?.toString() ?: "0"} = $$price. One line on the quote."
        }
        pct.setOnClickListener { percent = true; redraw() }
        dol.setOnClickListener { percent = false; redraw() }
        markField.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) = redraw()
        })
        redraw()

        fun done(action: String, more: Boolean = false) {
            markup()?.let { Parts.setMarkup(this, category, it) }
            val (cost, price) = sell()
            Problems.step("priced $category: $$price (${if (more) "add something else" else action})")
            setResult(RESULT_OK, Intent().putExtra(RESULT_DESCRIPTION, category).putExtra(RESULT_AMOUNT, price.toString())
                // What the parts really cost with tax (to the cent) goes in the job's expenses.
                .putExtra(RESULT_COST, Parts.round(t.total).toString()).putExtra(RESULT_DETAIL, describe).putExtra(RESULT_ACTION, action)
                .putExtra(RESULT_MORE, more)
                // Each part, its store and its cost with tax: matched later against the receipt, so it isn't counted twice.
                .putExtra(RESULT_PARTS, org.json.JSONArray(lines.filter { it.title != "skipped" }.map { p ->
                    PartCost(name = (if (p.part.qty > 1) "${p.part.qty} × " else "") + p.part.name, title = p.title,
                        shop = p.shop?.title.orEmpty(),
                        cost = Parts.round(p.each * p.part.qty * (1 + rate / 100)).toString()).toJson()
                }).toString())
                .putExtra(RESULT_ARRIVES, arrives).putExtra(RESULT_STORE, orderStore).putExtra(RESULT_URL, orderUrl.ifBlank { web.url.orEmpty() }))
            finish()
        }
        fun add(b: Button) = col.addView(b, LinearLayout.LayoutParams(-1, dp(56)).apply { topMargin = dp(8) })
        val already = intent.getIntExtra(EXTRA_IN_QUOTE, 0)
        col.addView(text("Parts ${Parts.money(t.total)} with tax go in the job's expenses.", 13f), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        if (intent.getBooleanExtra(EXTRA_FOR_JOB, false)) {
            add(button("Add to the quote", filled = true) { done(ACTION_LINE) })
            add(button("➕ Add to the quote, then add something else", filled = false) { done(ACTION_LINE, more = true) })
            add(button("Only add the parts cost to expenses", filled = false) { done(ACTION_EXPENSES) })
        } else {
            add(button("✓ Quote now" + if (already > 0) " (with the ${already + 1} items)" else "", filled = true) { done(ACTION_QUOTE) })
            add(button("➕ Add anything else", filled = false) { done(ACTION_QUOTE, more = true) })
        }
        add(button("Pick different products", filled = false) {
            Parts.forget(this, parts.map { it.key }.filterNot { it.startsWith(Parts.FAVORITE) })
            restart()
        })
        add(button("Done", filled = false) { finish() })
        col.addView(text("What's in it", 15f, bold = true, color = brand), LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })
        col.addView(details)
    }

    /** Picks a different product for one line, then back to the total. */
    private fun relink(i: Int) {
        Parts.forget(this, listOf(parts[i].key))
        priced[i] = null
        restoreCover()
        next()
    }

    private fun restart() {
        restoreCover()
        priced = MutableList(parts.size) { null }
        next()
    }

    /** Puts the "Checking…" cover back after the results replaced it. */
    private fun restoreCover() {
        cover.removeAllViews()
        cover.gravity = Gravity.CENTER
        cover.addView(ProgressBar(this))
        cover.addView(coverText)
        cover.addView(button("Show the page", filled = false) { cover.visibility = View.GONE })
        cover.visibility = View.GONE
    }

    private fun niceDay(day: String) = runCatching {
        java.time.LocalDate.parse(day).format(java.time.format.DateTimeFormatter.ofPattern("EEE MMM d", java.util.Locale.US))
    }.getOrDefault(day)

    private fun trim(d: Double) = if (d == Math.floor(d)) d.toInt().toString() else d.toString()

    // ---- Small helpers ----

    private fun setButtons(vararg b: Pair<String, () -> Unit>) {
        buttons.removeAllViews()
        b.forEachIndexed { i, (t, f) ->
            buttons.addView(button(t, filled = i == 0) { f() },
                LinearLayout.LayoutParams(0, dp(50), 1f).apply { if (i > 0) marginStart = dp(6) })
        }
    }

    private fun button(text: String, filled: Boolean, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        textSize = 15f
        if (filled) {
            background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(accent) }
            setTextColor(Color.WHITE)
        }
        setOnClickListener { onClick() }
    }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    companion object {
        const val EXTRA_MODE = "mode"
        const val EXTRA_PRODUCT = "product"
        const val EXTRA_KEY = "key"
        const val EXTRA_URL = "url"
        const val EXTRA_FOR_JOB = "forJob"
        const val MODE_PRODUCT = "product"
        const val MODE_PART = "part"
        const val MODE_NEW = "new"
        const val MODE_BROWSE = "browse"
        const val RESULT_DESCRIPTION = "description"
        const val RESULT_AMOUNT = "amount"
        const val RESULT_ACTION = "action"
        const val RESULT_COST = "cost"
        const val RESULT_DETAIL = "detail"
        const val ACTION_QUOTE = "quote"
        /** true: keep this line and go back to pick another product (the quote is made later). */
        const val RESULT_MORE = "more"
        /** Has to ship: arrives by "2026-12-29" ("" = local), from [RESULT_STORE], its page [RESULT_URL]. */
        const val RESULT_ARRIVES = "arrives"
        const val RESULT_STORE = "store"
        /** JSON list of PartCost: each part priced, for matching against receipts. */
        const val RESULT_PARTS = "parts"
        const val RESULT_URL = "url"
        /** How many lines are already waiting for the quote (for the button's wording). */
        const val EXTRA_IN_QUOTE = "inQuote"
        const val ACTION_LINE = "line"
        const val ACTION_EXPENSES = "expenses"
        const val ACTION_NEW = "new"
        private const val TIMEOUT = 25_000L
    }
}
