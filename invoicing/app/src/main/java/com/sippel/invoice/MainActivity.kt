package com.sippel.invoice

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Calendar
import java.util.concurrent.Executors
import java.util.function.Consumer

/**
 * Home (trip going now, upload status, jobs), a job's invoice/quote form, the gas and car-repair
 * log, trips, and settings. Everything is saved on the phone first; [Sync] copies it to the
 * Google Sheet when there's internet.
 */
class MainActivity : Activity() {

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val store by lazy { Store.get(this) }
    private val settings by lazy { Settings(this) }

    private val brand = Color.rgb(0x1D, 0x4E, 0x89)
    private val accent = Color.rgb(0x2E, 0x7D, 0x32)
    private val soft = Color.argb(0x22, 0x80, 0x80, 0x80)

    private lateinit var scroll: ScrollView
    private lateinit var footer: LinearLayout
    /** Undo (Recently deleted), at the bottom above Settings; shown when something was deleted. */
    private lateinit var undoButton: View
    private lateinit var col: LinearLayout

    /** Screens to go back to. */
    private val back = ArrayDeque<() -> Unit>()
    private var current: () -> Unit = { home() }
    /** Saves the open form when leaving it (back, another screen, app paused). */
    private var leaving: (() -> Unit)? = null
    /** Refreshes the home screen's trip card while it's showing. */
    private var ticker: Runnable? = null
    /** What to do once permissions are answered. */
    private var afterPermissions: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Problems.install(this)
        scroll = ScrollView(this).apply { isFillViewport = true }
        // Undo and Settings sit pinned at the bottom of the home screen.
        footer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(6), dp(16), dp(8))
            undoButton = button("↩ Undo", filled = false) { show({ trashScreen() }) }.apply { visibility = View.GONE }
            addView(undoButton, LinearLayout.LayoutParams(-1, dp(52)))
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(footer, LinearLayout.LayoutParams(-1, -2))
        }
        setContentView(root)
        // Android 15 draws apps under the status bar and the Back/Home buttons: keep clear of
        // both, and of the keyboard.
        root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val ime = insets.getInsets(WindowInsets.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            WindowInsets.CONSUMED
        }
        Sync.schedule(this)
        Deliveries.schedule(this)
        // Map positions of past jobs, for suggesting the customer nearby.
        io.execute { runCatching { CaptureActivity.locatePastJobs(this) } }
        val job = intent.getStringExtra(EXTRA_JOB)
        if (job != null) {
            show({ home() }, root = true); show({ jobScreen(job) })
            if (intent.getBooleanExtra(EXTRA_SCHEDULE, false)) scheduleVisit(job)
        } else show({ home() }, root = true)
        Problems.takeCrash(this)?.let { r ->
            AlertDialog.Builder(this).setTitle("The app closed unexpectedly last time")
                .setMessage(r.lineSequence().filter { it.startsWith("WHERE") || it.startsWith("WHAT") || it.startsWith("WHY") }
                    .joinToString("\n\n") + "\n\nCopy the details and paste them to Claude to get it fixed.")
                .setPositiveButton("Copy details") { _, _ -> Problems.copy(this, r) }
                .setNegativeButton("Close", null).show()
        }
        Updater.autoCheck(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra(EXTRA_JOB)?.let { id ->
            show({ jobScreen(id) })
            if (intent.getBooleanExtra(EXTRA_SCHEDULE, false)) scheduleVisit(id)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPerms?.invoke()
        if (leaving == null) current()
        main.post { showDeliveryNews() }
    }

    override fun onPause() {
        super.onPause()
        leaving?.invoke()
        stopTicker()
    }

    override fun onDestroy() {
        io.shutdown()
        super.onDestroy()
    }

    @Deprecated("Back button")
    override fun onBackPressed() {
        if (back.isEmpty()) {
            leaving?.invoke(); leaving = null
            @Suppress("DEPRECATION") super.onBackPressed()
        } else goBack()
    }

    // ---- Navigation ----

    private fun show(screen: () -> Unit, root: Boolean = false) {
        refreshPerms = null
        leaving?.invoke()
        leaving = null
        // Done (back to home) on a blank new job doesn't keep it either; going deeper (prices, visit) does nothing yet.
        if (root) onJob?.let { dropIfBlank(it) }
        onJob = null
        stopTicker()
        if (root) back.clear() else back.addLast(current)
        current = screen
        screen()
        scroll.scrollTo(0, 0)
    }

    /** New jobs and what the app put in them, to throw away if backed out of with nothing added. */
    private val fresh = mutableMapOf<String, Invoice>()
    /** The job whose screen is showing, if any. */
    private var onJob: String? = null

    /** Leaving a job screen: a new quote/invoice nothing was added to isn't kept. */
    private fun dropIfBlank(id: String?) {
        val start = fresh[id ?: return] ?: return
        val j = store.job(id) ?: return
        if (j.untouched(start, JobPhotos.forJob(this, id).size)) {
            store.discard(id)
            Problems.step("empty ${start.kind.lowercase()} #${j.shownNumber()} not kept")
            toast("Empty ${start.kind.lowercase()} not saved")
        }
        fresh.remove(id)
    }

    private fun goBack() {
        refreshPerms = null
        leaving?.invoke()
        leaving = null
        onJob?.let { dropIfBlank(it) }
        onJob = null
        stopTicker()
        current = back.removeLastOrNull() ?: { home() }
        current()
        scroll.scrollTo(0, 0)
    }

    private fun page(title: String?, withBack: Boolean = true, trailing: View? = null) {
        footer.visibility = if (withBack) View.GONE else View.VISIBLE
        col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(40))
        }
        scroll.removeAllViews()
        scroll.addView(col)
        Problems.step("screen: ${title ?: "home"}")
        if (title == null) return
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        col.addView(bar)
        if (withBack) bar.addView(Button(this).apply {
            text = "‹"
            textSize = 24f
            background = null
            setTextColor(brand)
            setOnClickListener { goBack() }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        bar.addView(TextView(this).apply {
            text = title
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(brand)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (trailing != null) bar.addView(trailing)
    }

    /** The ⚙ cog that opens Settings, shown in the top-right of the home screen. */
    private fun cog(onClick: () -> Unit) = Button(this).apply {
        text = "⚙"; textSize = 22f; background = null; setTextColor(brand)
        setOnClickListener { onClick() }
    }

    // ---- Home ----

    private fun home() {
        // The app's name is already in Android's title bar at the top.
        page(null, withBack = false)

        // Title row with the Settings cog in the top-right.
        val topBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        col.addView(topBar)
        topBar.addView(TextView(this).apply {
            text = "Sippel Plumbing"; textSize = 22f; setTypeface(typeface, Typeface.BOLD); setTextColor(brand)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        topBar.addView(cog { show({ settingsScreen() }) }, LinearLayout.LayoutParams(dp(48), dp(48)))

        val tripCard = card()
        col.addView(tripCard, lp(top = 0))
        fun drawTrip() {
            tripCard.removeAllViews()
            val t = TripService.load(this)
            if (t == null) { tripCard.visibility = View.GONE; return }
            tripCard.visibility = View.VISIBLE
            tripCard.addView(label("🚗 ${miles(t.second.miles)} miles · ${t.first.label}", 18f, bold = true))
            tripCard.addView(label("Since ${timeOf(t.first.start)}. Stops counting when you're back home.", 14f))
            tripCard.addView(button("End trip now", filled = false) {
                confirm("End this trip now at ${miles(t.second.miles)} miles?", "End trip") {
                    TripService.stop(this); main.postDelayed({ if (current === homeRef) home() }, 600)
                }
            }, lp(top = 6))
        }
        drawTrip()
        startTicker { drawTrip() }

        if (!MessageLog.enabled(this)) {
            col.addView(label("💬 Turn on text notifications so a tapped address gets the customer's name and number · tap here", 14f).apply {
                setTextColor(brand)
                setOnClickListener { show({ settingsScreen() }) }
            }, lp(top = 6))
        }
        val sync = label("", 14f).apply { setPadding(dp(4), dp(10), dp(4), dp(6)) }
        col.addView(sync)
        undoButton.visibility = if (store.trash().isNotEmpty()) View.VISIBLE else View.GONE
        footer.visibility = undoButton.visibility   // nothing else lives in the footer now
        fun drawSync() {
            val n = store.pending().size + store.deleted().size
            sync.text = when {
                settings.sheetUrl.isBlank() -> "☁ Google Sheet not connected yet · tap here to connect it"
                n == 0 -> "☁ Everything is in the Google Sheet" + (settings.lastSync.takeIf { it.isNotEmpty() }?.let { " (last upload $it)" } ?: "")
                else -> "☁ $n waiting to upload (goes up when there's internet) · tap to upload now"
            }
        }
        drawSync()
        sync.setOnClickListener {
            if (settings.sheetUrl.isBlank()) { show({ settingsScreen() }); return@setOnClickListener }
            sync.text = "☁ Uploading…"
            io.execute {
                val r = Sync.run(this)
                main.post {
                    drawSync()
                    toast(r.error ?: if (r.sent == 0) "Nothing to upload" else "Uploaded ${r.sent}")
                }
            }
        }

        val grid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(grid)
        fun row(vararg b: Pair<String, () -> Unit>) {
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            grid.addView(r, lp(top = 6))
            b.forEachIndexed { i, (t, f) ->
                r.addView(button(t, filled = i == 0 && t.startsWith("+")) { f() },
                    LinearLayout.LayoutParams(0, dp(56), 1f).apply { if (i > 0) marginStart = dp(6) })
            }
        }
        row("+ Inv / Quo" to { newJob() }, "🚗 Start a trip" to { startErrand() })
        // Gas is a scanned receipt now (Claude files it under Gas); typing one in is under Expenses › ⛽ Gas.
        row("📷 Scan receipt" to { scanReceipt() }, "🧾 Expenses" to { show({ historyScreen() }) })
        row("💲 Parts & prices" to { show({ partsScreen(null) }) })
        row("🔎 Find a customer or job" to { show({ customersScreen() }) })
        row("⭐ Ask past customers for reviews" to { show({ reviewsScreen() }) })

        val today = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0) }.timeInMillis
        // Visits from today on, and every quote (work not done yet), scheduled or not.
        val upcoming = upcomingJobs(store.jobs(), today)
        if (upcoming.isNotEmpty()) {
            header("Upcoming jobs")
            for (j in upcoming.take(40)) {
                val inv = j.invoice
                val c = card()
                val quote = inv.kind == Invoice.KINDS[0]
                val whenText = when {
                    j.visitAt >= today -> "📅 " + java.text.SimpleDateFormat("EEE MMM d, h:mm a", java.util.Locale.US).format(java.util.Date(j.visitAt))
                    j.visitAt > 0 -> "📅 Visit was " + java.text.SimpleDateFormat("EEE MMM d", java.util.Locale.US).format(java.util.Date(j.visitAt))
                    else -> "📅 No visit scheduled yet"
                } + if (quote) "  ·  📋 Quote" else ""
                c.addView(label(whenText, 15f, bold = true).apply { setTextColor(brand) })
                c.addView(label("#${j.shownNumber()}  " + inv.name.ifBlank { "(no name yet)" }, 16f, bold = true))
                val work = inv.combinedLines().map { it.first }.filter { it.isNotBlank() }.joinToString(", ")
                val sub = listOf(work, inv.street.trim()).filter { it.isNotBlank() }.joinToString(" · ")
                if (sub.isNotBlank()) c.addView(label(sub, 14f))
                c.setOnClickListener { openUpcoming(j.id) }
                col.addView(c, lp(top = 6))
            }
        }

        header("Jobs")
        val shown = upcoming.take(40).map { it.id }.toSet()
        val jobs = store.jobs().filter { it.id !in shown }
        if (store.jobs().isEmpty()) {
            col.addView(label("No jobs yet. Tap an address in a text and pick \"Sippel Plumbing\", or tap + Inv / Quo.", 15f))
        }
        for (j in jobs.take(60)) {
            val inv = j.invoice
            val c = card()
            c.addView(label("#${j.shownNumber()}  " + inv.name.ifBlank { "(no name yet)" }, 17f, bold = true))
            if (inv.fullAddress().isNotBlank()) c.addView(label(inv.fullAddress(), 14f))
            val status = buildList {
                add(dateOf(j.created))
                if (j.visitAt >= today) add("📅 " + SimpleDateFormat("EEE MMM d, h:mm a", Locale.US).format(Date(j.visitAt)))
                add(if (j.pdfAt > 0) "${inv.kind} PDF made" else "not sent yet")
                if (inv.totalValue().signum() > 0) add(Invoice.dollars(inv.totalValue()))
                if (inv.mileage.isNotBlank()) add("${inv.mileage} mi")
                if (inv.paid) add("paid")
                if (j.pdfAt > 0) add(if (j.pending) "waiting to upload" else "☁")
            }
            c.addView(label(status.joinToString(" · "), 13f))
            c.setOnClickListener { show({ jobScreen(j.id) }) }
            col.addView(c, lp(top = 8))
        }
        homeRef = current
    }

    private var homeRef: (() -> Unit)? = null

    private fun startTicker(f: () -> Unit) {
        stopTicker()
        val r = object : Runnable {
            override fun run() { f(); main.postDelayed(this, 3000) }
        }
        ticker = r
        main.postDelayed(r, 3000)
    }

    private fun stopTicker() {
        ticker?.let(main::removeCallbacks)
        ticker = null
    }

    private fun startErrand() {
        withTrackingPermission {
            TripService.start(this, "", "Errand", "")
            toast("Counting miles until you're back home")
            main.postDelayed({ current() }, 500)
        }
    }

    // ---- Job (invoice / quote) ----

    private fun jobScreen(id: String) {
        val job = store.job(id) ?: run { goBack(); return }
        var inv = job.invoice
        page("${if (job.pdfAt > 0 || inv.kind == Invoice.KINDS[0]) inv.kind else "Job"} #${job.shownNumber()}")

        var kind = inv.kind
        var payment = inv.payment
        lateinit var refresh: () -> Unit
        val kindButtons = segmented(Invoice.KINDS, { kind }) { kind = it; refresh() }

        val visitRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        col.addView(visitRow, lp(top = 8))
        visitRow.addView(label(if (job.visitAt > 0) "📅 Visit: " + java.text.SimpleDateFormat("EEE MMM d, h:mm a", java.util.Locale.US)
            .format(java.util.Date(job.visitAt)) else "📅 No visit scheduled", 15f, bold = job.visitAt > 0), LinearLayout.LayoutParams(0, -2, 1f))
        visitRow.addView(button(if (job.visitAt > 0) "Change" else "Schedule visit", filled = false) { scheduleVisit(id) },
            LinearLayout.LayoutParams(-2, dp(48)))
        if (job.visitAt > 0) visitRow.addView(button("✕", filled = false) {
            confirm("Take this visit off Upcoming jobs and the calendar?", "Remove") {
                leaving?.invoke(); leaving = null
                store.job(id)?.let { store.put(it.copy(visitAt = 0, updated = System.currentTimeMillis())) }
                syncCalendar(id)
                current()
            }
        }, LinearLayout.LayoutParams(dp(52), dp(48)))
        // Just the calendar invite, no quote yet (scheduled, but don't know the work yet).
        col.addView(button("📨 Send visit invite (no quote)", filled = false) { sendInviteOnly(id) },
            LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(6) })
        col.addView(button("🕒 Text the customer a few times to pick", filled = false) { offerTimes(id) },
            LinearLayout.LayoutParams(-1, dp(52)).apply { topMargin = dp(6) })
        partsOnOrder(id, job)
        jobPhotos(id)

        header("Customer")
        val name = field("Name", InputType.TYPE_TEXT_FLAG_CAP_WORDS or InputType.TYPE_TEXT_VARIATION_PERSON_NAME, inv.name)
        val phone = field("Phone", InputType.TYPE_CLASS_PHONE, inv.phone)
        // Street etc. are made just below; filled in through these once they exist.
        var fillAddress: (Invoice) -> Unit = {}
        col.addView(button("👤 Pick a past customer", filled = false) {
            pickCustomer(id) { past ->
                name.setText(past.name)
                if (past.phone.isNotBlank()) phone.setText(past.phone)
                fillAddress(past)
            }
        }, lp(top = 4))
        val street = field("Street", InputType.TYPE_TEXT_FLAG_CAP_WORDS or InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS, inv.street)
        val r = hrow()
        val city = field("City", InputType.TYPE_TEXT_FLAG_CAP_WORDS, inv.city, r, 2f)
        val state = field("State", InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS, inv.state, r, 1f)
        val zip = field("Zip", InputType.TYPE_CLASS_NUMBER, inv.zip, r, 1.3f)
        fillAddress = { past ->
            if (street.text.isBlank()) {
                street.setText(past.street); city.setText(past.city); state.setText(past.state); zip.setText(past.zip)
            }
        }
        val locStatus = label("", 13f).apply { visibility = View.GONE }
        val br = hrow()
        br.addView(button("🚗 Navigate", filled = false) {
            val address = listOf(street.text, city.text, state.text, zip.text).map { it.toString().trim() }
                .filter { it.isNotEmpty() }.joinToString(", ")
            if (street.text.isBlank()) { toast("Type the street first"); return@button }
            withTrackingPermission {
                TripService.start(this, id, "#${job.shownNumber()} ${name.text.toString().trim()}".trim(), address)
                CaptureActivity.navigate(this, address)
            }
        }, LinearLayout.LayoutParams(0, dp(52), 1.4f))
        br.addView(button("📍 I'm here", filled = false) {
            useLocation(locStatus) { a ->
                if (a.lat != 0.0) store.job(id)?.let { store.put(it.copy(lat = a.lat, lon = a.lon)) }
                if (a.street.isNotBlank()) street.setText(a.street)
                if (a.city.isNotBlank()) city.setText(a.city)
                if (a.state.isNotBlank()) state.setText(a.state)
                if (a.zip.isNotBlank()) zip.setText(a.zip)
            }
        }, LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginStart = dp(6) })
        col.addView(locStatus)
        if (inv.street.isNotBlank() && (inv.city.isBlank() || inv.zip.isBlank() || job.lat == 0.0)) {
            io.execute {
                val filled = CaptureActivity.locate(this, inv) ?: return@execute
                if (filled.lat != 0.0) store.job(id)?.let { store.put(it.copy(lat = filled.lat, lon = filled.lon)) }
                main.post {
                    if (city.text.isBlank()) city.setText(filled.city)
                    if (state.text.isBlank()) state.setText(filled.state)
                    if (zip.text.isBlank()) zip.setText(filled.zip)
                }
            }
        }

        header("Work")
        val lines = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(lines)
        val descs = mutableListOf<EditText>()
        val amts = mutableListOf<EditText>()
        val total = EditText(this)
        val totalNote = label("", 13f)
        fun addLine(item: Item) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            lines.addView(row, LinearLayout.LayoutParams(-1, -2))
            val d = field("What", InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, item.description, row, 2.4f)
            val a = field("$", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL, item.amount, row, 1f)
            row.addView(Button(this).apply {
                text = "▾"
                textSize = 18f
                setOnClickListener { pickItem(d, a, descs) }
            }, LinearLayout.LayoutParams(dp(48), dp(48)))
            a.addTextChangedListener(watcher { refresh() })
            descs += d; amts += a
        }
        inv.items.forEach(::addLine)
        col.addView(button("+ Add a line", filled = false) { addLine(Item()) }, lp(top = 4))
        col.addView(button("💲 Price parts (Home Depot / Ferguson)", filled = false) { show({ partsScreen(id) }) }, lp(top = 4))
        col.addView(label("Tap ▾ for standard items: fills in the last price you charged (and your price for a second one). " +
            "The same item on two lines prints as one line with Qty 2.", 13f))

        col.addView(label("Total", 13f), lp(top = 8))
        total.apply {
            hint = "Total"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            textSize = 17f
            setText(inv.total)
            addTextChangedListener(watcher { refresh() })
        }
        col.addView(total)
        col.addView(totalNote)

        // Payment only shows on an invoice, so a quote can't go out marked paid by accident.
        val payFrom = col.childCount
        header("Payment")
        val payButtons = segmented(Invoice.PAYMENTS, { payment }) { payment = it; refresh() }
        val paid = Switch(this).apply {
            text = "Paid in full (prints PAID IN FULL on it)"
            textSize = 16f
            isChecked = inv.paid
        }
        col.addView(paid, lp(top = 8))
        val payTo = col.childCount
        val jobCol = col

        header("Notes (printed on the PDF)")
        val notes = field("Notes", InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE, inv.notes).apply {
            minLines = 2; gravity = Gravity.TOP or Gravity.START
        }

        header("For your records")
        col.addView(label("Expenses", 13f))
        val expenses = field("Expenses", InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, inv.expenses)
        // What's in the expenses: parts-search estimates and scanned receipts, so nothing counts twice.
        val countedHere = store.logs().filter { it[Spend.COUNTED_IN] == id }
        if (job.partCosts.isNotEmpty() || countedHere.isNotEmpty()) {
            val lines = mutableListOf<String>()
            if (job.partCosts.isNotEmpty()) lines += "From the parts search:\n" + Spend.summary(job) { rid -> store.log(rid)?.let(Sync::ref) ?: "?" }
            if (countedHere.isNotEmpty()) lines += "Receipts counted: " + countedHere.joinToString { r ->
                "${Sync.ref(r)} ${r["store"]} ${Invoice.money(r["total"])?.let(Invoice::dollars).orEmpty()}".replace(Regex("\\s+"), " ") }
            val waiting = store.logs().filter { it.kind == LogKind.RECEIPT.name && it[Receipts.JOB_ID] == id && it[Spend.COUNTED_IN].isEmpty() }
            if (waiting.isNotEmpty()) lines += "⚠ Receipt not in the expenses yet: " + waiting.joinToString { Sync.ref(it) } + " (open it in Receipts)"
            col.addView(label(lines.joinToString("\n"), 13f))
        }
        col.addView(label("Mileage", 13f), lp(top = 6))
        val mileage = field("Mileage", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL, inv.mileage)
        val loadedMileage = inv.mileage
        val tripMiles = store.milesFor(id)
        col.addView(label(
            if (tripMiles > 0) "Trips for this job: ${miles(tripMiles)} miles" +
                (if (!job.milesFromTrips) " (you typed your own)" else "")
            else "Fills in from the trip when you're back home.", 13f))

        fun read(): Invoice = Invoice(
            kind = kind, name = name.text.toString(), phone = phone.text.toString(),
            street = street.text.toString(), city = city.text.toString(), state = state.text.toString(),
            zip = zip.text.toString(), notes = notes.text.toString(), payment = payment,
            items = descs.indices.map { Item(descs[it].text.toString(), amts[it].text.toString()) }
                .let { l -> l.filter { !it.isBlank() }.let { f -> f + List((Invoice.MIN_ITEMS - f.size).coerceAtLeast(0)) { Item() } } },
            total = total.text.toString(), expenses = expenses.text.toString(),
            mileage = mileage.text.toString(), paid = paid.isChecked && kind != Invoice.KINDS[0],
        )

        /** Saves if anything changed; returns the saved job. */
        fun save(extra: (Job) -> Job = { it }): Job {
            val now = store.job(id) ?: return job
            var typed = read()
            var fromTrips = now.milesFromTrips
            if (typed.mileage == loadedMileage) typed = typed.copy(mileage = now.invoice.mileage)
            else fromTrips = typed.mileage.isBlank()
            val next = extra(now.copy(invoice = typed, milesFromTrips = fromTrips))
            if (next != now) {
                val saved = next.copy(updated = System.currentTimeMillis())
                store.put(saved)
                if (saved.pdfAt > 0) Sync.schedule(this)
                if (saved.visitAt > 0) syncCalendar(id)
                return saved
            }
            return now
        }

        val make = button("", filled = true, color = accent) {}
        col.addView(make, LinearLayout.LayoutParams(-1, dp(60)).apply { topMargin = dp(24) })
        val result = card()
        col.addView(result, lp(top = 12))
        result.visibility = View.GONE

        refresh = {
            for (b in kindButtons) style(b, b.tag == kind)
            for (i in payFrom until payTo) jobCol.getChildAt(i).visibility = if (kind == Invoice.KINDS[0]) View.GONE else View.VISIBLE
            for (b in payButtons) style(b, b.tag == payment)
            val now = read()
            val sum = Invoice.plain(now.itemsTotal())
            total.hint = "Total (lines add up to $$sum)"
            totalNote.text = if (now.total.isBlank()) "Total: ${Invoice.dollars(now.totalValue())} (adds up the lines)"
            else "Total: ${Invoice.dollars(now.totalValue())} (typed in; lines add up to $$sum)"
            make.text = if (store.job(id)?.pdfAt ?: 0 > 0) "Remake $kind PDF" else "Make $kind PDF"
        }
        refresh()

        fun showResult(j: Job) {
            result.removeAllViews()
            result.visibility = View.VISIBLE
            result.addView(label("✓ ${j.pdfName}", 16f, bold = true))
            result.addView(label("Saved in Downloads › Sippel Invoices. " +
                if (settings.sheetUrl.isBlank()) "Connect the Google Sheet in Settings to keep a copy there."
                else "Goes to the Google Sheet when there's internet.", 14f))
            result.addView(button("Send to customer", filled = true) { send(j) }, lp(top = 8))
            result.addView(button("Open PDF", filled = false) { open(j) }, lp(top = 6))
        }
        if (job.pdfAt > 0 && job.pdfUri.isNotEmpty()) showResult(job)

        var askedServiceCall = false
        fun makePdfNow() {
            val typed = read()
            val missing = typed.missing()
            if (missing.isNotEmpty()) {
                AlertDialog.Builder(this).setTitle("Fill these in first")
                    .setMessage(missing.joinToString("\n")).setPositiveButton("OK", null).show()
                return
            }
            // A quote without a service call: offer one, once, at the last price charged.
            if (kind == Invoice.KINDS[0] && !askedServiceCall &&
                typed.items.none { it.description.contains(Settings.SERVICE_CALL, true) }) {
                askedServiceCall = true
                val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
                val amount = EditText(this).apply {
                    hint = "$"
                    inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                    setText(settings.lastPrice(Settings.SERVICE_CALL))
                }
                box.addView(amount)
                AlertDialog.Builder(this).setTitle("Add a service call to the quote?").setView(box)
                    .setPositiveButton("Add it") { _, _ ->
                        addLine(Item(Settings.SERVICE_CALL, amount.text.toString().trim()))
                        refresh()
                        makePdfNow()
                    }
                    .setNegativeButton("No service call") { _, _ -> makePdfNow() }
                    .show()
                return
            }
            make.isEnabled = false
            val at = System.currentTimeMillis()
            try {
                val saved = save { it.copy(pdfAt = at, pdfName = Pdf.fileName(typed, at, it.copy(invoice = typed).shownNumber())) }
                val uri = makePdf(saved)
                val done = saved.copy(pdfUri = uri.toString())
                store.put(done)
                settings.rememberPrices(typed.items)
                Sync.schedule(this)
                showResult(done)
                refresh()
                scroll.post { scroll.smoothScrollTo(0, result.bottom) }
            } catch (e: Exception) {
                Problems.show(this, "Couldn't make the PDF", "Job screen › Make $kind PDF", e)
            } finally {
                make.isEnabled = true
            }
        }
        make.setOnClickListener { makePdfNow() }

        // Saves (leaving does) and goes straight home, however many screens deep.
        col.addView(button("✓ Done", filled = true) {
            show({ home() }, root = true)
            store.job(id)?.let { toast("${kind} #${it.shownNumber()} saved") }
        }, LinearLayout.LayoutParams(-1, dp(58)).apply { topMargin = dp(16) })

        col.addView(button("Delete this job", filled = false) {
            confirm("Delete this job${if (job.uploaded > 0) " (and its row in the Google Sheet)" else ""}?", "Delete") {
                leaving = null
                store.job(id)?.let { j ->
                    if (JobCalendar.allowed(this)) JobCalendar.deleteFor(this, j)
                    else if (j.visitAt > 0) toast("Calendar access is off, so remove the visit from the calendar yourself.")
                }
                store.deleteJob(id)
                deletedNote()
                goBack()
            }
        }, lp(top = 32))

        leaving = { save() }
        onJob = id
    }

    /** An upcoming job opened from home: you're there to do the work, so a quote becomes the invoice. */
    private fun openUpcoming(id: String) {
        val j = store.job(id) ?: return
        // Only once there's a visit: a quote with no visit yet is still being worked out.
        if (j.invoice.kind == Invoice.KINDS[0] && j.visitAt > 0) {
            store.put(j.copy(invoice = j.invoice.copy(kind = Invoice.KINDS[1]), updated = System.currentTimeMillis()))
            toast("Now an invoice (#${store.job(id)?.shownNumber()}). Tap Quote at the top to change it back.")
        }
        show({ jobScreen(id) })
    }

    /** Makes the quote from everything priced so far: one line each, their costs added up as the job's expenses. */
    private fun quoteNow() {
        val lines = Quoting.lines(this)
        if (lines.isEmpty()) return
        val inv = Quoting.invoice(lines)
        Quoting.clear(this)
        startQuote(inv, Quoting.orders(lines), Quoting.partCosts(lines))
    }

    /**
     * Parts & prices: price a water heater, disposal or sump pump with its fittings, or any part
     * on your list (search it), or add one. [forJob]: the job to put the cost on.
     */
    private fun partsScreen(forJob: String?) {
        priceJob = forJob
        page("Parts & prices")
        fun price(i: Intent) {
            if (forJob != null) i.putExtra(PriceActivity.EXTRA_FOR_JOB, true)
            @Suppress("DEPRECATION") startActivityForResult(i, REQ_PRICE)
        }
        fun intent(mode: String) = Intent(this, PriceActivity::class.java).putExtra(PriceActivity.EXTRA_MODE, mode)
            .putExtra(PriceActivity.EXTRA_IN_QUOTE, if (forJob == null) Quoting.lines(this).size else 0)
        val waiting = if (forJob == null) Quoting.lines(this) else emptyList()
        if (waiting.isNotEmpty()) {
            header("On the quote so far")
            val c = card()
            for ((i, l) in waiting.withIndex()) {
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                row.addView(label("${l.description}  ·  $${l.amount}", 16f), LinearLayout.LayoutParams(0, -2, 1f))
                row.addView(Button(this).apply {
                    text = "✕"
                    setOnClickListener {
                        confirm("Take ${l.description} off the quote?", "Take off") { Quoting.drop(this@MainActivity, i); current() }
                    }
                }, LinearLayout.LayoutParams(dp(48), dp(48)))
                c.addView(row)
            }
            c.addView(label("Total: ${Invoice.dollars(Quoting.total(waiting))}", 16f, bold = true))
            col.addView(c, lp(top = 4))
            col.addView(button("✓ Quote now (${waiting.size} item${if (waiting.size == 1) "" else "s"})", filled = true) { quoteNow() },
                LinearLayout.LayoutParams(-1, dp(56)).apply { topMargin = dp(8) })
            col.addView(button("Start over", filled = false) {
                confirm("Clear the ${waiting.size} item${if (waiting.size == 1) "" else "s"} waiting for the quote?", "Clear") {
                    Quoting.clear(this); current()
                }
            }, lp(top = 4))
            col.addView(label("Or add anything else below.", 13f))
        }
        header("Price with fittings and tax")
        for ((i, p) in Parts.PRODUCTS.withIndex()) {
            val extras = p.extras.joinToString(", ") { (if (it.qty > 1) "${it.qty} × " else "") + it.name }
            col.addView(button(p.name + (if (extras.isNotEmpty()) "  (+ fittings)" else ""), filled = i == 0, color = accent) {
                price(intent(PriceActivity.MODE_PRODUCT).putExtra(PriceActivity.EXTRA_PRODUCT, i))
            }, LinearLayout.LayoutParams(-1, dp(56)).apply { topMargin = dp(6) })
            if (extras.isNotEmpty()) col.addView(label("Adds $extras", 13f))
        }
        col.addView(label("Rheem and InSinkErator from Home Depot; Bradford White and Zoeller from Ferguson (no login). " +
            "Tax: ${Parts.taxRate(settings.taxRate)?.let { "$it%" } ?: "asked the first time"}.", 13f), lp(top = 4))

        header("My parts")
        val search = field("Search my parts (e.g. pvc 1-1/2, valve)", InputType.TYPE_CLASS_TEXT, "")
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(list)
        val all = Parts.all(this)
        fun draw() {
            list.removeAllViews()
            val q = search.text.toString().trim()
            val shown = all.filter { (k, l) -> q.isEmpty() || Parts.matches(k, l, q) }
            if (all.isEmpty()) list.addView(label("Parts you price show up here, with their last price. Tap one to check it again.", 14f))
            else if (shown.isEmpty()) list.addView(label("Nothing matches \"$q\".", 14f))
            for ((k, l) in shown) {
                val c = card()
                c.addView(label(Parts.label(k, l), 16f, bold = true))
                c.addView(label((l.price?.let { Parts.money(it) } ?: "No price yet") +
                    (l.shop?.let { " · ${it.title}" } ?: "") + (if (l.at > 0) " · ${dateOf(l.at)}" else ""), 14f))
                c.setOnClickListener { price(intent(PriceActivity.MODE_PART).putExtra(PriceActivity.EXTRA_KEY, k)) }
                c.setOnLongClickListener {
                    confirm("Remove \"${Parts.label(k, l)}\" from your parts?", "Remove") {
                        Parts.forget(this, listOf(k)); current()
                    }
                    true
                }
                list.addView(c, lp(top = 6))
            }
        }
        search.addTextChangedListener(watcher { draw() })
        draw()
        col.addView(button("🔎 Find a new part", filled = false) { price(intent(PriceActivity.MODE_NEW)) }, lp(top = 8))
        col.addView(label("Say it plainly, e.g. \"cheapest Kohler toilet at Home Depot\". You tap the one you want; it joins My parts.", 13f))
        col.addView(label("Tap a part to get today's price. Press and hold to remove it.", 13f))
    }

    /** What PriceActivity sent back: a line or an expense for [priceJob], or a new invoice. */
    private fun onPriced(data: Intent) {
        val desc = data.getStringExtra(PriceActivity.RESULT_DESCRIPTION) ?: return
        val amount = data.getStringExtra(PriceActivity.RESULT_AMOUNT) ?: return
        val action = data.getStringExtra(PriceActivity.RESULT_ACTION)
        val cost = data.getStringExtra(PriceActivity.RESULT_COST) ?: amount
        val detail = data.getStringExtra(PriceActivity.RESULT_DETAIL).orEmpty()
        val id = priceJob
        val more = data.getBooleanExtra(PriceActivity.RESULT_MORE, false)
        val parts = data.getStringExtra(PriceActivity.RESULT_PARTS)?.let { runCatching { Quoting.partCosts(org.json.JSONArray(it)) }.getOrNull() }
            .orEmpty().ifEmpty { listOf(PartCost(name = desc, title = detail, cost = cost)) }
        val order = data.getStringExtra(PriceActivity.RESULT_ARRIVES)?.takeIf { it.isNotBlank() }?.let {
            Order(product = desc, store = data.getStringExtra(PriceActivity.RESULT_STORE).orEmpty(),
                url = data.getStringExtra(PriceActivity.RESULT_URL).orEmpty(), expected = it)
        }
        // Priced parts only ever make a quote. Each priced product waits in the list until "Quote now".
        if (id == null) {
            Quoting.add(this, Quoting.Line(desc, amount, cost, detail.takeIf { !it.equals(desc, true) }.orEmpty(), order, parts))
            if (more) {
                current() // the parts screen again, now listing what's on the quote
                toast("Added $desc: $$amount. Pick the next one.")
            } else quoteNow()
            return
        }
        leaving?.invoke()
        val job = store.job(id) ?: return
        val inv = job.invoice
        // The parts cost (with tax) always goes in the expenses; on the quote, the price with labor too.
        // A part on a receipt already counted in this job's expenses isn't added again.
        val counted = store.logs().filter { it[Spend.COUNTED_IN] == id }
        val marked = parts.map { p -> Spend.alreadyPaid(p, counted)?.let { r -> p.copy(receipt = r.id) } ?: p }
        val paid = marked.filter { it.receipt.isNotEmpty() }
        val addCost = if (paid.isEmpty()) Invoice.money(cost) ?: java.math.BigDecimal.ZERO
            else Spend.sum(marked.filter { it.receipt.isEmpty() })
        val withCost = inv.copy(expenses = Spend.adjust(inv.expenses, addCost))
        val next = if (action == PriceActivity.ACTION_EXPENSES) withCost else {
            val items = withCost.items.toMutableList()
            val blank = items.indexOfFirst { it.description.isBlank() && it.amount.isBlank() }
            if (blank >= 0) items[blank] = Item(desc, amount) else items += Item(desc, amount)
            withCost.copy(items = items, kind = Invoice.KINDS[0])
        }
        store.put(job.copy(invoice = next, orders = job.orders + listOfNotNull(order), partCosts = job.partCosts + marked,
            updated = System.currentTimeMillis()))
        if (job.pdfAt > 0) Sync.schedule(this)
        leaving = null
        if (more) current() else goBack()
        toast(when {
            paid.isNotEmpty() -> "Added $desc. ${paid.joinToString { it.name }}: already in expenses from receipt " +
                paid.mapNotNull { p -> store.log(p.receipt)?.let(Sync::ref) }.distinct().joinToString() + ", not added again" +
                (if (addCost.signum() > 0) ". Rest ${Invoice.dollars(addCost)} added." else ".")
            action == PriceActivity.ACTION_EXPENSES -> "Added $$cost to expenses"
            else -> "Added $desc: $$amount (parts $$cost with tax in expenses)"
        })
    }

    private var priceJob: String? = null

    /**
     * A quote from a price check: pick the customer (or a new one), then when you're going out;
     * it's put in Upcoming jobs and your calendar.
     */
    private fun startQuote(draft: Invoice, orders: List<Order> = emptyList(), parts: List<PartCost> = emptyList()) {
        fun make(who: Invoice?) {
            val inv = if (who == null) draft else draft.copy(name = who.name, phone = who.phone, street = who.street,
                city = who.city, state = who.state, zip = who.zip)
            val j = store.create(Job(invoice = inv, orders = orders, partCosts = parts))
            show({ jobScreen(j.id) })
            scheduleVisit(j.id)
        }
        pickCustomer("", newCustomer = { make(null) }) { make(it) }
    }

    /** Asks the day and time of the visit, saves it and puts it in the calendar. */
    private fun scheduleVisit(id: String) {
        leaving?.invoke()
        val job = store.job(id) ?: return
        val cal = Calendar.getInstance().apply {
            if (job.visitAt > 0) timeInMillis = job.visitAt
            else { add(Calendar.DAY_OF_MONTH, 1); set(Calendar.HOUR_OF_DAY, 9); set(Calendar.MINUTE, 0) }
        }
        // No earlier than the day the last part on order arrives.
        val partsBy = job.partsBy()
        val partsDay = runCatching { java.time.LocalDate.parse(partsBy).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli() }.getOrNull()
        if (partsDay != null && cal.timeInMillis < partsDay) {
            val h = if (job.visitAt > 0) cal.get(Calendar.HOUR_OF_DAY) else 9
            val mi = if (job.visitAt > 0) cal.get(Calendar.MINUTE) else 0
            cal.timeInMillis = partsDay; cal.set(Calendar.HOUR_OF_DAY, h); cal.set(Calendar.MINUTE, mi)
        }
        // Calendar access first, so the day's bookings can be shown.
        if (!JobCalendar.allowed(this) && !getSharedPreferences("asked", MODE_PRIVATE).getBoolean("calendar", false)) {
            getSharedPreferences("asked", MODE_PRIVATE).edit().putBoolean("calendar", true).apply()
            afterPermissions = { scheduleVisit(id) }
            requestPermissions(JobCalendar.PERMISSIONS, REQ_PERMS)
            return
        }
        val minutes = settings.visitMinutes
        val hm = java.text.SimpleDateFormat("h:mm a", java.util.Locale.US)
        fun busyText(b: JobCalendar.Busy) = "${hm.format(java.util.Date(b.start))}–${hm.format(java.util.Date(b.end))}  ${b.title}"

        fun save(at: Long) {
            store.job(id)?.let { store.put(it.copy(visitAt = at, updated = System.currentTimeMillis())) }
            setOffered(id, emptyList())
            if (store.job(id)?.pdfAt ?: 0 > 0) Sync.schedule(this)
            syncCalendar(id, ask = true)
            leaving?.invoke(); leaving = null; current()
            afterVisit?.let { afterVisit = null; it() }
        }
        lateinit var pickDate: (java.time.LocalDate?) -> Unit
        fun chosen(at: Long) {
            val clash = JobCalendar.conflicts(store.jobs(), id, at, minutes,
                JobCalendar.busy(this, at, at + minutes * 60_000L, store.job(id)?.eventId ?: 0))
            if (clash.isEmpty()) save(at)
            else AlertDialog.Builder(this).setTitle("Heads up: already booked then")
                .setMessage(clash.joinToString("\n") { busyText(it) } + "\n\nYou can still double up.")
                .setPositiveButton("Keep this time") { _, _ -> save(at) }
                .setNegativeButton("Pick another time") { _, _ ->
                    pickDate(java.time.Instant.ofEpochMilli(at).atZone(java.time.ZoneId.systemDefault()).toLocalDate())
                }
                .show()
        }
        pickDate = { day ->
            val earliest = runCatching { java.time.LocalDate.parse(partsBy) }.getOrNull() ?: java.time.LocalDate.now()
            val start = day?.atStartOfDay(java.time.ZoneId.systemDefault())?.toInstant()?.toEpochMilli() ?: cal.timeInMillis
            pickSlot(if (partsDay != null) "Visit (parts arrive ${Deliveries.niceDay(partsBy)})" else "Visit day and time",
                id, earliest, start) { chosen(it) }
        }
        fun pickDate() = pickDate(null)
        // Times texted to the customer: they usually pick one of those.
        val offered = offered(id).filter { it > System.currentTimeMillis() }.sorted()
        if (offered.isEmpty()) { pickDate(); return }
        val f = SimpleDateFormat("EEE MMM d 'at' h:mm a", Locale.US)
        AlertDialog.Builder(this).setTitle("Which time did they pick?")
            .setItems((offered.mapIndexed { i, t -> "${i + 1}. ${f.format(Date(t))}" } + "Another day and time").toTypedArray()) { _, i ->
                if (i < offered.size) save(offered[i]) else pickDate()
            }.show()
    }

    /**
     * Puts the job's visit in the calendar named in Settings, or updates it (address, work, total
     * as they are now). [ask]: ask for calendar permission and say how it went.
     */
    private fun syncCalendar(id: String, ask: Boolean = false) {
        if (!JobCalendar.allowed(this)) {
            if (ask) {
                afterPermissions = { if (JobCalendar.allowed(this)) syncCalendar(id, true) else toast("Calendar not allowed, so it's only in Upcoming jobs.") }
                requestPermissions(JobCalendar.PERMISSIONS, REQ_PERMS)
            }
            return
        }
        val name = settings.calendarName
        val minutes = settings.visitMinutes
        io.execute {
            val job = store.job(id) ?: return@execute
            if (job.visitAt <= 0) {
                JobCalendar.deleteFor(this, job)
                if (job.eventId > 0) store.job(id)?.let { store.put(it.copy(eventId = 0)) }
                return@execute
            }
            val cal = JobCalendar.find(this, name)
            if (cal == null) {
                if (ask) main.post { toast("No calendar called \"$name\" on this phone. Pick it in Settings › Visits.") }
                return@execute
            }
            val eid = JobCalendar.save(this, cal, job, minutes)
            if (eid != job.eventId) store.job(id)?.let { store.put(it.copy(eventId = eid)) }
            if (ask) main.post { toast(if (eid > 0) "📅 In your ${cal.name} calendar" else "Couldn't add it to the calendar") }
        }
    }

    /**
     * Past customers from the job history: the one nearest to where you are first (if within a
     * mile), then everyone A to Z, with a search box.
     */
    private fun pickCustomer(currentJob: String, newCustomer: (() -> Unit)? = null, then: (Invoice) -> Unit) {
        data class Customer(val inv: Invoice, val lat: Double, val lon: Double)
        val customers = store.jobs().filter { it.id != currentJob && it.invoice.name.isNotBlank() }
            .groupBy { it.invoice.name.trim().lowercase() }
            .map { (_, jobs) ->
                // Newest job for their details; any job's map position.
                val newest = jobs.first()
                val placed = jobs.firstOrNull { it.lat != 0.0 }
                Customer(newest.invoice.copy(phone = newest.invoice.phone.ifBlank { jobs.firstOrNull { it.invoice.phone.isNotBlank() }?.invoice?.phone.orEmpty() }),
                    placed?.lat ?: 0.0, placed?.lon ?: 0.0)
            }
            .let { fromJobs ->
                // Customers from the old sheet, unless they've had a job in the app since.
                val have = fromJobs.map { it.inv.name.trim().lowercase() }.toSet()
                fromJobs + store.customers().filter { it.key !in have }.map { Customer(it.invoice(), it.lat, it.lon) }
            }
            .sortedBy { it.inv.name.trim().lowercase() }
        if (customers.isEmpty()) {
            if (newCustomer != null) newCustomer() else toast("No past customers yet. They show up here after their first job, or import them in Settings.")
            return
        }
        // Look up map positions of older jobs for next time.
        io.execute { runCatching { CaptureActivity.locatePastJobs(this) } }

        val here = runCatching {
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) null
            else getSystemService(LocationManager::class.java).let { lm ->
                listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
                    .mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time }
            }
        }.getOrNull()
        val nearby = here?.let { h ->
            customers.filter { it.lat != 0.0 }
                .map { it to TripMeter.distance(h.latitude, h.longitude, it.lat, it.lon) }
                .minByOrNull { it.second }?.takeIf { it.second <= TripMeter.METERS_PER_MILE }
        }

        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), 0) }
        val search = EditText(this).apply { hint = "Search name, phone or street"; textSize = 16f; isSingleLine = true }
        box.addView(search)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(-1, dp(420)))
        lateinit var dialog: AlertDialog
        fun row(title: String, sub: String, highlight: Boolean, c: Customer) {
            list.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(8), dp(10), dp(8), dp(10))
                if (highlight) background = GradientDrawable().apply { cornerRadius = dp(10).toFloat(); setColor(soft) }
                addView(label(title, 16f, bold = true).apply { if (highlight) setTextColor(brand) })
                if (sub.isNotBlank()) addView(label(sub, 13f))
                setOnClickListener { dialog.dismiss(); then(c.inv) }
            }, lp(top = 2))
        }
        fun draw() {
            list.removeAllViews()
            val q = search.text.toString().trim().lowercase()
            fun hit(c: Customer) = q.isEmpty() || listOf(c.inv.name, c.inv.phone, c.inv.street, c.inv.city).any { it.lowercase().contains(q) }
            nearby?.takeIf { q.isEmpty() }?.let { (c, m) ->
                row("📍 Nearby (${miles(m / TripMeter.METERS_PER_MILE)} mi): ${c.inv.name}", listOf(c.inv.phone, c.inv.fullAddress())
                    .filter { it.isNotBlank() }.joinToString(" · "), true, c)
            }
            val shown = customers.filter(::hit)
            for (c in shown) row(c.inv.name, listOf(c.inv.phone, c.inv.fullAddress()).filter { it.isNotBlank() }.joinToString(" · "), false, c)
            if (shown.isEmpty()) list.addView(label("No one matches.", 14f))
        }
        search.addTextChangedListener(watcher { draw() })
        draw()
        dialog = AlertDialog.Builder(this).setTitle(if (newCustomer != null) "Quote for who?" else "Past customers").setView(box)
            .apply { if (newCustomer != null) setPositiveButton("+ New customer") { _, _ -> newCustomer() } }
            .setNegativeButton("Cancel", null).show()
    }

    /** The standard items list; picking one fills in the last price used. */
    private fun pickItem(desc: EditText, amount: EditText, all: List<EditText>) {
        val items = settings.standardItems
        // Already on the invoice? Then this is another one: use the price for a second one.
        fun nth(item: String) = 1 + all.count { it !== desc && it.text.toString().trim().equals(item, true) }
        // Flat-rate price book wins; otherwise the last price charged (a second one keeps its own price).
        fun priceFor(item: String, n: Int): String {
            val flat = settings.flatRate(item)
            return if (n > 1) settings.lastPrice(item, n).ifEmpty { flat } else flat.ifEmpty { settings.lastPrice(item) }
        }
        val labels = items.map { item ->
            val n = nth(item)
            val p = priceFor(item, n)
            when {
                p.isEmpty() -> item
                n > 1 -> "$item (another one)  ·  $$p"
                else -> "$item  ·  $$p"
            }
        }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Standard items")
            .setItems(labels) { _, i ->
                desc.setText(items[i])
                val p = priceFor(items[i], nth(items[i]))
                if (p.isNotEmpty()) amount.setText(p)
                amount.requestFocus()
                amount.setSelection(amount.text.length)
            }
            .setNegativeButton("Cancel", null).show()
    }

    /** Draws the PDF, keeps a copy for uploading and puts one in Downloads › Sippel Invoices. */
    private fun makePdf(job: Job): Uri {
        val logo = BitmapFactory.decodeResource(resources, R.drawable.logo)
        val file = Sync.pdfFile(this, job.id)
        file.parentFile?.mkdirs()
        file.outputStream().use { Pdf.write(it, job.invoice, job.shownNumber(), job.pdfAt, settings.payableTo, settings.payableAddress, logo) }
        // Replace the earlier copy rather than piling up "(1)" files.
        if (job.pdfUri.isNotEmpty()) runCatching { contentResolver.delete(Uri.parse(job.pdfUri), null, null) }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, job.pdfName)
            put(MediaStore.Downloads.MIME_TYPE, "application/pdf")
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/Sippel Invoices")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("The phone wouldn't let the app save to Downloads.")
        contentResolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out) } }
            ?: error("The phone wouldn't let the app write the PDF.")
        values.clear()
        values.put(MediaStore.Downloads.IS_PENDING, 0)
        contentResolver.update(uri, values, null, null)
        return uri
    }

    /** Writes the customer's calendar invite to Downloads › Sippel Invoices (replacing the last one). */
    private fun saveInvite(job: Job): Uri {
        val name = "Sippel Plumbing visit ${job.shownNumber()}.ics"
        runCatching {
            contentResolver.delete(MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                "${MediaStore.Downloads.DISPLAY_NAME} = ?", arrayOf(name))
        }
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, "text/calendar")
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/Sippel Invoices")
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("The phone wouldn't let the app save to Downloads.")
        contentResolver.openOutputStream(uri)?.use {
            it.write(JobCalendar.invite(job, settings.visitMinutes, "Sippel Plumbing").toByteArray())
        } ?: error("The phone wouldn't let the app write the invite.")
        return uri
    }

    /** Texts or emails the customer only the visit's calendar invite. Asks for the visit first if there isn't one. */
    private fun sendInviteOnly(id: String) {
        leaving?.invoke() // so the name and phone typed so far are used
        val job = store.job(id) ?: return
        if (job.visitAt <= System.currentTimeMillis()) {
            toast("Pick the visit's day and time first")
            afterVisit = { sendInviteOnly(id) }
            scheduleVisit(id)
            return
        }
        val inv = job.invoice
        val invite = try { saveInvite(job) } catch (e: Exception) {
            Problems.show(this, "Couldn't make the invite", "Job screen › Send visit invite", e); return
        }
        Problems.step("send visit invite only, job #${job.shownNumber()}")
        val time = SimpleDateFormat("EEEE, MMM d 'at' h:mm a", Locale.US).format(Date(job.visitAt))
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/calendar"
            putExtra(Intent.EXTRA_STREAM, invite)
            clipData = ClipData.newUri(contentResolver, "Visit", invite)
            putExtra(Intent.EXTRA_SUBJECT, "Sippel Plumbing visit")
            putExtra(Intent.EXTRA_TEXT, "Hi ${inv.name.trim().substringBefore(' ')}, Sippel Plumbing will see you $time" +
                (if (inv.fullAddress().isNotBlank()) " at ${inv.fullAddress()}" else "") + ". The calendar invite adds it to your calendar. Thank you!")
            if (inv.phone.isNotBlank()) putExtra("address", inv.phone.trim())
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "Send the invite"))
    }

    // ---- Parts on order, delivery news, offering times ----

    private fun setOrder(id: String, orderId: String, change: (Order) -> Order?) {
        leaving?.invoke(); leaving = null
        store.job(id)?.let { j ->
            store.put(j.copy(orders = j.orders.mapNotNull { if (it.id == orderId) change(it) else it }, updated = System.currentTimeMillis()))
        }
        current()
    }

    /** "📦 Parts on order" on the job screen: when each arrives, and buttons to fix it. */
    private fun partsOnOrder(id: String, job: Job) {
        val by = job.partsBy()
        if (job.orders.isNotEmpty()) {
            header("📦 Parts on order")
            if (by.isNotEmpty() && job.visitAt > 0 && dateOf(job.visitAt) < by)
                col.addView(label("⚠ The visit is before the parts arrive (${Deliveries.niceDay(by)}). Change the visit or offer new times.", 14f)
                    .apply { setTextColor(0xFFB00020.toInt()) }, lp(top = 2))
            for (o in job.orders) {
                val c = card()
                col.addView(c, lp(top = 6))
                c.addView(label(o.product, 15f, bold = true))
                val state = (if (o.status == Order.DELIVERED) "✓ " + o.news.ifBlank { "Delivered" }
                else o.news.ifBlank { if (o.expected.isNotEmpty()) "Arrives by ${Deliveries.niceDay(o.expected)}" else "Arrival day not known" }) +
                    (if (o.store.isNotBlank()) " · ${o.store}" else "")
                c.addView(label(state, 14f).apply { if (o.status == Order.DELAYED) setTextColor(0xFFB00020.toInt()) })
                val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                c.addView(r, lp(top = 4))
                fun b(t: String, w: Float = 1f, f: () -> Unit) =
                    r.addView(button(t, filled = false, onClick = f), LinearLayout.LayoutParams(0, dp(44), w).apply { marginEnd = dp(4) })
                if (o.status != Order.DELIVERED) {
                    b("📅 Date") {
                        pickDay(o.expected, "When does it arrive?") { d -> setOrder(id, o.id) { it.copy(expected = d, news = "") } }
                    }
                    b("✓ Here") {
                        val today = java.time.LocalDate.now().toString()
                        val early = o.expected.isNotEmpty() && today < o.expected
                        setOrder(id, o.id) { it.copy(status = Order.DELIVERED, news = "Delivered ${Deliveries.niceDay(today)}") }
                        val j = store.job(id) ?: return@b
                        if (early && j.partsBy().isEmpty() && j.invoice.phone.isNotBlank()) {
                            val n = Deliveries.News(newId(), Deliveries.Kind.EARLY, id, o.id, o.product, o.expected, today, "")
                            AlertDialog.Builder(this).setTitle("Arrived early")
                                .setMessage("All the parts are here. Text ${j.invoice.name.ifBlank { "the customer" }} to offer an earlier visit?")
                                .setPositiveButton("Pick times to offer") { _, _ -> offerTimes(id, today, Deliveries.earlyIntro(n)) }
                                .setNegativeButton("No", null).show()
                        }
                    }
                }
                if (o.url.isNotBlank()) b("🔗 Link") {
                    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Order link", o.url))
                    toast("Link copied")
                }
                b("✕", 0.6f) {
                    confirm("Take \"${o.product}\" off the parts on order?", "Remove") { setOrder(id, o.id) { null } }
                }
            }
        }
        val r = hrow()
        r.addView(button("➕ Part on order", filled = false) { addOrder(id) }, LinearLayout.LayoutParams(0, dp(48), 1f))
        if (job.orders.any { it.status != Order.DELIVERED }) r.addView(button("📬 Check email", filled = false) { checkDeliveries() },
            LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginStart = dp(6) })
    }

    private fun addOrder(id: String) {
        val e = EditText(this).apply { hint = "What's coming (e.g. 50 gal water heater)"; setPadding(dp(16), dp(12), dp(16), dp(12)) }
        AlertDialog.Builder(this).setTitle("Part on order").setView(e)
            .setPositiveButton("Next: arrival day") { _, _ ->
                val what = e.text.toString().trim().ifEmpty { "Parts" }
                pickDay("", "When does it arrive?") { d ->
                    leaving?.invoke(); leaving = null
                    store.job(id)?.let { j -> store.put(j.copy(orders = j.orders + Order(product = what, expected = d), updated = System.currentTimeMillis())) }
                    current()
                }
            }.setNegativeButton("Cancel", null).show()
    }

    /** A day as yyyy-MM-dd. */
    private fun pickDay(initial: String, title: String, then: (String) -> Unit) {
        val d = runCatching { java.time.LocalDate.parse(initial) }.getOrDefault(java.time.LocalDate.now().plusDays(3))
        DatePickerDialog(this, { _, y, m, day -> then(java.time.LocalDate.of(y, m + 1, day).toString()) },
            d.year, d.monthValue - 1, d.dayOfMonth).apply { setTitle(title) }.show()
    }

    private fun checkDeliveries() {
        toast("Checking your email for shipping news…")
        io.execute {
            val r = runCatching { Deliveries.check(this) }
            main.post {
                r.onFailure { e ->
                    Problems.show(this, "Couldn't check the delivery emails", "Job screen › Check email", e,
                        extra = Deliveries.lastReport)
                }
                r.onSuccess { res ->
                    if (res.error != null) {
                        AlertDialog.Builder(this).setTitle("Couldn't check the delivery emails").setMessage(res.error)
                            .setPositiveButton("Copy details") { _, _ -> Problems.copy(this,
                                Problems.report("Job screen › Check email", null, res.error, Deliveries.lastReport)) }
                            .setNegativeButton("OK", null).show()
                    } else {
                        toast(if (res.checked == 0) "No new shipping emails" else "Read ${res.checked} new shipping emails · ${res.updated} update(s)")
                        if (leaving == null || res.updated > 0) { leaving?.invoke(); leaving = null; current() }
                        showDeliveryNews()
                    }
                }
            }
        }
    }

    private var newsShowing = false

    /** One prompt per piece of news: arrived early → offer an earlier visit; delayed → say why and offer new times. */
    private fun showDeliveryNews() {
        if (newsShowing || isFinishing) return
        val n = Deliveries.news(this).firstOrNull() ?: return
        val job = store.job(n.jobId)
        if (job == null) { Deliveries.dismiss(this, n.id); showDeliveryNews(); return }
        val who = job.invoice.name.ifBlank { "the customer" }
        val visit = if (job.visitAt > 0) "The visit is ${SimpleDateFormat("EEE MMM d 'at' h:mm a", Locale.US).format(Date(job.visitAt))}."
        else "No visit booked yet."
        val (title, message, intro, from) = when (n.kind) {
            Deliveries.Kind.EARLY -> listOf("📦 Arrived early",
                "${n.product} for $who (#${job.shownNumber()}) was delivered ${Deliveries.niceDay(n.now)}, before ${Deliveries.niceDay(n.was)}.\n\n" +
                    "$visit Text $who to see if they want an earlier visit?",
                Deliveries.earlyIntro(n), java.time.LocalDate.now().toString())
            Deliveries.Kind.DELAYED -> listOf("⏳ Shipment delayed",
                "${n.product} for $who (#${job.shownNumber()}) is delayed" + (if (n.reason.isNotBlank()) ": ${n.reason}" else "") +
                    ".\nNow due ${Deliveries.niceDay(n.now)}" + (if (n.was.isNotBlank()) " (was ${Deliveries.niceDay(n.was)})" else "") +
                    ".\n\n$visit Text $who about the delay with new times?",
                Deliveries.delayIntro(n), n.now)
        }
        newsShowing = true
        var handled = false
        AlertDialog.Builder(this).setTitle(title).setMessage(message)
            .setPositiveButton("Pick times to text") { _, _ -> handled = true; Deliveries.dismiss(this, n.id); offerTimes(job.id, from, intro) }
            .setNeutralButton("Open job") { _, _ -> handled = true; Deliveries.dismiss(this, n.id); show({ jobScreen(job.id) }) }
            .setNegativeButton("Dismiss") { _, _ -> handled = true; Deliveries.dismiss(this, n.id) }
            .setOnDismissListener { newsShowing = false; if (handled) main.post { if (!newsShowingBlocked) showDeliveryNews() } }
            .show()
    }

    /** True while the time picker for offering times is open, so the next news waits. */
    private var newsShowingBlocked = false

    private fun offered(id: String): List<Long> =
        getSharedPreferences("offered", MODE_PRIVATE).getString(id, "")!!.split(',').mapNotNull { it.toLongOrNull() }

    private fun setOffered(id: String, times: List<Long>) =
        getSharedPreferences("offered", MODE_PRIVATE).edit().putString(id, times.joinToString(",")).apply()

    /**
     * Pick a few days and times, then text them to the customer. The earliest day allowed is
     * [minDay] or the day the parts arrive, whichever is later. [intro]: news to say first.
     */
    private fun offerTimes(id: String, minDay: String = "", intro: String = "") {
        leaving?.invoke()
        val job = store.job(id) ?: return
        val today = java.time.LocalDate.now().toString()
        val earliest = listOf(minDay, job.partsBy(), today).filter { it.isNotEmpty() }.max()
        val zone = java.time.ZoneId.systemDefault()
        val times = mutableListOf<Long>()
        val f = SimpleDateFormat("EEE MMM d, h:mm a", Locale.US)
        val hm = SimpleDateFormat("h:mm a", Locale.US)
        newsShowingBlocked = true
        lateinit var list: () -> Unit
        fun done() { newsShowingBlocked = false }
        fun addTime() {
            val offeredSoFar = times.map { JobCalendar.Busy(it, it + settings.visitMinutes * 60_000L, "(offering)", "", 0) }
            pickSlot(if (job.partsBy().isNotEmpty()) "Time to offer (parts by ${Deliveries.niceDay(job.partsBy())})" else "Time to offer (#${times.size + 1})",
                id, java.time.LocalDate.parse(earliest).let { if (it.toString() == today) it.plusDays(1) else it },
                times.maxOrNull(), offeredSoFar, onCancel = { if (times.isEmpty()) done() else list() }) { at ->
                times += at
                list()
            }
        }
        list = {
            AlertDialog.Builder(this).setTitle("Times to offer (${times.size})")
                .setMessage(times.sorted().joinToString("\n") { "• " + f.format(Date(it)) } +
                    "\n\nAdd another, or text these to ${job.invoice.name.ifBlank { "the customer" }}.")
                .setPositiveButton("Text them") { _, _ -> done(); sendOffer(id, times.sorted(), intro) }
                .setNeutralButton("➕ Another time") { _, _ -> addTime() }
                .setNegativeButton("Remove last") { _, _ -> times.removeAt(times.lastIndex); if (times.isEmpty()) addTime() else list() }
                .setOnCancelListener { done() }
                .show()
        }
        Problems.step("offer visit times, job #${job.shownNumber()}, from $earliest")
        addTime()
    }

    private fun sendOffer(id: String, times: List<Long>, intro: String) {
        val job = store.job(id) ?: return
        setOffered(id, times)
        val text = Deliveries.offerText(job.invoice.name.trim().substringBefore(' '), intro, times)
        val phone = job.invoice.phone.trim()
        val intent = if (phone.isNotEmpty()) Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(phone))).putExtra("sms_body", text)
        else Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Send the times")
        try { startActivity(intent) } catch (e: Exception) {
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Times", text))
            toast("No texting app found. The text is copied.")
        }
        toast("When they answer, tap Schedule visit and pick their time")
    }

    // ---- Recently deleted (undo) ----

    private fun deletedNote() {
        Sync.scheduleDeletes(this)
        toast("Deleted. To undo: Home › Recently deleted")
    }

    /** Everything deleted in the last week, with boxes to choose what to bring back. */
    private fun trashScreen() {
        page("Recently deleted")
        val items = store.trash()
        col.addView(label("Deleted things stay in the Google Sheet for an hour, and here for a week. " +
            "Tick what to bring back.", 14f), lp(top = 4))
        if (items.isEmpty()) { col.addView(label("Nothing deleted lately.", 16f), lp(top = 16)); return }
        val picked = mutableSetOf<Trashed>()
        val restore = button("Bring back the ticked ones", filled = true) {}
        fun refresh() { restore.isEnabled = picked.isNotEmpty(); restore.text = if (picked.isEmpty()) "Tick what to bring back" else "↩ Bring back ${picked.size}" }
        val now = System.currentTimeMillis()
        for (t in items) {
            val c = card()
            col.addView(c, lp(top = 6))
            val box = android.widget.CheckBox(this).apply {
                text = t.describe()
                textSize = 16f
                setOnCheckedChangeListener { _, on -> if (on) picked += t else picked -= t; refresh() }
            }
            c.addView(box)
            val ago = (now - t.at) / 60_000
            val whenText = when {
                ago < 1 -> "just now"
                ago < 60 -> "$ago min ago"
                ago < 48 * 60 -> "${ago / 60} h ago"
                else -> "${ago / 1440} days ago"
            }
            c.addView(label("Deleted $whenText" + when {
                t.tab.isEmpty() -> ""
                t.sheetGone -> " · out of the sheet (goes back up when brought back)"
                else -> " · still in the sheet"
            }, 13f))
        }
        col.addView(restore, LinearLayout.LayoutParams(-1, dp(58)).apply { topMargin = dp(16) })
        restore.setOnClickListener {
            val list = picked.toList()
            store.restore(list)
            list.filter { it.type == Trashed.JOB }.forEach { t -> if ((store.job(t.id)?.visitAt ?: 0) > 0) syncCalendar(t.id) }
            Sync.schedule(this)
            toast("Brought back ${list.size}")
            current()
        }
        col.addView(button("Select all", filled = false) {
            for (i in 0 until col.childCount) ((col.getChildAt(i) as? LinearLayout)?.getChildAt(0) as? android.widget.CheckBox)?.isChecked = true
        }, lp(top = 6))
        refresh()
    }

    // ---- + Inv / Quo: a new invoice or quote, with the caller filled in ----

    private fun newJob(useCaller: Boolean = true) {
        Problems.step("+ Inv / Quo")
        val asked = getSharedPreferences("asked", MODE_PRIVATE)
        if (useCaller && !Calls.allowed(this) && !asked.getBoolean("calls", false)) {
            asked.edit().putBoolean("calls", true).apply()
            afterPermissions = { newJob() }
            requestPermissions(Calls.PERMISSIONS, REQ_PERMS)
            return
        }
        val caller = if (useCaller && Calls.allowed(this)) runCatching { Calls.current(this) }.getOrNull() else null
        val found = caller?.let { c -> runCatching { Calls.lookUp(store.jobs(), c.number) { CaptureActivity.contactName(this, it) } }.getOrNull() }
        val phone = caller?.let { TextParse.formatPhone(it.number) }.orEmpty()

        fun make(kind: String) {
            val past = found?.from
            val inv = Invoice(kind = kind, name = found?.name.orEmpty(), phone = phone,
                street = past?.street.orEmpty(), city = past?.city.orEmpty(), state = past?.state.orEmpty(), zip = past?.zip.orEmpty())
            val j = store.create(Job(invoice = inv))
            fresh[j.id] = j.invoice
            Problems.step("new ${kind.lowercase()} #${j.shownNumber()}" + if (caller != null) " for the caller" else "")
            show({ jobScreen(j.id) })
            if (caller != null) toast(if (past != null) "Filled in from their last job" else "Caller's number filled in")
        }

        val who = listOf(found?.name.orEmpty(), phone).filter { it.isNotBlank() }.joinToString(", ")
        val message = when {
            caller?.onCall == true -> "📞 On the phone with $who.\n" + fills(found)
            caller != null -> "📞 Just talked to $who (${timeOf(caller.at)}).\n" + fills(found)
            !useCaller -> "Blank, no caller."
            Calls.allowed(this) && Calls.onCallNow(this) -> "📞 On a call, but Android didn't share this number (calls were just allowed). It will from the next call on."
            Calls.allowed(this) -> "No call right now, so the customer is blank."
            else -> "To fill in who's calling, allow Phone and Call logs for this app (Allow calls)."
        }
        AlertDialog.Builder(this).setTitle("New invoice or quote")
            .setMessage(message)
            .setPositiveButton("📋 Quote") { _, _ -> make(Invoice.KINDS[0]) }
            .setNegativeButton("🧾 Invoice") { _, _ -> make(Invoice.KINDS[1]) }
            .apply {
                if (caller != null) setNeutralButton("Not them") { _, _ -> newJob(useCaller = false) }
                else if (useCaller && !Calls.allowed(this@MainActivity)) setNeutralButton("Allow calls") { _, _ ->
                    startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                }
            }
            .show()
    }

    private fun fills(f: Calls.Found?) = when {
        f?.from != null -> "Their number, name and address (from their last job) go in."
        f != null -> "Their number and name (from your contacts) go in."
        else -> "Their number goes in."
    }

    // ---- The visit picker: day and time dropdowns over everything already on your calendars ----

    /**
     * A small day/time picker: a day dropdown (with how much is booked that day), a time dropdown
     * (half hours 7 AM–6 PM, booked ones marked), and under them everything coming up on the
     * phone's calendars (personal things too) and Upcoming jobs, to schedule around.
     * [earliest]: no day before it. [extra]: more to show as booked (e.g. times already offered).
     */
    private fun pickSlot(title: String, jobId: String, earliest: java.time.LocalDate, initial: Long?,
                         extra: List<JobCalendar.Busy> = emptyList(), onCancel: () -> Unit = {}, then: (Long) -> Unit) {
        val zone = java.time.ZoneId.systemDefault()
        val today = java.time.LocalDate.now()
        val first = if (earliest.isAfter(today)) earliest else today
        fun startOf(d: java.time.LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli()
        val from = startOf(today)
        val to = startOf(today.plusDays(120))
        val minutes = settings.visitMinutes
        val workCal = JobCalendar.norm(settings.calendarName)
        val ownEvent = store.job(jobId)?.eventId ?: 0
        val fromCalendar = runCatching { JobCalendar.busy(this, from, to, ownEvent) }.getOrDefault(emptyList())
        val ids = fromCalendar.map { it.eventId }.toSet()
        val visits = store.jobs().filter { it.id != jobId && it.visitAt in from until to && (it.eventId == 0L || it.eventId !in ids) }
            .map { JobCalendar.Busy(it.visitAt, it.visitAt + minutes * 60_000L,
                (if (it.number.isNotEmpty()) "#${it.shownNumber()} " else "") + it.invoice.name.ifBlank { "(no name yet)" }, "Upcoming jobs", it.eventId) }
        // Everything: work and personal calendars, and the app's own visits.
        val booked = (fromCalendar + visits + extra).sortedBy { it.start }
        val hma = SimpleDateFormat("h:mm a", Locale.US)
        val dayName = java.time.format.DateTimeFormatter.ofPattern("EEE MMM d", Locale.US)
        fun onDay(d: java.time.LocalDate) = booked.filter { it.start < startOf(d.plusDays(1)) && it.end > startOf(d) }
        fun clash(at: Long) = booked.firstOrNull { it.start < at + minutes * 60_000L && it.end > at }

        val initialAt = initial?.takeIf { it >= startOf(first) }
        var day = initialAt?.let { java.time.Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
            // Past 6 PM today there's no time left to pick: start on tomorrow.
            ?: if (first == today && System.currentTimeMillis() > startOf(today) + 18 * 3_600_000L) first.plusDays(1) else first
        var minuteOfDay = initialAt?.let { java.time.Instant.ofEpochMilli(it).atZone(zone).let { z -> z.hour * 60 + z.minute } } ?: 9 * 60
        Problems.step("visit picker: $title, from $first")

        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(4), dp(16), dp(4)) }
        fun spinner() = android.widget.Spinner(this, android.widget.Spinner.MODE_DROPDOWN)
        val daySpin = spinner()
        val timeSpin = spinner()
        val note = label("", 13f)
        // What's picked, big at the top (the dropdowns' own text can be cut off on some phones).
        val picked = label("", 20f, bold = true).apply { setTextColor(brand); setPadding(dp(4), dp(4), dp(4), dp(8)) }
        box.addView(picked)
        box.addView(label("Day", 12f).apply { alpha = 0.7f })
        box.addView(daySpin, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })
        box.addView(label("Time", 12f).apply { alpha = 0.7f; setPadding(dp(4), dp(8), dp(4), dp(2)) })
        box.addView(timeSpin, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })
        box.addView(note)
        box.addView(label("📅 Coming up on your calendar", 15f, bold = true).apply { setTextColor(brand); setPadding(dp(4), dp(14), dp(4), dp(2)) })
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(list)

        // Days: the next 60 from the first allowed, then "Other day…" for a later one.
        var days = (0L until 60L).map { first.plusDays(it) }
        fun dayText(d: java.time.LocalDate): String {
            val n = onDay(d).size
            return d.format(dayName) + (if (d == today) " (today)" else "") + if (n > 0) "  ·  $n on calendar" else "  ·  free"
        }
        // Times: half hours 7:00 AM–6:00 PM, then "Other time…".
        var slots = listOf<Int>()
        lateinit var drawList: () -> Unit
        lateinit var drawTimes: () -> Unit
        fun showNote() {
            val at = startOf(day) + minuteOfDay * 60_000L
            picked.text = "📅 ${day.format(dayName)} at ${hma.format(Date(at))}"
            val c = clash(at)
            note.text = if (c == null) "✓ Nothing else then" else "⚠ Overlaps: ${hma.format(Date(c.start))}–${hma.format(Date(c.end))} ${c.title}"
            note.setTextColor(if (c == null) 0xFF2E7D32.toInt() else 0xFFB00020.toInt())
        }
        fun drawDays() {
            if (day !in days) days = (days + day).sorted()
            val items = days.map { dayText(it) } + "📅 Other day…"
            daySpin.adapter = pickAdapter(items)
            daySpin.setSelection(days.indexOf(day), false)
        }
        drawTimes = {
            val now = System.currentTimeMillis()
            slots = ((14..36).map { it * 30 } + minuteOfDay).distinct().sorted().filter { startOf(day) + it * 60_000L > now }
            if (minuteOfDay !in slots) minuteOfDay = slots.firstOrNull() ?: minuteOfDay
            val items = slots.map { m ->
                val at = startOf(day) + m * 60_000L
                hma.format(Date(at)) + (clash(at)?.let { "  ·  busy: ${it.title.take(28)}" } ?: "")
            } + "🕒 Other time…"
            timeSpin.adapter = pickAdapter(items)
            slots.indexOf(minuteOfDay).takeIf { it >= 0 }?.let { timeSpin.setSelection(it, false) }
            showNote()
        }
        daySpin.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (pos < days.size) {
                    if (days[pos] != day) { day = days[pos]; drawTimes(); drawList() }
                } else DatePickerDialog(this@MainActivity, { _, y, m, d ->
                    day = java.time.LocalDate.of(y, m + 1, d); drawDays(); drawTimes(); drawList()
                }, day.year, day.monthValue - 1, day.dayOfMonth).apply {
                    datePicker.minDate = startOf(first)
                    setOnDismissListener { daySpin.setSelection(days.indexOf(day), false) }
                }.show()
            }
        }
        timeSpin.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (pos < slots.size) { minuteOfDay = slots[pos]; showNote() }
                else android.app.TimePickerDialog(this@MainActivity, { _, h, m -> minuteOfDay = h * 60 + m; drawTimes() },
                    minuteOfDay / 60, minuteOfDay % 60, false).apply {
                    setOnDismissListener { slots.indexOf(minuteOfDay).takeIf { it >= 0 }?.let { timeSpin.setSelection(it, false) } }
                }.show()
            }
        }

        drawList = {
            list.removeAllViews()
            val now = System.currentTimeMillis()
            val upcoming = booked.filter { it.end > now }
                .groupBy { java.time.Instant.ofEpochMilli(it.start).atZone(zone).toLocalDate() }.toSortedMap().entries.take(21)
            if (!JobCalendar.allowed(this)) list.addView(label("Calendar access is off, so only Upcoming jobs show here.", 13f))
            if (upcoming.isEmpty()) list.addView(label("Nothing on your calendar in the next 4 months.", 13f))
            for ((d, items) in upcoming) {
                val picked = d == day
                list.addView(label(d.format(dayName) + if (picked) "  ◀ this day" else "", 14f, bold = true).apply {
                    setPadding(dp(4), dp(8), dp(4), 0)
                    if (picked) setTextColor(brand)
                    if (!d.isBefore(first)) setOnClickListener { day = d; drawDays(); drawTimes(); drawList() }
                })
                for (bk in items) {
                    val other = JobCalendar.norm(bk.where) != workCal && bk.where != "Upcoming jobs" && bk.where.isNotBlank()
                    list.addView(label("   ${hma.format(Date(bk.start))}–${hma.format(Date(bk.end))}  ${bk.title}" +
                        if (other) "  (${bk.where})" else "", 14f).apply { maxLines = 2; if (picked) setTextColor(brand) })
                }
            }
        }

        drawDays(); drawTimes(); drawList()
        AlertDialog.Builder(this).setTitle(title)
            .setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Use this time") { _, _ -> then(startOf(day) + minuteOfDay * 60_000L) }
            .setNegativeButton("Cancel") { _, _ -> onCancel() }
            .setOnCancelListener { onCancel() }
            .show()
    }

    // ---- Job photos ----

    /** "📷 Photos" on the job screen: a strip of thumbnails, then Take photo / From gallery. */
    private fun jobPhotos(id: String) {
        val photos = JobPhotos.forJob(this, id)
        header("📷 Photos" + if (photos.isEmpty()) "" else " (${photos.size})")
        if (photos.isNotEmpty()) photoStrip(photos)
        val r = hrow()
        r.addView(button("📷 Take photo", filled = false) { takeJobPhoto(id) }, LinearLayout.LayoutParams(0, dp(50), 1f))
        r.addView(button("🖼 From gallery", filled = false) { pickJobPhotos(id) },
            LinearLayout.LayoutParams(0, dp(50), 1f).apply { marginStart = dp(6) })
    }

    /** Thumbnails in a row that scrolls sideways; tap one to see it big. */
    private fun photoStrip(photos: List<JobPhotos.Photo>, labelFor: ((JobPhotos.Photo) -> String)? = null) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        col.addView(android.widget.HorizontalScrollView(this).apply { addView(row) }, lp(top = 4))
        for (p in photos) {
            val cell = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val img = android.widget.ImageView(this).apply {
                scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
                background = GradientDrawable().apply { cornerRadius = dp(8).toFloat(); setColor(soft) }
                clipToOutline = true
                setOnClickListener { viewPhoto(p) }
            }
            cell.addView(img, LinearLayout.LayoutParams(dp(110), dp(110)))
            val caption = labelFor?.invoke(p) ?: p.note
            if (caption.isNotBlank()) cell.addView(label(caption, 11f).apply { maxLines = 2; maxWidth = dp(110) })
            row.addView(cell, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = dp(6) })
            io.execute { val b = JobPhotos.thumbnail(this, p.id, 220); main.post { b?.let(img::setImageBitmap) } }
        }
    }

    private fun viewPhoto(p: JobPhotos.Photo) {
        Problems.step("view job photo")
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(8), dp(8), dp(8), 0) }
        val img = android.widget.ImageView(this).apply { adjustViewBounds = true }
        box.addView(img, LinearLayout.LayoutParams(-1, -2))
        io.execute { val b = JobPhotos.thumbnail(this, p.id, 1600); main.post { b?.let(img::setImageBitmap) } }
        val job = store.job(p.jobId)
        box.addView(label(listOfNotNull(
            "${dateOf(p.at)} ${timeOf(p.at)}",
            job?.let { "${it.invoice.kind} #${it.shownNumber()} ${it.invoice.name}".trim() },
            if (p.link.isNotEmpty()) "✓ In Google Drive" else "Goes to Google Drive when there's internet",
        ).joinToString(" · "), 12f))
        if (p.note.isNotBlank()) box.addView(label(p.note, 15f))
        AlertDialog.Builder(this).setView(ScrollView(this).apply { addView(box) })
            .setPositiveButton("Close", null)
            .setNeutralButton("Note / delete") { _, _ ->
                val e = EditText(this).apply { setText(p.note); hint = "e.g. Before · old tank tag" }
                AlertDialog.Builder(this).setTitle("Photo").setView(e)
                    .setPositiveButton("Save note") { _, _ -> JobPhotos.update(this, p.id) { it.copy(note = e.text.toString().trim()) }; refreshKeepingForm() }
                    .setNeutralButton("Delete photo") { _, _ ->
                        confirm("Delete this photo from the app? (A copy already in Google Drive stays there.)", "Delete") {
                            JobPhotos.delete(this, p.id); refreshKeepingForm()
                        }
                    }
                    .setNegativeButton("Cancel", null).show()
            }
            .setNegativeButton("Share") { _, _ -> sharePhoto(p) }
            .show()
    }

    private fun refreshKeepingForm() { leaving?.invoke(); leaving = null; current() }

    private fun sharePhoto(p: JobPhotos.Photo) {
        val uri = try {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "Job photo ${dateOf(p.at)} ${p.id.take(5)}.jpg")
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Sippel Jobs/Shared")
            }
            contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)!!.also { u ->
                contentResolver.openOutputStream(u)!!.use { it.write(JobPhotos.file(this, p.id).readBytes()) }
            }
        } catch (e: Exception) { Problems.show(this, "Couldn't share the photo", "Job photo › share", e); return }
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share the photo"))
    }

    private fun takeJobPhoto(id: String) {
        leaving?.invoke()
        Problems.step("job photo: camera")
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "Job ${store.job(id)?.shownNumber().orEmpty()} ${System.currentTimeMillis() % 100000}.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Sippel Jobs")
        }
        val uri = try {
            contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("The phone wouldn't make a place for the photo.")
        } catch (e: Exception) { Problems.show(this, "Couldn't start the camera", "Job photo › make the photo file", e); return }
        // Kept in case Android closes the app while the camera is open.
        getSharedPreferences("jobphoto", MODE_PRIVATE).edit().putString("pending", uri.toString()).putString("job", id).apply()
        val i = Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, uri)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            @Suppress("DEPRECATION") startActivityForResult(i, REQ_JOB_CAMERA)
        } catch (e: ActivityNotFoundException) {
            runCatching { contentResolver.delete(uri, null, null) }
            Problems.show(this, "No camera app", "Job photo › open the camera", e)
        }
    }

    private fun pickJobPhotos(id: String) {
        leaving?.invoke()
        Problems.step("job photo: gallery")
        getSharedPreferences("jobphoto", MODE_PRIVATE).edit().putString("job", id).apply()
        val i = Intent(Intent.ACTION_GET_CONTENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE)
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        try { @Suppress("DEPRECATION") startActivityForResult(Intent.createChooser(i, "Photos for this job"), REQ_JOB_PICK) }
        catch (e: ActivityNotFoundException) { Problems.show(this, "No gallery app", "Job photo › open the gallery", e) }
    }

    /** The camera or the gallery answered: shrink and keep each photo, then upload. */
    private fun onJobPhotos(requestCode: Int, ok: Boolean, data: Intent?) {
        val prefs = getSharedPreferences("jobphoto", MODE_PRIVATE)
        val id = prefs.getString("job", null) ?: return
        val uris = if (requestCode == REQ_JOB_CAMERA) {
            val u = prefs.getString("pending", null)?.let(Uri::parse) ?: return
            prefs.edit().remove("pending").apply()
            if (!ok) { runCatching { contentResolver.delete(u, null, null) }; return }
            listOf(u)
        } else {
            if (!ok || data == null) return
            data.clipData?.let { c -> (0 until c.itemCount).map { c.getItemAt(it).uri } } ?: listOfNotNull(data.data)
        }
        if (uris.isEmpty()) return
        toast(if (uris.size == 1) "Saving the photo…" else "Saving ${uris.size} photos…")
        io.execute {
            val failed = uris.mapNotNull { u -> runCatching { JobPhotos.add(this, id, u) }.exceptionOrNull() }
            main.post {
                failed.firstOrNull()?.let { Problems.show(this, "Couldn't save ${failed.size} photo(s)", "Job photo › shrink and keep", it) }
                Sync.schedule(this)
                if (leaving != null || store.job(id) != null) refreshKeepingForm()
            }
        }
    }

    // ---- Customers: search, then everything about one ----

    private fun customersScreen() {
        page("Customers & jobs")
        val search = EditText(this).apply {
            hint = "Name, phone, street, job # or work"; textSize = 17f; isSingleLine = true
            setText(getSharedPreferences("search", MODE_PRIVATE).getString("customers", ""))
        }
        col.addView(search, lp(top = 4))
        val count = label("", 13f).apply { alpha = 0.7f }
        col.addView(count)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(list)
        val all = Customers.profiles(store.jobs(), store.customers())
        fun draw() {
            val q = search.text.toString()
            getSharedPreferences("search", MODE_PRIVATE).edit().putString("customers", q).apply()
            val found = Customers.search(all, q)
            count.text = if (q.isBlank()) "${all.size} customers · newest first" else "${found.size} match"
            list.removeAllViews()
            for (p in found.take(60)) {
                val c = card()
                c.addView(label(p.name.ifBlank { p.phone }, 17f, bold = true))
                val sub = listOf(p.phone, p.address()).filter { it.isNotBlank() }.joinToString(" · ")
                if (sub.isNotBlank()) c.addView(label(sub, 14f))
                val facts = buildList {
                    if (p.jobs.isNotEmpty()) add("${p.jobs.size} job${if (p.jobs.size == 1) "" else "s"}, last ${dateOf(p.lastSeen)}")
                    else add("from your old tracker")
                    if (p.owed.signum() > 0) add("${Invoice.dollars(p.owed)} owed")
                    if (p.openQuotes.isNotEmpty()) add("${p.openQuotes.size} quote${if (p.openQuotes.size == 1) "" else "s"}")
                }
                c.addView(label(facts.joinToString(" · "), 13f).apply { if (p.owed.signum() > 0) setTextColor(0xFFB00020.toInt()) })
                c.setOnClickListener { show({ customerScreen(p.key) }) }
                list.addView(c, lp(top = 6))
            }
            if (found.isEmpty()) list.addView(label("No one matches. Try part of a name, the last 4 of a phone, or a street.", 14f), lp(top = 8))
        }
        search.addTextChangedListener(watcher { draw() })
        draw()
    }

    private fun customerScreen(key: String) {
        val p = Customers.find(Customers.profiles(store.jobs(), store.customers()), key) ?: run { goBack(); return }
        page(p.name.ifBlank { p.phone })
        Problems.step("customer: ${p.jobs.size} jobs")

        val info = card()
        col.addView(info, lp(top = 4))
        p.names.filter { Customers.nameKey(it) != Customers.nameKey(p.name) }.takeIf { it.isNotEmpty() }?.let {
            info.addView(label("Also: " + it.joinToString(", "), 14f))
        }
        if (p.phone.isNotBlank()) info.addView(label("📞 ${p.phone}", 17f))
        if (p.address().isNotBlank()) info.addView(label("📍 ${p.address()}", 16f))
        val r1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        info.addView(r1, lp(top = 6))
        fun b(row: LinearLayout, t: String, f: () -> Unit) = row.addView(button(t, filled = false, onClick = f),
            LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(4) })
        if (p.phone.isNotBlank()) {
            b(r1, "📞 Call") { runCatching { startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(p.phone)))) } }
            b(r1, "💬 Text") { runCatching { startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(p.phone)))) } }
        }
        if (p.street.isNotBlank()) b(r1, "🚗 Go") { CaptureActivity.navigate(this, p.address()) }
        if (p.phone.isNotBlank()) info.addView(button("🚗 Text \"On my way\"", filled = false) { onMyWay(p.phone, p.name) }, lp(top = 6))
        if (p.phone.isNotBlank()) info.addView(button("⭐ Ask for a review", filled = false) { askReview(p) }, lp(top = 6))

        val r2 = hrow()
        r2.addView(button("📋 New quote", filled = true) { newJobFor(p, Invoice.KINDS[0]) }, LinearLayout.LayoutParams(0, dp(52), 1f))
        r2.addView(button("🧾 New invoice", filled = false) { newJobFor(p, Invoice.KINDS[1]) },
            LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginStart = dp(6) })

        if (p.jobs.isNotEmpty()) {
            header("Money")
            col.addView(label(listOf("Billed ${Invoice.dollars(p.billed)}", "Paid ${Invoice.dollars(p.paid)}",
                "Owed ${Invoice.dollars(p.owed)}").joinToString("  ·  "), 15f, bold = p.owed.signum() > 0)
                .apply { if (p.owed.signum() > 0) setTextColor(0xFFB00020.toInt()) })
        }
        val now = System.currentTimeMillis()
        p.jobs.filter { it.visitAt > now }.minByOrNull { it.visitAt }?.let { j ->
            col.addView(label("📅 Next visit: " + SimpleDateFormat("EEE MMM d, h:mm a", Locale.US).format(Date(j.visitAt)) +
                " (#${j.shownNumber()})", 15f, bold = true).apply { setTextColor(brand) }, lp(top = 8))
        }

        header("Jobs (${p.jobs.size})")
        if (p.jobs.isEmpty()) col.addView(label("None in the app yet" + if (p.old != null) " (they're from your old tracker)." else ".", 14f))
        val shownPhotos = JobPhotos.forJobs(this, p.jobs.map { it.id }.toSet())
        for (j in p.jobs) {
            val inv = j.invoice
            val c = card()
            c.addView(label("${inv.kind} #${j.shownNumber()}" + (if (inv.paid && inv.kind != Invoice.KINDS[0]) "  ✓ paid" else ""), 16f, bold = true))
            val whenText = listOfNotNull(
                dateOf(j.created),
                j.visitAt.takeIf { it > 0 }?.let { "visit ${dateOf(it)}" },
                inv.totalValue().takeIf { it.signum() > 0 }?.let { Invoice.dollars(it) },
                if (j.pdfAt > 0 && !inv.paid && inv.kind != Invoice.KINDS[0]) "not paid" else null,
                shownPhotos.count { it.jobId == j.id }.takeIf { it > 0 }?.let { "📷 $it" },
            ).joinToString(" · ")
            c.addView(label(whenText, 13f))
            val work = inv.combinedLines().map { it.first }.filter { it.isNotBlank() }.joinToString(", ")
            if (work.isNotBlank()) c.addView(label(work, 14f))
            if (inv.street.isNotBlank() && !inv.street.trim().equals(p.street, true)) c.addView(label("📍 ${inv.fullAddress()}", 13f))
            if (inv.notes.isNotBlank()) c.addView(label("📝 ${inv.notes.trim()}", 13f).apply { maxLines = 3 })
            c.setOnClickListener { show({ jobScreen(j.id) }) }
            col.addView(c, lp(top = 6))
        }

        if (shownPhotos.isNotEmpty()) {
            header("📷 Photos (${shownPhotos.size})")
            val numbers = p.jobs.associate { it.id to "#" + it.shownNumber() }
            photoStrip(shownPhotos) { ph -> listOf(numbers[ph.jobId].orEmpty(), ph.note).filter { it.isNotBlank() }.joinToString(" ") }
        }
        val ids = p.jobs.map { it.id }.toSet()
        val receipts = store.logs().filter { it.kind == LogKind.RECEIPT.name && it[Receipts.JOB_ID] in ids }
        if (receipts.isNotEmpty()) {
            header("🧾 Receipts (${receipts.size})")
            for (e in receipts) {
                col.addView(label("${e.date} · ${e["store"].ifBlank { "Receipt" }}" + (Invoice.money(e["total"])?.let { " · ${Invoice.dollars(it)}" } ?: "") +
                    " · ${e["job"]}", 14f).apply { setPadding(dp(4), dp(8), dp(4), dp(8)); setOnClickListener { show({ logScreen(LogKind.RECEIPT, e.id) }) } })
            }
        }
        if (p.old != null) col.addView(label("Also in your old tracker.", 12f).apply { alpha = 0.6f }, lp(top = 12))
    }

    /** Fills the review text: {name} = first name, {link} = your review link (dropped if you haven't set one yet). */
    private fun reviewText(first: String): String {
        val link = settings.reviewLink
        val body = settings.reviewMessage.replace("{name}", first)
        return (if (link.isNotBlank()) body.replace("{link}", link) else body.replace(Regex("[\\s:]*\\{link\\}"), "")).trim()
    }

    private fun askReview(p: Customers.Profile) {
        val first = p.name.trim().substringBefore(' ').ifBlank { "there" }
        runCatching {
            startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(p.phone))).putExtra("sms_body", reviewText(first)))
            getSharedPreferences("reviewsAsked", MODE_PRIVATE).edit().putLong(p.key, System.currentTimeMillis()).apply()
            Problems.step("asked a customer for a review")
        }.onFailure { toast("Couldn't open Messages: ${it.message}") }
    }

    /** Pick an ETA, then open Messages with an "on my way" text to the customer. */
    private fun onMyWay(phone: String, name: String) {
        if (phone.isBlank()) { toast("No phone number for them."); return }
        val first = name.trim().substringBefore(' ').ifBlank { "there" }
        val choices = listOf("Right now" to 0, "~15 minutes" to 15, "~30 minutes" to 30, "~45 minutes" to 45, "~1 hour" to 60)
        AlertDialog.Builder(this).setTitle("On my way — when?")
            .setItems(choices.map { it.first }.toTypedArray()) { _, i ->
                val mins = choices[i].second
                val eta = if (mins == 0) "in a few minutes" else "in about $mins minutes (around ${timeOf(System.currentTimeMillis() + mins * 60_000L)})"
                val text = settings.onMyWayMessage.replace("{name}", first).replace("{eta}", eta)
                runCatching {
                    startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(phone))).putExtra("sms_body", text))
                    Problems.step("texted on-my-way")
                }.onFailure { toast("Couldn't open Messages: ${it.message}") }
            }
            .setNegativeButton("Cancel", null).show()
    }

    /** Past customers with a phone, newest first; one tap texts them a thank-you + your Google review link. */
    private fun reviewsScreen() {
        page("Ask for reviews")
        Problems.step("reviews screen")
        if (settings.reviewLink.isBlank()) {
            val setup = card()
            setup.addView(label("Add your Google review link first", 16f, bold = true))
            setup.addView(label("Open Google Maps, search Sippel Plumbing, tap your business profile → \"Ask for reviews\", and copy the link. Paste it here once and every text includes it.", 14f))
            val rr = hrow()
            rr.addView(button("Paste review link", filled = true) {
                val clip = getSystemService(ClipboardManager::class.java).primaryClip
                val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
                if (text.startsWith("http")) { settings.reviewLink = text; toast("Saved"); show({ reviewsScreen() }) }
                else toast("Copy your Google review link first")
            }, LinearLayout.LayoutParams(0, dp(52), 1f))
            rr.addView(button("Open settings", filled = false) { show({ settingsScreen() }) },
                LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginStart = dp(6) })
            col.addView(setup, lp(top = 4))
            col.addView(label("You can still send asks now — they just won't include the link until you add it.", 13f).apply { alpha = 0.7f }, lp(top = 6))
        }
        val search = EditText(this).apply { hint = "Find a customer"; textSize = 17f; isSingleLine = true }
        col.addView(search, lp(top = 8))
        val count = label("", 13f).apply { alpha = 0.7f }
        col.addView(count)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(list)
        val asked = getSharedPreferences("reviewsAsked", MODE_PRIVATE)
        val all = Customers.profiles(store.jobs(), store.customers()).filter { it.phone.isNotBlank() }
        fun draw() {
            val found = Customers.search(all, search.text.toString())
                .sortedWith(compareBy<Customers.Profile> { asked.getLong(it.key, 0) > 0 }.thenByDescending { it.lastSeen })
            count.text = "${found.size} customer${if (found.size == 1) "" else "s"} with a phone number · not-yet-asked first"
            list.removeAllViews()
            for (p in found.take(80)) {
                val c = card()
                c.addView(label(p.name.ifBlank { p.phone }, 17f, bold = true))
                c.addView(label(listOf(p.phone, if (p.jobs.isNotEmpty()) "last ${dateOf(p.lastSeen)}" else "old customer").joinToString(" · "), 13f))
                val askedAt = asked.getLong(p.key, 0)
                if (askedAt > 0) c.addView(label("✓ Asked ${dateOf(askedAt)}", 13f).apply { setTextColor(0xFF2F7D4F.toInt()) })
                c.addView(button(if (askedAt > 0) "Ask again" else "⭐ Ask for a review", filled = askedAt == 0L) { askReview(p); draw() }, lp(top = 8))
                list.addView(c, lp(top = 6))
            }
            if (found.isEmpty()) list.addView(label("No customers with a phone number yet.", 14f), lp(top = 8))
        }
        search.addTextChangedListener(watcher { draw() })
        draw()
    }

    private fun newJobFor(p: Customers.Profile, kind: String) {
        val j = store.create(Job(invoice = p.invoice().copy(kind = kind)))
        fresh[j.id] = j.invoice
        Problems.step("new ${kind.lowercase()} for a customer from search")
        show({ jobScreen(j.id) })
    }

    /** Runs once after a visit is picked (e.g. send the invite that was waiting for it). */
    private var afterVisit: (() -> Unit)? = null

    private fun send(saved: Job) {
        leaving?.invoke() // so a phone number typed after making the PDF is used
        val job = store.job(saved.id) ?: saved
        val inv = job.invoice
        val uri = Uri.parse(job.pdfUri)
        // A visit still to come: send a calendar invite along with it, and say the time in the text too.
        val invite = if (job.visitAt > System.currentTimeMillis())
            runCatching { saveInvite(job) }.onFailure {
                Problems.save(this, Problems.report("Send to customer › calendar invite", it))
                toast("Couldn't make the calendar invite (details in Settings › Problem reports): ${it.message}")
            }.getOrNull() else null
        val visitText = if (invite != null) " I'll see you ${SimpleDateFormat("EEEE, MMM d 'at' h:mm a", Locale.US).format(Date(job.visitAt))}" +
            " (the calendar invite adds it to your calendar)." else ""
        val intent = (if (invite == null) Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newUri(contentResolver, job.pdfName, uri)
        } else Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(uri, invite))
            clipData = ClipData.newUri(contentResolver, job.pdfName, uri).apply { addItem(ClipData.Item(invite)) }
        }).apply {
            putExtra(Intent.EXTRA_SUBJECT, "Sippel Plumbing ${inv.kind.lowercase()}")
            putExtra(Intent.EXTRA_TEXT, "Hi ${inv.name.trim().substringBefore(' ')}, here is your ${inv.kind.lowercase()} from Sippel Plumbing.$visitText Thank you!")
            if (inv.phone.isNotBlank()) putExtra("address", inv.phone.trim())
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "Send to customer"))
    }

    private fun open(job: Job) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(job.pdfUri), "application/pdf")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (e: ActivityNotFoundException) {
            toast("No PDF viewer on this phone. It's in Downloads › Sippel Invoices.")
        }
    }

    // ---- Gas and car repairs ----

    private fun logScreen(kind: LogKind, id: String?) {
        val old = id?.let(store::log)
        page(kind.title)
        var date = old?.date ?: today()
        val dateButton = button("Date: $date", filled = false) {}
        dateButton.setOnClickListener {
            val cal = Calendar.getInstance()
            runCatching {
                val (y, m, d) = date.split("-").map { it.toInt() }
                cal.set(y, m - 1, d)
            }
            DatePickerDialog(this, { _, y, m, d ->
                date = "%04d-%02d-%02d".format(y, m + 1, d)
                dateButton.text = "Date: $date"
            }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
        }
        col.addView(dateButton, lp(top = 8))
        openReceipt = null
        if (kind == LogKind.RECEIPT && old != null) receiptExtras(old)
        val inputs = kind.fields.associate { f ->
            f.key to field(f.label, if (f.number) InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            else InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, old?.get(f.key).orEmpty())
        }
        if (kind == LogKind.GAS) col.addView(label("Fill in any two of total, gallons and price; the app works out the third.", 13f))
        if (kind == LogKind.OTHER || kind == LogKind.RECEIPT) {
            val category = inputs.getValue("category")
            val cats = if (kind == LogKind.RECEIPT) LogKind.RECEIPT_CATEGORIES else LogKind.CATEGORIES
            col.addView(button("Pick a category", filled = false) {
                AlertDialog.Builder(this).setTitle("Category")
                    .setItems(cats.toTypedArray()) { _, i -> category.setText(cats[i]) }
                    .setNegativeButton("Cancel", null).show()
            }, lp(top = 4))
        }

        fun values() = kind.complete(inputs.mapValues { it.value.text.toString().trim() })
        col.addView(button("Save", filled = true, color = accent) {
            val v = values()
            if (v.values.all { it.isBlank() }) { toast("Nothing typed in"); return@button }
            // Keeps what isn't on the form (a receipt's photo, its job, its Drive link).
            val entry = (old ?: LogEntry(kind = kind.name)).copy(date = date, values = (old?.values ?: emptyMap()) + v,
                updated = System.currentTimeMillis())
            // A receipt counted in a job's expenses: a corrected total changes them by the difference.
            val was = old?.let { store.log(it.id) }
            val countedJob = was?.get(Spend.COUNTED_IN)?.takeIf { it.isNotEmpty() }?.let(store::job)
            if (countedJob != null) {
                val diff = (Invoice.money(entry["total"]) ?: java.math.BigDecimal.ZERO) - (Invoice.money(was["total"]) ?: java.math.BigDecimal.ZERO)
                if (diff.signum() != 0) store.put(countedJob.copy(invoice = countedJob.invoice.copy(
                    expenses = Spend.adjust(countedJob.invoice.expenses, diff)), updated = System.currentTimeMillis()))
            }
            store.put(entry)
            Sync.schedule(this)
            toast("${kind.title} saved")
            goBack()
        }, LinearLayout.LayoutParams(-1, dp(58)).apply { topMargin = dp(20) })
        if (old != null) col.addView(button("Delete", filled = false) {
            confirm("Delete this ${kind.title.lowercase()} entry?", "Delete") {
                // Out of the job's expenses too (the parts-search estimates it replaced count again).
                store.log(old.id)?.let { uncountReceipt(it) }
                store.deleteLog(old.id)
                deletedNote()
                goBack()
            }
        }, lp(top = 24))
    }


    // ---- Receipts: photo → job → Claude reads it → Google Drive; searchable ----

    /** Opens the camera; the photo is saved in Pictures › Sippel Receipts. */
    private fun scanReceipt() {
        leaving?.invoke()
        Problems.step("scan receipt")
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, "Receipt ${today()} ${System.currentTimeMillis() % 100000}.jpg")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Sippel Receipts")
        }
        val uri = try {
            contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("The phone wouldn't make a place for the photo.")
        } catch (e: Exception) { Problems.show(this, "Couldn't start the camera", "Scan receipt › make the photo file", e); return }
        // Kept in case Android closes the app while the camera is open.
        getSharedPreferences("receipt", MODE_PRIVATE).edit().putString("pending", uri.toString()).apply()
        val i = Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, uri)
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            @Suppress("DEPRECATION") startActivityForResult(i, REQ_CAMERA)
        } catch (e: ActivityNotFoundException) {
            runCatching { contentResolver.delete(uri, null, null) }
            Problems.show(this, "No camera app", "Scan receipt › open the camera", e)
        }
    }

    private fun onReceiptPhoto(ok: Boolean) {
        val prefs = getSharedPreferences("receipt", MODE_PRIVATE)
        val uri = prefs.getString("pending", null)?.let(Uri::parse) ?: return
        prefs.edit().remove("pending").apply()
        if (!ok) { runCatching { contentResolver.delete(uri, null, null) }; return }
        val entry = LogEntry(kind = LogKind.RECEIPT.name, values = mapOf(Receipts.PHOTO to uri.toString()))
        io.execute {
            val r = runCatching { Receipts.keep(this, entry.id, uri) }
            main.post {
                r.exceptionOrNull()?.let { Problems.show(this, "Couldn't save the receipt photo", "Scan receipt › shrink and keep the photo", it); return@post }
                // Claude reads it first (store, total, what kind of receipt); only parts ask for a job.
                store.put(entry)
                Sync.schedule(this)
                show({ logScreen(LogKind.RECEIPT, entry.id) })
                if (settings.claudeKey.isBlank()) askCategory(entry.id) else readReceipt(entry.id, r.getOrThrow(), justScanned = true)
            }
        }
    }

    private fun tagJob(e: LogEntry, job: Job?): LogEntry = e.copy(values = e.values +
        (Receipts.JOB_ID to (job?.id ?: "")) + ("job" to (job?.let { "${it.invoice.kind} #${it.shownNumber()} ${it.invoice.name.trim()}".trim() } ?: "")),
        updated = System.currentTimeMillis())

    /** Quotes and invoices, newest first, plus "Not for a job". */
    /** [cancelIsNone]: backing out means "not for a job" (a new scan); otherwise backing out changes nothing. */
    private fun pickJob(title: String, cancelIsNone: Boolean = true, then: (Job?) -> Unit) {
        // A dropdown: open quotes first, then invoices, newest at the top of each.
        val jobs = Spend.receiptChoices(store.jobs())
        if (jobs.isEmpty()) { then(null); return }
        val labels = jobs.map { j ->
            listOf((if (j.invoice.kind == Invoice.KINDS[0]) "📋 Quote" else "🧾 Invoice") + " #${j.shownNumber()}",
                j.invoice.name.trim(), j.invoice.street.trim()).filter { it.isNotBlank() }.joinToString(" · ")
        }
        val spinner = android.widget.Spinner(this, android.widget.Spinner.MODE_DROPDOWN).apply { adapter = pickAdapter(labels) }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(label("Open quotes are listed first, then invoices, newest at the top.", 13f))
            addView(spinner, LinearLayout.LayoutParams(-1, dp(56)).apply { topMargin = dp(6) })
        }
        var answered = false
        AlertDialog.Builder(this).setTitle(title).setView(box)
            .setPositiveButton("Use this job") { _, _ -> answered = true; then(jobs[spinner.selectedItemPosition]) }
            .setNeutralButton("Not for a job") { _, _ -> answered = true; then(null) }
            .setOnDismissListener { if (!answered && cancelIsNone) { answered = true; then(null) } }
            .show()
    }

    /** Claude reads the photo and fills in what's still blank (store, total, date, items). */
    /** What kind of receipt (no Claude key, or Claude couldn't tell): parts then ask which job. */
    private fun askCategory(id: String) {
        val cats = LogKind.RECEIPT_CATEGORIES
        AlertDialog.Builder(this).setTitle("What's this receipt for?")
            .setItems(cats.map { c -> when (c) { "Parts" -> "🔧 Parts for a job"; "Gas" -> "⛽ Gas"; "Car repair" -> "🚚 Car repair";
                "Tools" -> "🛠 Tools"; "Supplies" -> "📦 Supplies"; else -> "Other" } }.toTypedArray()) { _, i ->
                store.log(id)?.let { store.put(it.copy(values = it.values + ("category" to cats[i]), updated = System.currentTimeMillis())) }
                Sync.schedule(this)
                if (cats[i] == "Parts") askPartsJob(id) else if (openReceipt == id) current()
            }
            .setNegativeButton("Later", null).show()
    }

    /** Parts receipt: which open quote or invoice it's for (the dropdown), then the expenses cross-check shows. */
    private fun askPartsJob(id: String) {
        val e = store.log(id) ?: return
        if (e[Receipts.JOB_ID].isNotEmpty()) { if (openReceipt == id) current(); return }
        pickJob("Parts from ${e["store"].ifBlank { "this receipt" }}: which job?", cancelIsNone = false) { j ->
            store.log(id)?.let { store.put(tagJob(it, j)) }
            Sync.schedule(this)
            if (openReceipt == id) current()
        }
    }

    private fun readReceipt(id: String, jpeg: ByteArray? = null, justScanned: Boolean = false) {
        val key = settings.claudeKey
        if (key.isBlank()) { toast("Type the store and total. (With a Claude key in Settings, receipts are read for you.)"); return }
        toast("Claude is reading the receipt…")
        val model = settings.claudeModel
        io.execute {
            val photo = jpeg ?: Receipts.file(this, id).takeIf { it.exists() }?.readBytes()
            val r = runCatching { ReceiptReader.read(key, model, photo ?: error("The receipt photo is missing.")) }
            main.post {
                val e = store.log(id) ?: return@post
                r.exceptionOrNull()?.let {
                    Problems.show(this, "Couldn't read the receipt", "Receipt › Claude reading the photo", it, extra = ReceiptReader.lastReport)
                    if (justScanned) askCategory(id)
                    return@post
                }
                val read = r.getOrThrow()
                fun keep(k: String, v: String) = if (e[k].isBlank() && v.isNotBlank()) k to v else null
                val add = listOfNotNull(keep("store", read.store), keep("total", read.total), keep(Receipts.ITEMS, read.items.joinToString("\n")),
                    keep("category", read.category), keep("gallons", read.gallons)).toMap()
                store.put(e.copy(values = e.values + add, date = if (read.date.isNotBlank()) read.date else e.date, updated = System.currentTimeMillis()))
                Sync.schedule(this)
                val category = store.log(id)?.get("category").orEmpty()
                toast("Read: ${read.store.ifBlank { "store?" }} ${read.total.takeIf { it.isNotBlank() }?.let { "$$it" } ?: ""}" +
                    (if (category.isNotBlank()) " · $category" else "") + (if (read.note.isNotBlank()) " (${read.note})" else ""))
                when {
                    !justScanned -> if (openReceipt == id) current()
                    category.isBlank() -> { if (openReceipt == id) current(); askCategory(id) }
                    category == "Parts" -> { if (openReceipt == id) current(); askPartsJob(id) }
                    else -> if (openReceipt == id) current()
                }
            }
        }
    }

    /** The receipt being shown, so a reading that comes back can refresh it. */
    private var openReceipt: String? = null

    /** All receipts, newest first; search by store, product, dollar amount, job or date. [jobId]: only that job's. */
    private fun receiptsScreen(jobId: String? = null) {
        val job = jobId?.let(store::job)
        page(if (job != null) "Receipts for #${job.shownNumber()}" else "Receipts")
        col.addView(button("📷 Scan a receipt", filled = true) { scanReceipt() }, LinearLayout.LayoutParams(-1, dp(56)).apply { topMargin = dp(4) })
        val search = field("Search: product, store, $ amount, job…", InputType.TYPE_CLASS_TEXT, "")
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(list)
        val all = store.logs().filter { it.kind == LogKind.RECEIPT.name && (jobId == null || it[Receipts.JOB_ID] == jobId) }
        val thumbs = HashMap<String, android.graphics.Bitmap?>()
        fun draw() {
            list.removeAllViews()
            val q = search.text.toString().trim()
            val shown = all.filter { Receipts.matches(it, q) }
            val total = shown.mapNotNull { Invoice.money(it["total"]) }.fold(java.math.BigDecimal.ZERO, java.math.BigDecimal::add)
            list.addView(label(if (all.isEmpty()) "No receipts yet." else "${shown.size} receipt${if (shown.size == 1) "" else "s"} · ${Invoice.dollars(total)}", 14f, bold = true), lp(top = 6))
            for (r in shown.take(150)) {
                val c = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                val card = card()
                card.addView(c)
                val img = android.widget.ImageView(this).apply { scaleType = android.widget.ImageView.ScaleType.CENTER_CROP }
                img.setImageBitmap(thumbs.getOrPut(r.id) { Receipts.thumbnail(this, r.id, 160) })
                c.addView(img, LinearLayout.LayoutParams(dp(56), dp(56)))
                val text = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, 0, 0) }
                text.addView(label("${r["store"].ifBlank { "Receipt" }} ${r["total"].takeIf { it.isNotBlank() }?.let { "$$it" } ?: ""}", 16f, bold = true))
                text.addView(label(listOf(r.date, r["job"]).filter { it.isNotBlank() }.joinToString(" · "), 13f))
                // Show the item that matched the search, so you see why it's here.
                val words = q.lowercase().split(Regex("\\s+")).filter { it.length > 1 }
                r[Receipts.ITEMS].lines().firstOrNull { line -> words.isNotEmpty() && words.any { it.removePrefix("$") in line.lowercase() } }
                    ?.let { text.addView(label("… $it", 13f)) }
                c.addView(text, LinearLayout.LayoutParams(0, -2, 1f))
                card.setOnClickListener { show({ logScreen(LogKind.RECEIPT, r.id) }) }
                list.addView(card, lp(top = 6))
            }
        }
        search.addTextChangedListener(watcher { draw() })
        draw()
    }

    /** The top of a receipt's page: its photo and what to do with it. */
    private fun receiptExtras(e: LogEntry) {
        openReceipt = e.id
        Receipts.thumbnail(this, e.id, 900)?.let { bmp ->
            col.addView(android.widget.ImageView(this).apply {
                setImageBitmap(bmp); adjustViewBounds = true
                setOnClickListener {
                    runCatching {
                        startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(e[Receipts.PHOTO]), "image/*")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    }.onFailure { toast("Couldn't open the photo") }
                }
            }, LinearLayout.LayoutParams(-1, dp(240)).apply { topMargin = dp(8) })
        }
        if (e[Receipts.LINK].isNotEmpty()) col.addView(label("✓ In Google Drive › Sippel Receipts", 13f))
        else col.addView(label(if (settings.sheetUrl.isBlank()) "Connect the Google Sheet in Settings to keep the photos in Google Drive."
            else "Goes to Google Drive › Sippel Receipts when there's internet.", 13f))
        val r = hrow()
        r.addView(button(if (e[Receipts.JOB_ID].isBlank()) "Tag a job" else "Change job", filled = false) {
            pickJob("Which job is this receipt for?", cancelIsNone = false) { j ->
                store.log(e.id)?.let { now -> store.put(tagJob(if (j?.id == now[Spend.COUNTED_IN]) now else uncountReceipt(now), j)); Sync.schedule(this); current() }
            }
        }, LinearLayout.LayoutParams(0, dp(50), 1f))
        r.addView(button("Read it again", filled = false) {
            store.log(e.id)?.let { store.put(it.copy(values = it.values - listOf("store", "total", Receipts.ITEMS))) }
            readReceipt(e.id)
        }, LinearLayout.LayoutParams(0, dp(50), 1f).apply { marginStart = dp(6) })
        receiptExpenses(e)
    }

    /**
     * The receipt and its job's expenses, cross-checked with the parts search: if the search already put
     * estimates for these parts in the expenses, the receipt's real total replaces them instead of adding on top.
     */
    private fun receiptExpenses(e: LogEntry) {
        val job = e[Receipts.JOB_ID].takeIf { it.isNotBlank() }?.let(store::job) ?: return
        val total = Invoice.money(e["total"]) ?: return
        val box = card()
        col.addView(box, lp(top = 8))
        if (e[Spend.COUNTED_IN] == job.id) {
            box.addView(label("✓ ${Invoice.dollars(total)} is in #${job.shownNumber()}'s expenses (${Sync.ref(e)})" +
                (e[Spend.REPLACED].takeIf { it.isNotBlank() }?.let { "\nIt replaced the parts-search estimates for: $it" } ?: ""), 14f))
            box.addView(button("Take it out of the expenses", filled = false) {
                store.log(e.id)?.let { uncountReceipt(it) }
                Sync.schedule(this); current()
            }, lp(top = 4))
            return
        }
        val cands = Spend.candidates(job, e)
        if (cands.isEmpty()) {
            box.addView(label(if (job.partCosts.any { it.receipt.isEmpty() })
                "The parts search's estimates in #${job.shownNumber()} are from another store, so this receipt adds on top." else
                "Not counted in #${job.shownNumber()}'s expenses yet (if you typed it in there yourself before, leave it).", 13f))
            box.addView(button("Add ${Invoice.dollars(total)} to #${job.shownNumber()}'s expenses", filled = false) { countReceipt(e.id, emptyList()) }, lp(top = 4))
            return
        }
        val est = Spend.sum(cands.map { it.first })
        box.addView(label("⚠ The parts search already put ${Invoice.dollars(est)} in #${job.shownNumber()}'s expenses for parts from " +
            "${e["store"].ifBlank { "this store" }}:\n" + cands.joinToString("\n") { (p, s) ->
                "• ${p.name} ${Invoice.money(p.cost)?.let(Invoice::dollars).orEmpty()}${if (s >= 2) "  (on this receipt)" else ""}" } +
            "\nCount the receipt instead of those, so nothing is counted twice.", 14f, bold = false))
        box.addView(button("Use the receipt's ${Invoice.dollars(total)} instead of the estimates", filled = true) {
            val names = cands.map { (p, _) -> "${p.name} ${Invoice.money(p.cost)?.let(Invoice::dollars).orEmpty()}" }.toTypedArray()
            val checked = cands.map { it.second >= 2 }.toBooleanArray()
            if (checked.none { it }) checked.fill(true)
            AlertDialog.Builder(this).setTitle("Which parts are on this receipt?")
                .setMultiChoiceItems(names, checked) { _, i, on -> checked[i] = on }
                .setPositiveButton("Use the receipt") { _, _ -> countReceipt(e.id, cands.filterIndexed { i, _ -> checked[i] }.map { it.first }) }
                .setNegativeButton("Cancel", null).show()
        }, lp(top = 6))
        box.addView(button("It's for other things: add it on top", filled = false) { countReceipt(e.id, emptyList()) }, lp(top = 4))
    }

    private fun countReceipt(receiptId: String, covered: List<PartCost>) {
        val r = store.log(receiptId) ?: return
        val job = store.job(r[Receipts.JOB_ID]) ?: return
        Problems.step("receipt ${Sync.ref(r)} counted in #${job.shownNumber()}, replacing ${covered.size} estimates")
        val (j, rec) = Spend.count(job, r, covered)
        store.put(j); store.put(rec)
        Sync.schedule(this)
        toast("#${j.shownNumber()} expenses: ${j.invoice.expenses.let { Invoice.money(it)?.let(Invoice::dollars) ?: it }}")
        current()
    }

    /** Takes a receipt out of the job it's counted in; returns the receipt (saved). */
    private fun uncountReceipt(r: LogEntry): LogEntry {
        val job = r[Spend.COUNTED_IN].takeIf { it.isNotEmpty() }?.let(store::job) ?: return r
        val (j, rec) = Spend.uncount(job, r)
        store.put(j); store.put(rec)
        return rec
    }

    /** Revenue, expenses, profit, miles and hours (from trips) for a week, month or year, and $ per hour. */
    private fun summaryScreen() {
        page("Summary")
        val periods = Summary.periods(java.time.LocalDate.now())
        val prefs = getSharedPreferences("summary", MODE_PRIVATE)
        val spin = android.widget.Spinner(this, android.widget.Spinner.MODE_DROPDOWN).apply { adapter = pickAdapter(periods.map { it.first }) }
        col.addView(spin, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(body)
        val dayFmt = java.time.format.DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)
        fun usd(d: java.math.BigDecimal) = (if (d.signum() < 0) "−" else "") + Invoice.dollars(d.abs())
        fun line(name: String, value: String, size: Float = 16f, bold: Boolean = false) = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(label(name, size, bold), LinearLayout.LayoutParams(0, -2, 1f))
            addView(label(value, size, bold).apply { gravity = Gravity.END }, LinearLayout.LayoutParams(-2, -2))
        }
        fun draw(i: Int) {
            val (name, from, to) = periods[i]
            Problems.step("summary: $name")
            val r = Summary.build(store.jobs(), store.trips(), store.logs(), from, to)
            body.removeAllViews()
            body.addView(label("${from.format(dayFmt)} – ${to.format(dayFmt)}", 13f).apply { alpha = 0.7f })

            fun section(title: String) = card().also { c ->
                body.addView(c, lp(top = 10))
                c.addView(label(title, 15f, bold = true).apply { setTextColor(brand) })
            }
            section("💵 Money").apply {
                addView(line("Revenue (${r.invoices} invoice${if (r.invoices == 1) "" else "s"})", usd(r.revenue), 17f, true))
                addView(label("Invoices are counted on the day their PDF was made.", 12f).apply { alpha = 0.7f })
                if (r.unpaid.signum() > 0) addView(line("   not marked paid yet", usd(r.unpaid), 14f))
                addView(line("Expenses", "− ${usd(r.expenses)}", 16f))
                addView(line("   job expenses (parts on invoices)", usd(r.jobExpenses), 14f))
                if (r.gas.signum() != 0) addView(line("   gas", usd(r.gas), 14f))
                if (r.repairs.signum() != 0) addView(line("   car repairs", usd(r.repairs), 14f))
                for ((cat, v) in r.receipts.toSortedMap()) addView(line("   receipts: ${cat.lowercase()}", usd(v), 14f))
                if (r.other.signum() != 0) addView(line("   other expenses", usd(r.other), 14f))
                addView(line("Profit", usd(r.profit), 19f, true).apply {
                    (getChildAt(1) as TextView).setTextColor(if (r.profit.signum() < 0) 0xFFB00020.toInt() else 0xFF2E7D32.toInt())
                }, lp(top = 6))
            }
            section("⏱ Hours and hourly rate").apply {
                addView(line("Hours worked (${r.trips} trip${if (r.trips == 1) "" else "s"})", Summary.hoursText(r.hours), 17f, true))
                addView(line("Revenue per hour", r.rate()?.let { usd(it) + "/hr" } ?: "—", 16f))
                addView(line("Profit per hour", r.profitRate()?.let { usd(it) + "/hr" } ?: "—", 16f, true))
                addView(label("Hours come from trips tied to an invoice or quote: from leaving until you're home or start the next job (driving and time on site). Errands aren't counted — only job trips, start to finish.", 12f).apply { alpha = 0.7f })
                if (r.longTrips > 0) addView(label("⚠ ${r.longTrips} trip${if (r.longTrips == 1) " was" else "s were"} left running over " +
                    "${Summary.MAX_TRIP_HOURS.toInt()} hours: counted as ${Summary.MAX_TRIP_HOURS.toInt()}. Fix the times under Expenses (tap the trip).", 13f))
            }
            section("🚗 Mileage").apply {
                addView(line("Miles driven", "${miles(r.miles)} mi", 17f, true))
                if (r.allTrips > 0) addView(line("   average per trip", "${miles(r.miles / r.allTrips)} mi", 14f))
                if (r.invoices > 0) addView(line("   on invoiced jobs", "${miles(r.jobs.sumOf { it.miles })} mi", 14f))
            }
            if (r.jobs.isNotEmpty()) {
                body.addView(label("Jobs invoiced", 15f, bold = true).apply { setTextColor(brand); setPadding(dp(4), dp(14), dp(4), dp(2)) })
                for (l in r.jobs) {
                    val c = card()
                    body.addView(c, lp(top = 6))
                    c.addView(label(l.job.title(), 15f, bold = true))
                    c.addView(label(listOfNotNull(
                        "${usd(l.revenue)} − ${usd(l.expenses)} = ${usd(l.profit)} profit",
                        if (l.hours > 0) "${Summary.hoursText(l.hours)} · ${l.rate()?.let { usd(it) }}/hr" else "no trips logged",
                        if (l.miles > 0) "${miles(l.miles)} mi" else null,
                    ).joinToString(" · "), 13f))
                    c.setOnClickListener { show({ jobScreen(l.job.id) }) }
                }
            }
        }
        val start = prefs.getInt("period", 2).coerceIn(0, periods.size - 1)
        spin.setSelection(start, false)
        spin.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long) {
                prefs.edit().putInt("period", pos).apply(); draw(pos)
            }
        }
        draw(start)
    }

    // ---- Expenses: gas, car repairs, anything else, and trips ----

    private fun historyScreen() {
        page("Expenses")
        col.addView(button("📊 Summary: revenue, profit, miles, hours", filled = false) { show({ summaryScreen() }) },
            LinearLayout.LayoutParams(-1, dp(56)).apply { topMargin = dp(4) })
        col.addView(button("+ New expense", filled = true) { show({ logScreen(LogKind.OTHER, null) }) },
            LinearLayout.LayoutParams(-1, dp(56)).apply { topMargin = dp(4) })
        val quick = hrow()
        quick.addView(button("⛽ Gas", filled = false) { show({ logScreen(LogKind.GAS, null) }) }, LinearLayout.LayoutParams(0, dp(52), 1f))
        quick.addView(button("🔧 Car", filled = false) { show({ logScreen(LogKind.REPAIR, null) }) },
            LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginStart = dp(6) })
        quick.addView(button("🚗 Trip", filled = false) { startErrand() },
            LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginStart = dp(6) })
        val rec = hrow()
        rec.addView(button("📷 Scan receipt", filled = false) { scanReceipt() }, LinearLayout.LayoutParams(0, dp(52), 1f))
        rec.addView(button("🔎 Receipts", filled = false) { show({ receiptsScreen() }) },
            LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginStart = dp(6) })
        val trips = store.trips().filter { it.end > 0 }
        val logs = store.logs()
        val month = today().substring(0, 7)
        val monthMiles = trips.filter { dateOf(it.start).startsWith(month) }.sumOf { it.miles }
        fun sum(kind: LogKind, key: String) = logs.filter { it.kind == kind.name && it.date.startsWith(month) }
            .mapNotNull { Invoice.money(it[key]) }.fold(java.math.BigDecimal.ZERO, java.math.BigDecimal::add)
        val monthGas = sum(LogKind.GAS, "total")
        val monthRepairs = sum(LogKind.REPAIR, "cost")
        val monthOther = sum(LogKind.OTHER, "cost")
        val monthReceipts = sum(LogKind.RECEIPT, "total")
        header("This month")
        col.addView(label("${Invoice.dollars(monthGas + monthRepairs + monthOther + monthReceipts)} spent · ${miles(monthMiles)} miles driven", 16f, bold = true))
        col.addView(label("Gas ${Invoice.dollars(monthGas)} · Car repairs ${Invoice.dollars(monthRepairs)} · Receipts ${Invoice.dollars(monthReceipts)} · Other ${Invoice.dollars(monthOther)}", 14f))
        header("Everything")

        data class Entry(val sortKey: String, val view: () -> View)
        val entries = trips.map { t ->
            Entry(dateOf(t.start) + timeOf(t.start)) {
                card().apply {
                    addView(label("🚗 ${miles(t.miles)} mi · ${t.label}", 16f, bold = true))
                    addView(label("${dateOf(t.start)} · ${timeOf(t.start)} to ${timeOf(t.end)}" +
                        (if (t.address.isNotBlank()) " · ${t.address}" else ""), 13f))
                    if (t.notes.isNotBlank()) addView(label(t.notes, 13f))
                    setOnClickListener { editTrip(t) }
                }
            }
        } + logs.map { l ->
            Entry(l.date + "~") {
                card().apply {
                    if (l.kind == LogKind.GAS.name) {
                        addView(label("⛽ Gas ${l["total"].takeIf { it.isNotBlank() }?.let { "$$it" } ?: ""}", 16f, bold = true))
                        addView(label(listOf(l.date, l["gallons"].takeIf { it.isNotBlank() }?.let { "$it gal" },
                            l["station"], l["odometer"].takeIf { it.isNotBlank() }?.let { "odometer $it" })
                            .filterNot { it.isNullOrBlank() }.joinToString(" · "), 13f))
                    } else if (l.kind == LogKind.RECEIPT.name) {
                        addView(label("🧾 ${l["store"].ifBlank { "Receipt" }} ${l["total"].takeIf { it.isNotBlank() }?.let { "$$it" } ?: ""}", 16f, bold = true))
                        addView(label(listOf(l.date, l["job"]).filter { it.isNotBlank() }.joinToString(" · "), 13f))
                    } else if (l.kind == LogKind.OTHER.name) {
                        addView(label("🧾 ${l["what"].ifBlank { "Expense" }} ${l["cost"].takeIf { it.isNotBlank() }?.let { "$$it" } ?: ""}", 16f, bold = true))
                        addView(label(listOf(l.date, l["category"], l["vendor"]).filter { it.isNotBlank() }.joinToString(" · "), 13f))
                    } else {
                        addView(label("🔧 ${l["what"].ifBlank { "Car repair" }} ${l["cost"].takeIf { it.isNotBlank() }?.let { "$$it" } ?: ""}", 16f, bold = true))
                        addView(label(listOf(l.date, l["shop"]).filter { it.isNotBlank() }.joinToString(" · "), 13f))
                    }
                    setOnClickListener { show({ logScreen(LogKind.valueOf(l.kind), l.id) }) }
                }
            }
        }
        if (entries.isEmpty()) col.addView(label("Nothing yet.", 15f), lp(top = 12))
        for (e in entries.sortedByDescending { it.sortKey }.take(200)) col.addView(e.view(), lp(top = 8))
    }

    private fun editTrip(t: Trip) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        val m = EditText(this).apply {
            hint = "Miles"; inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL; setText(miles(t.miles))
        }
        val n = EditText(this).apply { hint = "Notes (e.g. Menards run)"; setText(t.notes) }
        box.addView(m); box.addView(n)
        AlertDialog.Builder(this).setTitle("${t.label} · ${dateOf(t.start)}").setView(box)
            .setPositiveButton("Save") { _, _ ->
                store.put(t.copy(miles = m.text.toString().toDoubleOrNull() ?: t.miles, notes = n.text.toString().trim(),
                    updated = System.currentTimeMillis()))
                Sync.schedule(this); current()
            }
            .setNeutralButton("Delete") { _, _ ->
                confirm("Delete this trip?", "Delete") { store.deleteTrip(t.id); deletedNote(); current() }
            }
            .setNegativeButton("Cancel", null).show()
    }

    // ---- Settings ----

    private fun settingsScreen() {
        val updates = Button(this).apply {
            text = "⟳ Updates"; textSize = 15f; isAllCaps = false; background = null; setTextColor(brand)
            setOnClickListener { Updater.check(this@MainActivity, quiet = false) }
        }
        page("Settings", trailing = updates)
        header("On every invoice")
        val payable = field("Make checks payable to", InputType.TYPE_TEXT_FLAG_CAP_WORDS, settings.payableTo)
        val address = field("Address", InputType.TYPE_TEXT_FLAG_CAP_WORDS, settings.payableAddress)


        header("Standard items (one per line)")
        val items = field("Items", InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE,
            settings.standardItems.joinToString("\n")).apply { gravity = Gravity.TOP or Gravity.START }

        header("Flat-rate price book")
        col.addView(label("Set a flat price for a job and it fills in automatically when you pick that item on an " +
            "invoice. Leave one blank to keep using the last price you charged for it.", 14f))
        val rateFields = LinkedHashMap<String, EditText>()
        for (item in settings.standardItems) {
            val rowv = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            rowv.addView(label(item, 15f), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            val priceField = EditText(this).apply {
                hint = "$"; textSize = 16f; isSingleLine = true
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                setText(settings.flatRate(item))
            }
            rowv.addView(priceField, LinearLayout.LayoutParams(dp(120), LinearLayout.LayoutParams.WRAP_CONTENT))
            rateFields[item] = priceField
            col.addView(rowv, lp(top = 6))
        }

        header("Google Sheet")
        val url = field("Sheet link (Web app URL)", InputType.TYPE_TEXT_VARIATION_URI, settings.sheetUrl)
        val status = label("", 14f)
        val r = hrow()
        r.addView(button("Paste link", filled = false) {
            val clip = getSystemService(ClipboardManager::class.java).primaryClip
            val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
            if (text.startsWith("https://")) url.setText(text) else toast("Copy the Web app link first")
        }, LinearLayout.LayoutParams(0, dp(52), 1f))
        r.addView(button("Test it", filled = false) {
            settings.sheetUrl = url.text.toString()
            status.text = "Testing…"
            io.execute {
                val msg = runCatching {
                    val reply = Net.get(settings.sheetUrl)
                    val o = org.json.JSONObject(reply.text())
                    if (o.optBoolean("ok")) "✓ Connected to \"${o.optString("sheet")}\"" else "The sheet said: ${o.optString("error")}"
                }.getOrElse { e ->
                    if (e is org.json.JSONException) "✗ That link didn't answer like the script. Deploy as Web app with \"Who has access: Anyone\"."
                    else "✗ ${e.message}"
                }
                main.post {
                    status.text = msg
                    if (msg.startsWith("✓")) Sync.schedule(this)
                }
            }
        }, LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginStart = dp(6) })
        col.addView(status)
        val scriptState = label("", 14f)
        col.addView(scriptState, lp(top = 6))
        val bundledVersion = runCatching { SheetScript.versionOf(SheetScript.bundled(this)) }.getOrDefault(0)
        if (settings.sheetUrl.isNotBlank()) {
            scriptState.text = "Checking the sheet script…"
            io.execute {
                val t = runCatching { SheetScript.status(settings.sheetUrl).text(bundledVersion) }.getOrElse { "Sheet script: couldn't check (${it.message})" }
                main.post { scriptState.text = t }
            }
        }
        col.addView(button("⬆ Update the sheet script from the phone", filled = false) {
            if (settings.sheetUrl.isBlank()) { toast("Paste the sheet link first"); return@button }
            Problems.step("Settings: update the sheet script")
            scriptState.text = "Sending the new script…"
            io.execute {
                val r = runCatching { SheetScript.update(this) }
                main.post {
                    r.onSuccess { scriptState.text = "✓ Sheet script updated to version ${it.version}." }
                    r.onFailure {
                        scriptState.text = "✗ ${it.message}"
                        Problems.show(this, "Couldn't update the sheet script", "Settings › Update the sheet script", it)
                    }
                }
            }
        }, lp(top = 6))
        col.addView(label(SETUP_STEPS, 14f), lp(top = 6))
        col.addView(button("Copy the sheet script", filled = false) {
            val script = assets.open("sheet-script.gs").bufferedReader().readText()
            getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Sheet script", script))
            toast("Script copied")
        }, lp(top = 6))

        header("Old customers")
        val oldCount = label("${store.customers().size} customers imported from your old tracker", 14f)
        col.addView(oldCount)
        col.addView(button("Import from a file (.xlsx or .csv)", filled = false) {
            onFilePicked = { uri ->
                oldCount.text = "Importing…"
                io.execute {
                    val r = runCatching {
                        val name = contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                            ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: "file"
                        val (list, read) = contentResolver.openInputStream(uri)!!.use { Xlsx.customersFromFile(it, name) }
                        if (list.isEmpty()) error("No customer names found in $name. Read: ${read.ifEmpty { "no tabs" }}. " +
                            "Each tab needs a Name or Customer heading in its first 10 rows.")
                        "✓ ${store.setCustomers(list)} customers (duplicates merged) from ${list.size} rows. Tabs: $read"
                    }
                    main.post {
                        oldCount.text = r.getOrElse { "✗ ${it.message}" }
                        if (r.isSuccess) io.execute { runCatching { CaptureActivity.locatePastJobs(this, 40) } }
                    }
                }
            }
            @Suppress("DEPRECATION")
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf(
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "text/csv",
                    "text/comma-separated-values", "application/vnd.ms-excel", "application/octet-stream")), REQ_FILE)
        }, lp(top = 4))
        col.addView(label("Pick your old tracker (.xlsx) from Downloads, Drive or wherever it's saved. Every tab is read " +
            "(2023, 2024…) and the same customer across tabs is merged into one. Importing again replaces the list.", 13f))
        val oldUrl = field("Or: old tracker link (Google Sheet)", InputType.TYPE_TEXT_VARIATION_URI, settings.oldSheetUrl)
        col.addView(button("Paste old tracker link", filled = false) {
            val clip = getSystemService(ClipboardManager::class.java).primaryClip
            val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
            if (text.contains("docs.google.com/spreadsheets")) oldUrl.setText(text) else toast("Copy the old sheet's link first")
        }, lp(top = 4))
        col.addView(button("Import old customers from the sheet", filled = false) {
            settings.sheetUrl = url.text.toString()
            settings.oldSheetUrl = oldUrl.text.toString()
            oldCount.text = "Importing… (a big tracker can take a minute)"
            io.execute {
                val (n, err) = Sync.importCustomers(this)
                main.post {
                    oldCount.text = err?.let { "✗ $it" } ?: "✓ $n customers (duplicates merged). ${Sync.lastImport}"
                    if (err == null) io.execute { runCatching { CaptureActivity.locatePastJobs(this, 40) } }
                }
            }
        }, lp(top = 4))
        col.addView(label("If it's a Google Sheet instead, paste the link to your old tracker (open it, Share › Copy link, or copy it from the address bar). " +
            "Every tab (2023, 2024…) is read and the same customer across tabs is merged into one. " +
            "Import again any time; it replaces the list.", 13f))

        header("Parts prices")
        col.addView(label("Sales tax %", 13f))
        val tax = field("Sales tax % (McHenry County: 7.0)", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL,
            settings.taxRate.ifEmpty { Parts.DEFAULT_TAX })
        col.addView(label("McHenry County: Illinois 6.25% + RTA 0.75% = 7.0%. If a store's receipt shows more (some towns add a local tax), put that here.", 13f))
        col.addView(label("Your Home Depot: " + settings.homeDepotStore.ifBlank { "not set (Claude assumes Crystal Lake)" } +
            ". Prices and stock are read for this store; Claude looks for products in stock there first.", 13f), lp(top = 4))
        col.addView(button(if (settings.homeDepotStore.isBlank()) "Set my Home Depot store" else "Change my Home Depot store", filled = false) {
            startActivity(Intent(this, PriceActivity::class.java).putExtra(PriceActivity.EXTRA_MODE, PriceActivity.MODE_BROWSE)
                .putExtra(PriceActivity.EXTRA_URL, "https://www.homedepot.com/"))
        }, lp(top = 4))
        val linked = label("${Parts.linkedCount(this)} products linked.", 14f)
        col.addView(linked)
        col.addView(button("Forget all product links", filled = false) {
            confirm("Forget every product you've picked? You'll pick each one again next time you price it.", "Forget") {
                Parts.forgetAll(this); linked.text = "0 products linked."
            }
        }, lp(top = 4))

        header("Claude (for Find a new part)")
        col.addView(label("With a Claude API key, \"cheapest Kohler toilet at Home Depot\" is searched for you and the product's page " +
            "opens; the app then reads today's price from it. Without one, the store's search opens and you pick.", 13f))
        val claudeKey = field("Claude API key (sk-ant-…)", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, settings.claudeKey)
        val kr = hrow()
        kr.addView(button("Paste key", filled = false) {
            val clip = getSystemService(ClipboardManager::class.java).primaryClip
            val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
            if (text.startsWith("sk-ant-")) { claudeKey.setText(text); settings.claudeKey = text; toast("Key saved") }
            else toast("Copy the key first (it starts with sk-ant-)")
        }, LinearLayout.LayoutParams(0, dp(52), 1f))
        kr.addView(button("Get a key", filled = false) {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://platform.claude.com/settings/keys")))
        }, LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginStart = dp(6) })
        var claudeModel = settings.claudeModel
        lateinit var modelButtons: List<Button>
        modelButtons = segmented(listOf("Haiku (~3¢)", "Sonnet (~9¢)"), {
            if (claudeModel == PartFinder.SONNET) "Sonnet (~9¢)" else "Haiku (~3¢)"
        }) { o ->
            claudeModel = if (o.startsWith("Sonnet")) PartFinder.SONNET else PartFinder.HAIKU
            settings.claudeModel = claudeModel
            for (b in modelButtons) style(b, b.tag == o)
        }
        col.addView(label("Cost per search, paid from your Claude credits at platform.claude.com (Billing: $5 minimum). " +
            "Haiku is plenty for finding the cheapest of something; Sonnet is better at picking the exact right model. " +
            "Tip: set a monthly spend limit there (Limits) so it can never run away.", 13f))
        val claudeReport = getSharedPreferences("claude", MODE_PRIVATE).getString("last", "").orEmpty()
        if (claudeReport.isNotBlank()) {
            col.addView(label("Last Claude search:", 14f, bold = true), lp(top = 8))
            col.addView(label(claudeReport.take(3000), 12f).apply { setTextIsSelectable(true) })
            col.addView(button("Copy this report", filled = false) {
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Claude search report", claudeReport))
                toast("Copied. You can paste it to Claude.")
            }, lp(top = 4))
        }

        header("Visits (Upcoming jobs and your calendar)")
        col.addView(label("Google Calendar to put visits in", 13f))
        val calName = field("Calendar name", InputType.TYPE_TEXT_FLAG_CAP_WORDS, settings.calendarName)
        val calStatus = label("", 13f)
        col.addView(calStatus)
        fun checkCal() {
            if (!JobCalendar.allowed(this)) { calStatus.text = "Calendar access is off: tap Pick calendar to allow it."; return }
            val found = JobCalendar.find(this, calName.text.toString())
            calStatus.text = if (found != null) "✓ Found \"${found.name}\" (${found.account})"
            else "✗ No calendar called \"${calName.text.toString().trim()}\" on this phone. Tap Pick calendar."
        }
        checkCal()
        calName.addTextChangedListener(watcher { checkCal() })
        col.addView(button("Pick calendar", filled = false) {
            fun pick() {
                val cals = JobCalendar.calendars(this)
                if (cals.isEmpty()) { toast("No calendars you can add to. Is your Google account synced on this phone?"); return }
                AlertDialog.Builder(this).setTitle("Put visits in")
                    .setItems(cals.map { "${it.name}  (${it.account})" }.toTypedArray()) { _, i ->
                        calName.setText(cals[i].name); settings.calendarName = cals[i].name; checkCal()
                    }.setNegativeButton("Cancel", null).show()
            }
            if (JobCalendar.allowed(this)) pick() else {
                afterPermissions = { if (JobCalendar.allowed(this)) pick() else checkCal() }
                requestPermissions(JobCalendar.PERMISSIONS, REQ_PERMS)
            }
        }, lp(top = 4))
        col.addView(label("Visit length (minutes)", 13f), lp(top = 6))
        val visitLen = field("Minutes", InputType.TYPE_CLASS_NUMBER, settings.visitMinutes.toString())
        col.addView(label("Each visit's event has the address, the work, the quote/invoice number and the phone, with a reminder an hour before. " +
            "It's updated when you change the job.", 13f))

        header("Knowing who texted an address")
        val perms = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(perms)
        fun drawPerms() {
            perms.removeAllViews()
            fun ok(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
            fun rowFor(title: String, on: Boolean, fix: () -> Unit) {
                val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                r.addView(label((if (on) "✓ " else "✗ ") + title, 15f), LinearLayout.LayoutParams(0, -2, 1f))
                if (!on) r.addView(button("Turn on", filled = true) { fix() }, LinearLayout.LayoutParams(-2, dp(44)))
                perms.addView(r, lp(top = 4))
            }
            rowFor("Text notifications (needed for chat texts)", MessageLog.enabled(this)) {
                val i = if (Build.VERSION.SDK_INT >= 30) Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                    .putExtra(android.provider.Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                        android.content.ComponentName(this, MessageWatcher::class.java).flattenToString())
                else Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                runCatching { startActivity(i) }.onFailure { startActivity(Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
            }
            rowFor("Read texts", ok(Manifest.permission.READ_SMS)) { askOrOpen(Manifest.permission.READ_SMS) { drawPerms() } }
            rowFor("Contacts (for names)", ok(Manifest.permission.READ_CONTACTS)) { askOrOpen(Manifest.permission.READ_CONTACTS) { drawPerms() } }
            rowFor("Location (for miles)", ok(Manifest.permission.ACCESS_FINE_LOCATION)) { askOrOpen(Manifest.permission.ACCESS_FINE_LOCATION) { drawPerms() } }
        }
        drawPerms()
        refreshPerms = { drawPerms() }
        col.addView(label("If Android says \"Restricted setting\" (it does for apps not from the Play Store): open " +
            "Settings › Apps › Sippel Plumbing, tap ⋮ at the top right, choose \"Allow restricted settings\", then come back and tap Turn on again.", 13f), lp(top = 4))
        col.addView(button("Open this app's Android settings", filled = false) {
            startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }, lp(top = 4))
        col.addView(label("Text notifications only start working for texts that arrive after you turn it on.", 13f))
        val report = CaptureActivity.lastReport(this)
        if (report.isNotBlank()) {
            col.addView(label("Last address tap:", 14f, bold = true), lp(top = 8))
            col.addView(label(report, 13f).apply { setTextIsSelectable(true) })
            col.addView(button("Copy this report", filled = false) {
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Report", report))
                toast("Copied. You can paste it to Claude.")
            }, lp(top = 4))
        }

        header("Problem reports")
        col.addView(label("When something goes wrong, the app writes down where, what and the likely why. " +
            "Copy one and paste it to Claude to get it fixed.", 13f))
        val problems = Problems.all(this)
        if (problems.isEmpty()) col.addView(label("No problems recorded.", 14f))
        problems.forEachIndexed { i, r ->
            val head = r.lineSequence().firstOrNull { it.startsWith("WHERE") }.orEmpty().removePrefix("WHERE: ")
            val whenLine = r.lineSequence().firstOrNull { it.startsWith("when:") }.orEmpty().removePrefix("when: ").take(19)
            col.addView(button("📋 Copy: $whenLine · $head", filled = false) { Problems.copy(this, r) }, lp(top = if (i == 0) 4 else 2))
        }
        if (problems.isNotEmpty()) col.addView(button("Clear problem reports", filled = false) {
            Problems.clear(this); leaving?.invoke(); leaving = null; settingsScreen()
        }, lp(top = 6))

        header("Home (trips end when you get here)")
        val home = label("${"%.5f".format(settings.homeLat)}, ${"%.5f".format(settings.homeLon)}" +
            if (settings.homeLat == Settings.HOME_LAT) " (890 Broadway Ave)" else "", 14f)
        col.addView(home)
        col.addView(button("Set home to where I am now", filled = false) {
            val note = label("", 13f)
            useLocation(note, lookUp = false) { _ -> }
            pendingHome = { loc ->
                settings.homeLat = loc.latitude; settings.homeLon = loc.longitude
                home.text = "${"%.5f".format(loc.latitude)}, ${"%.5f".format(loc.longitude)}"
                toast("Home set")
            }
        }, lp(top = 4))
        col.addView(label("Tip: to get the app when you tap an address in a text, Android asks which app to open it " +
            "with the first time. Pick \"Sippel Plumbing\" and \"Always\". If it goes straight to Maps, open " +
            "Settings › Apps › Maps › Open by default and clear the defaults.", 13f), lp(top = 16))

        header("Reviews")
        col.addView(label("Your Google review link goes in every \"Ask for a review\" text. {name} and {link} are filled in automatically.", 14f))
        val reviewLink = field("Google review link", InputType.TYPE_TEXT_VARIATION_URI, settings.reviewLink)
        col.addView(button("Paste review link", filled = false) {
            val clip = getSystemService(ClipboardManager::class.java).primaryClip
            val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()?.trim().orEmpty()
            if (text.startsWith("http")) reviewLink.setText(text) else toast("Copy your Google review link first")
        }, lp(top = 4))
        val reviewMsg = field("Message", InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE, settings.reviewMessage)
            .apply { gravity = Gravity.TOP or Gravity.START }

        header("\"On my way\" text")
        col.addView(label("Sent from a customer's page after you pick an ETA. {name} = first name, {eta} = the time you pick.", 14f))
        val onMyWayMsg = field("Message", InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE, settings.onMyWayMessage)
            .apply { gravity = Gravity.TOP or Gravity.START }

        col.addView(label("Sippel Plumbing ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · checks for updates automatically.", 13f)
            .apply { alpha = 0.7f }, lp(top = 20))

        leaving = {
            settings.reviewLink = reviewLink.text.toString()
            settings.reviewMessage = reviewMsg.text.toString().trim().ifEmpty { Settings.DEFAULT_REVIEW_MSG }
            settings.onMyWayMessage = onMyWayMsg.text.toString().trim().ifEmpty { Settings.DEFAULT_ON_MY_WAY }
            rateFields.forEach { (item, f) -> settings.setFlatRate(item, f.text.toString()) }
            settings.payableTo = payable.text.toString().trim().ifEmpty { settings.payableTo }
            settings.payableAddress = address.text.toString().trim().ifEmpty { settings.payableAddress }
            settings.sheetUrl = url.text.toString()
            settings.oldSheetUrl = oldUrl.text.toString()
            Parts.taxRate(tax.text.toString())?.let { settings.taxRate = it.toString() }
            settings.calendarName = calName.text.toString()
            settings.claudeKey = claudeKey.text.toString()
            visitLen.text.toString().toIntOrNull()?.let { settings.visitMinutes = it }
            settings.standardItems = items.text.toString().lines().map { it.trim() }.filter { it.isNotEmpty() }
                .ifEmpty { Settings.STANDARD_ITEMS }
            Sync.schedule(this)
        }
    }

    private var pendingHome: ((Location) -> Unit)? = null
    private var refreshPerms: (() -> Unit)? = null

    /** Asks for a permission; if Android won't ask any more, opens the app's settings page. */
    private fun askOrOpen(permission: String, then: () -> Unit) {
        if (!shouldShowRequestPermissionRationale(permission) && getSharedPreferences("asked", MODE_PRIVATE).getBoolean(permission, false)) {
            startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            return
        }
        getSharedPreferences("asked", MODE_PRIVATE).edit().putBoolean(permission, true).apply()
        afterPermissions = then
        requestPermissions(arrayOf(permission), REQ_PERMS)
    }

    // ---- Location ----

    private fun withTrackingPermission(then: () -> Unit) {
        val wanted = buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (wanted.isEmpty()) { then(); return }
        afterPermissions = {
            if (TripService.canTrack(this)) then() else toast("The app needs location permission to count miles.")
        }
        requestPermissions(wanted.toTypedArray(), REQ_PERMS)
    }

    private var onFilePicked: ((Uri) -> Unit)? = null

    @Deprecated("File picker result")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_PRICE && resultCode == RESULT_OK && data != null) { onPriced(data); return }
        if (requestCode == REQ_CAMERA) { onReceiptPhoto(resultCode == RESULT_OK); return }
        if (requestCode == REQ_JOB_CAMERA || requestCode == REQ_JOB_PICK) { onJobPhotos(requestCode, resultCode == RESULT_OK, data); return }
        val uri = data?.data ?: return
        if (requestCode == REQ_FILE && resultCode == RESULT_OK) onFilePicked?.invoke(uri)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        val f = afterPermissions
        afterPermissions = null
        f?.invoke()
    }

    /** Gets a location fix; looks up the address there (needs internet) unless [lookUp] is false. */
    private fun useLocation(status: TextView, lookUp: Boolean = true, got: (Geo.Address) -> Unit) {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            afterPermissions = { if (TripService.canTrack(this)) useLocation(status, lookUp, got) }
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), REQ_PERMS)
            return
        }
        fun say(s: String) { status.text = s; status.visibility = View.VISIBLE }
        say("Finding where you are…")
        val lm = getSystemService(LocationManager::class.java)
        var done = false
        val onFix = { loc: Location? ->
            if (!done) {
                done = true
                val fix = loc ?: runCatching {
                    listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
                        .mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time }
                }.getOrNull()
                if (fix == null) say("Couldn't get a location fix. Try again by a window.")
                else {
                    pendingHome?.let { it(fix); pendingHome = null }
                    if (!lookUp) status.visibility = View.GONE
                    else {
                        say("Looking up the address…")
                        io.execute {
                            val a = runCatching { Geo.parseAddress(Net.get(Geo.reverseUrl(fix.latitude, fix.longitude)).text()) }
                            main.post {
                                val addr = a.getOrNull()
                                if (addr != null) { got(addr); say("Address filled in. Check it.") }
                                else say("Couldn't look up the address (needs internet). Type it in.")
                            }
                        }
                    }
                }
            }
        }
        val provider = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .firstOrNull { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }
        if (provider == null) { say("Location is off on the phone."); return }
        try {
            if (Build.VERSION.SDK_INT >= 30) lm.getCurrentLocation(provider, CancellationSignal(), mainExecutor, Consumer { onFix(it) })
            else @Suppress("DEPRECATION") lm.requestSingleUpdate(provider, { onFix(it) }, Looper.getMainLooper())
        } catch (e: SecurityException) { onFix(null) }
        main.postDelayed({ onFix(null) }, 20_000)
    }

    // ---- Small view helpers ----

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun lp(top: Int = 0) = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(top) }

    private fun header(title: String) {
        col.addView(TextView(this).apply {
            text = title
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(brand)
            setPadding(dp(4), dp(18), 0, dp(2))
        })
    }

    /**
     * A dropdown's items, drawn by the app: the picked one shows in full (bold, as tall as it needs) in the closed
     * box, in the theme's text color, so it can't be cut off or vanish on the phone's own spinner style.
     */
    private fun pickAdapter(items: List<String>) = object : android.widget.ArrayAdapter<String>(this, 0, items) {
        private fun row(pos: Int, closed: Boolean) = TextView(context).apply {
            text = getItem(pos)
            textSize = if (closed) 17f else 16f
            if (closed) setTypeface(typeface, Typeface.BOLD)
            minHeight = dp(48)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        override fun getView(pos: Int, convertView: View?, parent: android.view.ViewGroup) = row(pos, true)
        override fun getDropDownView(pos: Int, convertView: View?, parent: android.view.ViewGroup) = row(pos, false)
    }

    private fun label(s: String, size: Float, bold: Boolean = false) = TextView(this).apply {
        text = s
        textSize = size
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setPadding(dp(4), dp(2), dp(4), dp(2))
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(10), dp(12), dp(10))
        background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(soft) }
    }

    private fun hrow(): LinearLayout = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }.also { col.addView(it, lp(top = 4)) }

    private fun field(hint: String, type: Int, value: String, parent: ViewGroup = col, weight: Float = 0f): EditText {
        val e = EditText(this).apply {
            this.hint = hint
            inputType = if (type and InputType.TYPE_MASK_CLASS == 0) InputType.TYPE_CLASS_TEXT or type else type
            textSize = 17f
            setText(value)
        }
        parent.addView(e, if (weight > 0) LinearLayout.LayoutParams(0, -2, weight) else LinearLayout.LayoutParams(-1, -2))
        return e
    }

    private fun button(text: String, filled: Boolean, color: Int = brand, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        isAllCaps = false
        textSize = 16f
        if (filled) {
            background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(color) }
            setTextColor(Color.WHITE)
        }
        setOnClickListener { onClick() }
    }

    private fun segmented(options: List<String>, chosen: () -> String, pick: (String) -> Unit): List<Button> {
        val row = hrow()
        return options.map { o ->
            Button(this).apply {
                text = o
                tag = o
                isAllCaps = false
                textSize = 16f
                setOnClickListener { pick(o) }
                style(this, o == chosen())
                row.addView(this, LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginEnd = dp(4) })
            }
        }
    }

    private fun style(b: Button, on: Boolean) {
        b.background = GradientDrawable().apply { cornerRadius = dp(12).toFloat(); setColor(if (on) brand else soft) }
        b.setTextColor(if (on) Color.WHITE else brand)
    }

    private fun watcher(f: () -> Unit) = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun afterTextChanged(s: Editable?) = f()
    }

    private fun confirm(message: String, yes: String, then: () -> Unit) {
        AlertDialog.Builder(this).setMessage(message).setPositiveButton(yes) { _, _ -> then() }
            .setNegativeButton("Cancel", null).show()
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    companion object {
        /** Visits from [today] on (soonest first), then quotes: those with a past visit, then unscheduled, newest first. */
        fun upcomingJobs(jobs: List<Job>, today: Long): List<Job> {
            val quote = { j: Job -> j.invoice.kind == Invoice.KINDS[0] }
            // Only quotes: once it's an invoice it moves down to Jobs, even with its visit still ahead.
            val visits = jobs.filter { quote(it) && it.visitAt >= today }.sortedBy { it.visitAt }
            val quotes = jobs.filter { quote(it) && it.visitAt < today }.sortedByDescending { maxOf(it.visitAt, it.created) }
            return visits + quotes
        }

        const val EXTRA_JOB = "job"
        /** With EXTRA_JOB: ask for the visit's day and time right away (a quote started from a text). */
        const val EXTRA_SCHEDULE = "schedule"
        private const val REQ_PERMS = 1
        private const val REQ_FILE = 3
        private const val REQ_PRICE = 4
        private const val REQ_CAMERA = 5
        private const val REQ_JOB_CAMERA = 6
        private const val REQ_JOB_PICK = 7

        const val SETUP_STEPS = "One-time setup, easiest on a computer:\n" +
            "1. Go to sheets.new and name the sheet (e.g. Sippel Plumbing).\n" +
            "2. Extensions › Apps Script. Delete what's there and paste the script " +
            "(Copy the sheet script below, or sheet-script.gs in the project). Save.\n" +
            "3. Deploy › New deployment › type: Web app. Execute as: Me. Who has access: Anyone. Deploy, " +
            "then allow access (Advanced › Go to project).\n" +
            "4. Copy the Web app link, get it to this phone (text or email it to yourself), tap Paste link, then Test it.\n" +
            "The tabs (Invoices, Trips, Gas & Receipts, Car repairs, Expenses) are made by themselves.\n" +
            "Updates after that come from the phone (⬆ Update the sheet script, or by themselves after an app update).\n" +
            "If the sheet has a script from before v2.38, update it on a computer one last time: paste the new script and Save, " +
            "then Deploy › Manage deployments › ✏ › Version: New version › Deploy, and allow access again (it asks for Gmail and " +
            "Drive). The link stays the same."
    }
}
