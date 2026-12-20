package com.sippel.invoice

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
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
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.function.Consumer

/**
 * One screen: the same form as sippelplumbing.com/invoicing-tool/. "Make PDF" sends it to
 * topdf.php exactly as the web page does (so the Google Sheet still updates), saves the PDF the
 * server returns to Downloads, and offers to send it to the customer.
 */
class MainActivity : Activity() {

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences("invoice", MODE_PRIVATE) }

    private val brand = Color.rgb(0x1D, 0x4E, 0x89)
    private val accent = Color.rgb(0x2E, 0x7D, 0x32)

    private var kind = Invoice.KINDS[1]
    private var payment = Invoice.PAYMENTS[0]
    private lateinit var kindButtons: List<Button>
    private lateinit var payButtons: List<Button>
    private lateinit var name: EditText
    private lateinit var phone: EditText
    private lateinit var street: EditText
    private lateinit var city: EditText
    private lateinit var state: EditText
    private lateinit var zip: EditText
    private lateinit var job: EditText
    private lateinit var itemDesc: List<EditText>
    private lateinit var itemAmt: List<EditText>
    private lateinit var total: EditText
    private lateinit var totalNote: TextView
    private lateinit var expenses: EditText
    private lateinit var mileage: EditText
    private lateinit var locStatus: TextView
    private lateinit var makeButton: Button
    private lateinit var busy: ProgressBar
    private lateinit var result: LinearLayout
    private lateinit var scroll: ScrollView

    private var lastPdf: Uri? = null
    private var lastPdfName: String = ""
    private var locating = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        build()
        load(prefs.getString("draft", null)?.let { runCatching { Invoice.fromJson(JSONObject(it)) }.getOrNull() } ?: Invoice())
        lastPdf = prefs.getString("lastPdf", null)?.let(Uri::parse)
        lastPdfName = prefs.getString("lastPdfName", "") ?: ""
        if (lastPdf != null && savedInstanceState?.getBoolean("showResult") == true) showResult()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("showResult", result.visibility == View.VISIBLE)
    }

    override fun onPause() {
        super.onPause()
        saveDraft()
    }

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }

    // ---- Layout ----

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun build() {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(32))
        }
        scroll = ScrollView(this).apply { addView(col); isFillViewport = true }
        setContentView(scroll)

        col.addView(TextView(this).apply {
            text = "Sippel Invoice"
            textSize = 24f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(brand)
        })

        kindButtons = segmented(col, Invoice.KINDS) { kind = it; refreshSegments() }

        header(col, "Customer")
        name = field(col, "Name", InputType.TYPE_TEXT_FLAG_CAP_WORDS or InputType.TYPE_TEXT_VARIATION_PERSON_NAME)
        phone = field(col, "Phone", InputType.TYPE_CLASS_PHONE)
        val loc = Button(this).apply {
            text = "📍  Use my location (address + mileage)"
            isAllCaps = false
            setOnClickListener { useLocation() }
        }
        col.addView(loc, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        locStatus = TextView(this).apply { textSize = 13f; visibility = View.GONE; setPadding(dp(4), 0, dp(4), dp(4)) }
        col.addView(locStatus)
        street = field(col, "Street", InputType.TYPE_TEXT_FLAG_CAP_WORDS or InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        col.addView(row, LinearLayout.LayoutParams(-1, -2))
        city = field(row, "City", InputType.TYPE_TEXT_FLAG_CAP_WORDS, weight = 2f)
        state = field(row, "State", InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS, weight = 1f)
        zip = field(row, "Zip", InputType.TYPE_CLASS_NUMBER, weight = 1.3f)

        header(col, "Job")
        job = field(col, "Job description", InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_MULTI_LINE).apply {
            minLines = 3
            gravity = Gravity.TOP or Gravity.START
        }

        header(col, "Work and prices")
        val descs = mutableListOf<EditText>()
        val amts = mutableListOf<EditText>()
        repeat(Invoice.ITEMS) { i ->
            val r = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            col.addView(r, LinearLayout.LayoutParams(-1, -2))
            descs += field(r, "Item ${i + 1}", InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, weight = 2.6f)
            amts += field(r, "$", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL, weight = 1f)
        }
        itemDesc = descs
        itemAmt = amts
        amts.forEach { it.addTextChangedListener(watcher { refreshTotal() }) }

        total = field(col, "Total", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        total.addTextChangedListener(watcher { refreshTotal() })
        totalNote = TextView(this).apply { textSize = 13f; setPadding(dp(4), 0, dp(4), 0) }
        col.addView(totalNote)

        header(col, "Payment")
        payButtons = segmented(col, Invoice.PAYMENTS) { payment = it; refreshSegments() }

        header(col, "Other")
        expenses = field(col, "Expenses", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        mileage = field(col, "Mileage (one way, miles)", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)

        makeButton = Button(this).apply {
            textSize = 18f
            isAllCaps = false
            setTextColor(Color.WHITE)
            background = rounded(accent)
            setOnClickListener { make() }
        }
        col.addView(makeButton, LinearLayout.LayoutParams(-1, dp(60)).apply { topMargin = dp(24) })
        busy = ProgressBar(this).apply { visibility = View.GONE; isIndeterminate = true }
        col.addView(busy, LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.CENTER_HORIZONTAL; topMargin = dp(8) })

        result = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(dp(12), dp(12), dp(12), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(12).toFloat()
                setStroke(dp(2), accent)
            }
        }
        col.addView(result, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(16) })

        col.addView(Button(this).apply {
            text = "Clear form"
            isAllCaps = false
            setOnClickListener { confirmClear() }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(32) })
    }

    private fun header(parent: LinearLayout, title: String) {
        parent.addView(TextView(this).apply {
            text = title
            textSize = 15f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(brand)
            setPadding(dp(4), dp(18), 0, dp(2))
        })
    }

    private fun field(parent: LinearLayout, hint: String, type: Int, weight: Float = 0f): EditText {
        val e = EditText(this).apply {
            this.hint = hint
            inputType = if (type and InputType.TYPE_MASK_CLASS == 0) InputType.TYPE_CLASS_TEXT or type else type
            textSize = 17f
        }
        val lp = if (weight > 0) LinearLayout.LayoutParams(0, -2, weight) else LinearLayout.LayoutParams(-1, -2)
        parent.addView(e, lp)
        return e
    }

    private fun segmented(parent: LinearLayout, options: List<String>, pick: (String) -> Unit): List<Button> {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        parent.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        return options.map { o ->
            Button(this).apply {
                text = o
                tag = o
                isAllCaps = false
                textSize = 16f
                setOnClickListener { pick(o) }
                row.addView(this, LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginEnd = dp(4) })
            }
        }
    }

    private fun rounded(color: Int) = GradientDrawable().apply {
        cornerRadius = dp(12).toFloat()
        setColor(color)
    }

    private fun watcher(f: () -> Unit) = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun afterTextChanged(s: Editable?) = f()
    }

    private fun refreshSegments() {
        for ((buttons, chosen) in listOf(kindButtons to kind, payButtons to payment)) {
            for (b in buttons) {
                val on = b.tag == chosen
                b.background = rounded(if (on) brand else Color.argb(0x22, 0x80, 0x80, 0x80))
                b.setTextColor(if (on) Color.WHITE else brand)
            }
        }
        makeButton.text = "Make $kind PDF"
    }

    private fun refreshTotal() {
        val inv = current()
        val sum = Invoice.plain(inv.itemsTotal())
        total.hint = "Total (items add up to $$sum)"
        totalNote.text = if (inv.total.isBlank()) "Total sent: $$sum (sum of the items)"
        else "Total sent: $${inv.totalToSend()} (typed in; items add up to $$sum)"
    }

    // ---- Form state ----

    private fun current() = Invoice(
        kind = kind,
        name = name.text.toString(), phone = phone.text.toString(),
        street = street.text.toString(), city = city.text.toString(),
        state = state.text.toString(), zip = zip.text.toString(),
        job = job.text.toString(), payment = payment,
        items = itemDesc.indices.map { Item(itemDesc[it].text.toString(), itemAmt[it].text.toString()) },
        total = total.text.toString(), expenses = expenses.text.toString(),
        mileage = mileage.text.toString(),
    )

    private fun load(inv: Invoice) {
        kind = inv.kind
        payment = inv.payment
        name.setText(inv.name); phone.setText(inv.phone)
        street.setText(inv.street); city.setText(inv.city)
        state.setText(inv.state); zip.setText(inv.zip)
        job.setText(inv.job)
        inv.items.forEachIndexed { i, it -> itemDesc[i].setText(it.description); itemAmt[i].setText(it.amount) }
        total.setText(inv.total)
        expenses.setText(inv.expenses)
        mileage.setText(inv.mileage)
        refreshSegments()
        refreshTotal()
    }

    private fun saveDraft() {
        prefs.edit().putString("draft", current().toJson().toString()).apply()
    }

    private fun confirmClear() {
        AlertDialog.Builder(this)
            .setMessage("Clear the whole form and start a new one?")
            .setPositiveButton("Clear") { _, _ -> startNew() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun startNew() {
        load(Invoice(kind = kind))
        result.visibility = View.GONE
        locStatus.visibility = View.GONE
        saveDraft()
        scroll.smoothScrollTo(0, 0)
        name.requestFocus()
    }

    // ---- Make the PDF ----

    private fun make() {
        val inv = current()
        val missing = inv.missing()
        if (missing.isNotEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Fill these in first")
                .setMessage(missing.joinToString("\n"))
                .setPositiveButton("OK", null)
                .show()
            return
        }
        saveDraft()
        setBusy(true)
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        io.execute {
            val outcome = runCatching {
                var reply = Server.postForm(Server.TOPDF, inv.formBody())
                if (!reply.isPdf) reply.pdfLink(Server.TOPDF)?.let { reply = Server.get(it, 60_000) }
                if (!reply.isPdf) {
                    val text = reply.text().take(1500).ifBlank { "(empty reply)" }
                    error("The server didn't send back a PDF (HTTP ${reply.code}). It said:\n\n$text")
                }
                val fileName = Server.fileName(inv, date)
                fileName to savePdf(fileName, reply.body)
            }
            main.post {
                setBusy(false)
                outcome.onSuccess { (fileName, uri) ->
                    lastPdf = uri
                    lastPdfName = fileName
                    prefs.edit().putString("lastPdf", uri.toString()).putString("lastPdfName", fileName).apply()
                    showResult()
                }.onFailure { e ->
                    AlertDialog.Builder(this)
                        .setTitle("Couldn't make the PDF")
                        .setMessage(e.message ?: e.toString())
                        .setPositiveButton("OK", null)
                        .show()
                }
            }
        }
    }

    private fun setBusy(on: Boolean) {
        busy.visibility = if (on) View.VISIBLE else View.GONE
        makeButton.isEnabled = !on
        makeButton.alpha = if (on) 0.5f else 1f
        if (on) makeButton.text = "Making PDF…" else refreshSegments()
    }

    /** Saves to the phone's Downloads folder, in "Sippel Invoices". */
    private fun savePdf(fileName: String, bytes: ByteArray): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, fileName)
            put(MediaStore.Downloads.MIME_TYPE, "application/pdf")
            put(MediaStore.Downloads.RELATIVE_PATH, "Download/Sippel Invoices")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
            ?: error("The phone wouldn't let the app save to Downloads.")
        contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
            ?: error("The phone wouldn't let the app write the PDF.")
        values.clear()
        values.put(MediaStore.Downloads.IS_PENDING, 0)
        contentResolver.update(uri, values, null, null)
        return uri
    }

    private fun showResult() {
        val uri = lastPdf ?: return
        result.removeAllViews()
        result.addView(TextView(this).apply {
            text = "✓ Saved to Downloads › Sippel Invoices\n$lastPdfName\nThe Google Sheet was updated by the website."
            textSize = 15f
        })
        fun action(label: String, filled: Boolean, f: () -> Unit) = Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 16f
            if (filled) { background = rounded(brand); setTextColor(Color.WHITE) }
            setOnClickListener { f() }
            result.addView(this, LinearLayout.LayoutParams(-1, dp(54)).apply { topMargin = dp(8) })
        }
        action("Send to customer", true) { send(uri) }
        action("Open PDF", false) { open(uri) }
        action("Start a new one", false) { startNew() }
        result.visibility = View.VISIBLE
        scroll.post { scroll.smoothScrollTo(0, result.bottom) }
    }

    private fun send(uri: Uri) {
        val inv = current()
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Sippel Plumbing ${inv.kind.lowercase()}")
            putExtra(Intent.EXTRA_TEXT, "Hi ${inv.name.trim().substringBefore(' ')}, here is your ${inv.kind.lowercase()} from Sippel Plumbing. Thank you!")
            if (inv.phone.isNotBlank()) putExtra("address", inv.phone.trim())
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(intent, "Send to customer"))
    }

    private fun open(uri: Uri) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/pdf")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (e: ActivityNotFoundException) {
            toast("No PDF viewer on this phone. It's in Downloads › Sippel Invoices.")
        }
    }

    // ---- Location: address and mileage, as the web page does ----

    private fun useLocation() {
        if (locating) return
        val perms = arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (perms.none { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) {
            requestPermissions(perms, REQ_LOCATION)
            return
        }
        locating = true
        status("Finding where you are…")
        val lm = getSystemService(LocationManager::class.java)
        val provider = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .firstOrNull { runCatching { lm.isProviderEnabled(it) }.getOrDefault(false) }
        if (provider == null) {
            locating = false
            status("Location is turned off on the phone. Turn it on and try again.")
            return
        }
        var done = false
        val got = { loc: Location? ->
            if (!done) {
                done = true
                val fallback = loc ?: lastKnown(lm)
                if (fallback == null) {
                    locating = false
                    status("Couldn't get a location fix. Try again outside or by a window.")
                } else lookUp(fallback)
            }
        }
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                lm.getCurrentLocation(provider, CancellationSignal(), mainExecutor, Consumer { got(it) })
            } else {
                @Suppress("DEPRECATION")
                lm.requestSingleUpdate(provider, { got(it) }, Looper.getMainLooper())
            }
        } catch (e: SecurityException) {
            got(null)
        }
        main.postDelayed({ got(null) }, 20_000)
    }

    @Suppress("MissingPermission")
    private fun lastKnown(lm: LocationManager): Location? = runCatching {
        listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            .mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time }
    }.getOrNull()

    private fun lookUp(loc: Location) {
        status("Looking up the address and mileage…")
        io.execute {
            val address = runCatching {
                Geo.parseAddress(String(Server.get(Geo.reverseUrl(loc.latitude, loc.longitude)).body))
            }
            val miles = runCatching {
                Geo.parseMiles(String(Server.get(Geo.routeUrl(loc.latitude, loc.longitude)).body))
            }
            main.post {
                locating = false
                val notes = mutableListOf<String>()
                address.getOrNull()?.let { a ->
                    if (a.street.isNotBlank()) street.setText(a.street)
                    if (a.city.isNotBlank()) city.setText(a.city)
                    if (a.state.isNotBlank()) state.setText(a.state)
                    if (a.zip.isNotBlank()) zip.setText(a.zip)
                    notes += "Address filled in. Check it before sending."
                } ?: notes.add("Couldn't look up the address" + (address.exceptionOrNull()?.message?.let { " ($it)" } ?: "."))
                miles.getOrNull()?.let { m ->
                    mileage.setText(m)
                    notes += "Mileage: $m miles one way to the shop."
                } ?: notes.add("Couldn't work out the mileage" + (miles.exceptionOrNull()?.message?.let { " ($it)" } ?: "."))
                status(notes.joinToString("\n"))
            }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_LOCATION) {
            if (grantResults.any { it == PackageManager.PERMISSION_GRANTED }) useLocation()
            else status("The app needs location permission to fill in the address. You can type it instead.")
        }
    }

    private fun status(s: String) {
        locStatus.text = s
        locStatus.visibility = View.VISIBLE
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()

    companion object {
        private const val REQ_LOCATION = 1
    }
}
