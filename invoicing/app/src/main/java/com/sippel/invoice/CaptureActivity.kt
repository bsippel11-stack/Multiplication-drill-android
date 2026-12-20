package com.sippel.invoice

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.ContactsContract
import android.provider.Telephony
import android.view.Gravity
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors

/**
 * Opens when you tap an address in a text and pick "Sippel Plumbing" (or share/select a text's
 * words to it). Finds who sent the text, makes a job with their name, number and address, starts
 * counting miles and starts Google Maps navigation.
 */
class CaptureActivity : Activity() {

    private val io = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Problems.install(this)
        setContentView(TextView(this).apply {
            text = "Starting the job…"
            textSize = 18f
            gravity = Gravity.CENTER
            setPadding(48, 48, 48, 48)
        })
        val wanted = buildList {
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            add(Manifest.permission.READ_SMS)
            add(Manifest.permission.READ_CONTACTS)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        // Ask once; after that, go ahead with whatever was allowed.
        val prefs = getSharedPreferences("capture", MODE_PRIVATE)
        if (wanted.isNotEmpty() && !prefs.getBoolean("asked", false)) {
            prefs.edit().putBoolean("asked", true).apply()
            requestPermissions(wanted.toTypedArray(), 1)
        } else go()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        go()
    }

    private fun go() {
        val text = when (intent.action) {
            Intent.ACTION_VIEW -> intent.dataString?.let(TextParse::fromGeo)
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_PROCESS_TEXT -> intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
            else -> null
        }.orEmpty().trim()
        if (text.isEmpty()) { finish(); return }
        val fromMap = intent.action == Intent.ACTION_VIEW
        io.execute {
            val lead = capture(this, text, fromMap)
            runOnUiThread { start(lead, text) }
        }
    }

    /** Invoice: you're going there now (navigation and miles). Quote: make the quote and schedule a visit. */
    private fun start(lead: Lead, raw: String) {
        val who = listOf(lead.name, lead.street).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { raw.take(60) }
        Problems.step("shared text: invoice or quote? ($who)")
        AlertDialog.Builder(this)
            .setTitle(who)
            .setMessage("Invoice: start the job and navigate there now.\n\nQuote: make a quote and schedule a visit.")
            .setPositiveButton("🧾 Invoice") { _, _ -> startInvoice(lead, raw) }
            .setNegativeButton("📋 Quote") { _, _ -> startQuote(lead) }
            .setNeutralButton("Cancel") { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun startQuote(lead: Lead) {
        val store = Store.get(this)
        val job = newJob(store, lead).let { j -> j.copy(invoice = j.invoice.copy(kind = Invoice.KINDS[0])).also(store::put) }
        startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_JOB, job.id)
            .putExtra(MainActivity.EXTRA_SCHEDULE, true))
        finish()
    }

    private fun startInvoice(lead: Lead, raw: String) {
        val store = Store.get(this)
        // The same address tapped again within a few minutes: ask before making another invoice.
        val recent = store.jobs().firstOrNull {
            lead.hasAddress() && TextParse.sameStreet(it.invoice.street, lead.street) &&
                System.currentTimeMillis() - it.created < 10 * 60_000L
        }
        if (recent == null) { go(newJob(store, lead), lead, raw); return }
        val who = recent.invoice.name.ifBlank { recent.invoice.street }
        AlertDialog.Builder(this)
            .setTitle("Invoice already started")
            .setMessage("You started invoice #${recent.number} for $who at ${timeOf(recent.created)}. " +
                "Would you like to continue with that invoice or start a new one?")
            .setPositiveButton("Continue existing") { _, _ -> go(fill(store, recent, lead), lead, raw) }
            .setNegativeButton("Start new invoice") { _, _ -> go(newJob(store, lead), lead, raw) }
            .setNeutralButton("Cancel") { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun newJob(store: Store, lead: Lead): Job = Job(invoice = Invoice(
        name = lead.name, phone = lead.phone, street = lead.street,
        city = lead.city, state = lead.state, zip = lead.zip,
    ), lat = lead.lat, lon = lead.lon).let(store::create)

    /** Keeps the existing job, filling in anything it was missing. */
    private fun fill(store: Store, j: Job, lead: Lead): Job {
        val i = j.invoice
        val filled = i.copy(name = i.name.ifBlank { lead.name }, phone = i.phone.ifBlank { lead.phone },
            city = i.city.ifBlank { lead.city }, state = i.state.ifBlank { lead.state }, zip = i.zip.ifBlank { lead.zip })
        val located = if (j.lat == 0.0 && lead.lat != 0.0) j.copy(lat = lead.lat, lon = lead.lon) else j
        return if (filled != i) located.copy(invoice = filled, updated = System.currentTimeMillis()).also(store::put)
        else located.also { if (it != j) store.put(it) }
    }

    /** Starts counting miles for the job and navigation to it. */
    private fun go(job: Job, lead: Lead, raw: String) {
        val destination = lead.address().ifBlank { raw }
        if (!lead.hasAddress() && raw.none { it.isDigit() }) {
            // No address to drive to: just open the job to fill in.
            startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_JOB, job.id))
            finish()
            return
        }
        val who = job.title()
        val tracking = TripService.load(this)?.first?.jobId == job.id
        when {
            tracking -> Toast.makeText(this, "$who: still counting miles", Toast.LENGTH_LONG).show()
            TripService.canTrack(this) -> {
                TripService.start(this, job.id, who, destination)
                Toast.makeText(this, "$who: counting miles until you're home", Toast.LENGTH_LONG).show()
            }
            else -> Toast.makeText(this, "$who saved. Allow location to count miles.", Toast.LENGTH_LONG).show()
        }
        navigate(this, destination)
        finish()
    }

    override fun onDestroy() {
        io.shutdown()
        super.onDestroy()
    }

    companion object {
        /** Google Maps turn-by-turn to the address (any maps app if Google Maps isn't there). */
        fun navigate(c: Context, address: String) {
            val maps = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=" + Uri.encode(address)))
                .setPackage("com.google.android.apps.maps").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                c.startActivity(maps)
            } catch (e: ActivityNotFoundException) {
                c.startActivity(Intent(Intent.ACTION_VIEW,
                    Uri.parse("https://www.google.com/maps/dir/?api=1&destination=" + Uri.encode(address)))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }

        /** What the last address tap found, shown in Settings to help sort out problems. */
        fun lastReport(c: Context): String = c.getSharedPreferences("capture", MODE_PRIVATE).getString("report", "") ?: ""

        /** Where a text came from: who sent it and what it said. */
        private class Found(val where: String, val number: String, val name: String, val body: String)

        /**
         * Works out name, phone and address. For a tapped address, finds the text it came from
         * (texts, picture/long texts, then text notifications) for the sender's number and name,
         * and looks up a missing city, state and zip online.
         */
        fun capture(c: Context, text: String, fromMap: Boolean): Lead {
            val log = mutableListOf("Got: \"${text.take(200)}\"")
            val fromText = TextParse.parse(text)
            var lead = if (fromText.hasAddress()) fromText else fromText.copy(street = if (fromMap) text else "")
            log += "Address read as: ${lead.address().ifBlank { "(none)" }}"

            val found = findSms(c, lead.street, text, fromMap, log)
                ?: findMms(c, lead.street, text, fromMap, log)
                ?: findNotification(c, lead.street, text, fromMap, log)
            if (found != null) {
                log += "Matched a text (${found.where}) from ${found.name.ifBlank { found.number }}"
                val inBody = TextParse.parse(found.body)
                val same = inBody.hasAddress() && TextParse.sameStreet(inBody.street, lead.street)
                val number = found.number.takeIf { n -> n.count { it.isDigit() } >= 10 }?.let(TextParse::formatPhone)
                val contact = number?.let { contactName(c, it) }
                val senderName = found.name.takeIf { n -> n.isNotBlank() && n.count { it.isDigit() } < 7 }
                lead = lead.copy(
                    name = lead.name.ifBlank { contact ?: senderName ?: inBody.name },
                    phone = lead.phone.ifBlank { number ?: inBody.phone },
                    city = lead.city.ifBlank { if (same) inBody.city else "" },
                    state = lead.state.ifBlank { if (same) inBody.state else "" },
                    zip = lead.zip.ifBlank { if (same) inBody.zip else "" },
                )
            } else log += "No matching text found."

            if (lead.hasAddress() && (lead.name.isBlank() || lead.phone.isBlank())) {
                lead = fromPastJobs(c, lead, log)
            }
            if (lead.hasAddress() && (lead.name.isBlank() || lead.phone.isBlank())) {
                lead = fromContacts(c, lead, log)
            }

            // Only when something's missing, so navigation isn't held up; map positions for
            // other jobs are found later in the background.
            if (lead.hasAddress() && (lead.city.isBlank() || lead.zip.isBlank())) {
                val filled = lookUpCity(c, lead, log)
                if (filled != null) lead = filled
            }
            log += "Job: ${lead.name.ifBlank { "(no name)" }} · ${lead.phone.ifBlank { "(no phone)" }} · ${lead.address()}"
            c.getSharedPreferences("capture", MODE_PRIVATE).edit()
                .putString("report", "${dateOf(System.currentTimeMillis())} ${timeOf(System.currentTimeMillis())}\n" + log.joinToString("\n"))
                .apply()
            return lead
        }

        private fun matches(body: String, street: String, raw: String, fromMap: Boolean): Boolean =
            if (fromMap || TextParse.searchKey(street) != null) TextParse.mentions(body, street)
            else body.contains(raw.take(60).trim())

        private fun findSms(c: Context, street: String, raw: String, fromMap: Boolean, log: MutableList<String>): Found? {
            if (c.checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) {
                log += "Texts: not allowed (permission off)"; return null
            }
            return runCatching {
                c.contentResolver.query(Telephony.Sms.Inbox.CONTENT_URI,
                    arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY), null, null, Telephony.Sms.DEFAULT_SORT_ORDER,
                )?.use { cur ->
                    var n = 0
                    var hit: Found? = null
                    while (hit == null && cur.moveToNext() && n < 500) {
                        n++
                        val body = cur.getString(1) ?: continue
                        if (matches(body, street, raw, fromMap)) hit = Found("text", cur.getString(0) ?: "", "", body)
                    }
                    log += "Texts: looked at $n"
                    hit
                }
            }.onFailure { log += "Texts: couldn't read (${it.message})" }.getOrNull()
        }

        /** Long texts, group texts and texts with pictures are stored as MMS. */
        private fun findMms(c: Context, street: String, raw: String, fromMap: Boolean, log: MutableList<String>): Found? {
            if (c.checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) return null
            return runCatching {
                val cr = c.contentResolver
                var n = 0
                var hit: Found? = null
                cr.query(Uri.parse("content://mms"), arrayOf("_id"), "msg_box=1", null, "date DESC")?.use { cur ->
                    while (hit == null && cur.moveToNext() && n < 200) {
                        n++
                        val id = cur.getLong(0)
                        val body = cr.query(Uri.parse("content://mms/part"), arrayOf("text"), "mid=? AND ct='text/plain'",
                            arrayOf(id.toString()), null)?.use { p ->
                            buildString { while (p.moveToNext()) append(p.getString(0) ?: "").append('\n') }
                        }.orEmpty()
                        if (body.isNotBlank() && matches(body, street, raw, fromMap)) {
                            val from = cr.query(Uri.parse("content://mms/$id/addr"), arrayOf("address"), "type=137", null, null)
                                ?.use { a -> if (a.moveToFirst()) a.getString(0) else null }.orEmpty()
                            hit = Found("picture/long text", from, "", body)
                        }
                    }
                }
                log += "Picture/long texts: looked at $n"
                hit
            }.onFailure { log += "Picture/long texts: couldn't read (${it.message})" }.getOrNull()
        }

        /** Chat (RCS) texts are only readable from their notifications. */
        private fun findNotification(c: Context, street: String, raw: String, fromMap: Boolean, log: MutableList<String>): Found? {
            val all = MessageLog.get(c).all()
            log += "Text notifications: ${if (MessageLog.enabled(c)) "on" else "OFF (turn on in Settings)"}, ${all.size} saved"
            val m = all.firstOrNull { matches(it.text, street, raw, fromMap) } ?: return null
            var number = ""
            if (m.uri.startsWith("tel:")) number = Uri.decode(m.uri.removePrefix("tel:"))
            else if (m.uri.startsWith("content:")) number = contactNumber(c, Uri.parse(m.uri)).orEmpty()
            if (number.isEmpty() && m.sender.count { it.isDigit() } >= 10) number = m.sender
            if (number.isEmpty()) number = contactNumberByName(c, m.sender).orEmpty()
            return Found("notification", number, m.sender, m.text)
        }

        /** A customer you've done a job for at this address before. */
        private fun fromPastJobs(c: Context, lead: Lead, log: MutableList<String>): Lead {
            val store = Store.get(c)
            val past = store.jobs().filter { TextParse.sameStreet(it.invoice.street, lead.street) }
                .firstOrNull { it.invoice.name.isNotBlank() || it.invoice.phone.isNotBlank() }?.invoice
                ?: store.customers().firstOrNull { TextParse.sameStreet(it.street, lead.street) }?.invoice()
                ?: return lead
            log += "Past job here: ${past.name} ${past.phone}"
            return lead.copy(name = lead.name.ifBlank { past.name }, phone = lead.phone.ifBlank { past.phone },
                city = lead.city.ifBlank { past.city }, state = lead.state.ifBlank { past.state }, zip = lead.zip.ifBlank { past.zip })
        }

        /** A contact saved with this address. */
        private fun fromContacts(c: Context, lead: Lead, log: MutableList<String>): Lead {
            if (c.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
                log += "Contacts: not allowed"; return lead
            }
            val key = TextParse.searchKey(lead.street) ?: return lead
            return runCatching {
                val postal = ContactsContract.CommonDataKinds.StructuredPostal.CONTENT_URI
                c.contentResolver.query(postal, arrayOf(
                    ContactsContract.CommonDataKinds.StructuredPostal.CONTACT_ID,
                    ContactsContract.CommonDataKinds.StructuredPostal.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.StructuredPostal.FORMATTED_ADDRESS,
                    ContactsContract.CommonDataKinds.StructuredPostal.CITY,
                    ContactsContract.CommonDataKinds.StructuredPostal.REGION,
                    ContactsContract.CommonDataKinds.StructuredPostal.POSTCODE),
                    "${ContactsContract.CommonDataKinds.StructuredPostal.FORMATTED_ADDRESS} LIKE ?", arrayOf("%${key.first}%"), null,
                )?.use { cur ->
                    while (cur.moveToNext()) {
                        val address = cur.getString(2) ?: continue
                        if (!TextParse.mentions(address, lead.street)) continue
                        val id = cur.getLong(0)
                        val number = c.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                            arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
                            "${ContactsContract.CommonDataKinds.Phone.CONTACT_ID}=?", arrayOf(id.toString()), null,
                        )?.use { if (it.moveToFirst()) it.getString(0) else null }
                        log += "Contact with this address: ${cur.getString(1)}"
                        return@runCatching lead.copy(
                            name = lead.name.ifBlank { cur.getString(1).orEmpty() },
                            phone = lead.phone.ifBlank { number?.let(TextParse::formatPhone).orEmpty() },
                            city = lead.city.ifBlank { cur.getString(3).orEmpty() },
                            state = lead.state.ifBlank { cur.getString(4).orEmpty() },
                            zip = lead.zip.ifBlank { cur.getString(5).orEmpty() },
                        )
                    }
                    log += "Contacts: no one saved with this address"
                    lead
                } ?: lead
            }.getOrElse { log += "Contacts: couldn't read (${it.message})"; lead }
        }

        /** City, state and zip for a street, from Geoapify (needs internet), nearest to where you are. */
        private fun lookUpCity(c: Context, lead: Lead, log: MutableList<String>): Lead? {
            val here = runCatching {
                if (c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) null
                else c.getSystemService(android.location.LocationManager::class.java).let { lm ->
                    listOf(android.location.LocationManager.GPS_PROVIDER, android.location.LocationManager.NETWORK_PROVIDER)
                        .mapNotNull { lm.getLastKnownLocation(it) }.maxByOrNull { it.time }
                }
            }.getOrNull()
            val s = Settings(c)
            return runCatching {
                val a = Geo.parseAddress(Net.get(Geo.searchUrl(lead.address(), here?.latitude ?: s.homeLat,
                    here?.longitude ?: s.homeLon), 8000).text()) ?: return@runCatching null
                if (a.street.isNotBlank() && !TextParse.sameStreet(a.street, lead.street)) {
                    log += "City lookup: best match was ${a.street}, ${a.city}: not the same street"; return@runCatching null
                }
                log += "City lookup: ${a.city}, ${a.state} ${a.zip}"
                lead.copy(city = lead.city.ifBlank { a.city }, state = lead.state.ifBlank { a.state }, zip = lead.zip.ifBlank { a.zip },
                    lat = a.lat, lon = a.lon)
            }.onFailure { log += "City lookup: no internet or failed (${it.message})" }.getOrNull()
        }

        /**
         * Looks up a job's address (needs internet): fills a missing city, state and zip, and
         * gives where it is on the map.
         */
        fun locate(c: Context, inv: Invoice): Lead? {
            if (inv.street.isBlank()) return null
            return lookUpCity(c, Lead(street = inv.street, city = inv.city, state = inv.state, zip = inv.zip), mutableListOf())
        }

        /** Finds map positions for past jobs that don't have one yet (a few at a time). */
        fun locatePastJobs(c: Context, max: Int = 15) {
            val store = Store.get(c)
            for (j in store.jobs().filter { it.lat == 0.0 && it.invoice.street.isNotBlank() }.take(max)) {
                val l = runCatching { locate(c, j.invoice) }.getOrNull() ?: continue
                if (l.lat == 0.0) continue
                store.job(j.id)?.let { store.put(it.copy(lat = l.lat, lon = l.lon)) }
            }
            for (cu in store.customers().filter { it.lat == 0.0 && it.street.isNotBlank() }.take(max)) {
                val l = runCatching { locate(c, cu.invoice()) }.getOrNull() ?: continue
                if (l.lat != 0.0) store.placeCustomer(cu, l.lat, l.lon)
            }
        }

        private fun contactNumber(c: Context, contact: Uri): String? {
            if (c.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
            return runCatching {
                val id = c.contentResolver.query(contact, arrayOf(ContactsContract.Contacts._ID), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getLong(0) else null } ?: return null
                c.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
                    "${ContactsContract.CommonDataKinds.Phone.CONTACT_ID}=?", arrayOf(id.toString()), null,
                )?.use { if (it.moveToFirst()) it.getString(0) else null }
            }.getOrNull()
        }

        private fun contactNumberByName(c: Context, name: String): String? {
            if (name.isBlank() || c.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
            return runCatching {
                c.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
                    "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME}=?", arrayOf(name), null,
                )?.use { if (it.moveToFirst()) it.getString(0) else null }
            }.getOrNull()
        }

        private fun contactName(c: Context, number: String): String? {
            if (number.none { it.isDigit() }) return null
            if (c.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return null
            return runCatching {
                c.contentResolver.query(
                    Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number)),
                    arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null,
                )?.use { if (it.moveToFirst()) it.getString(0) else null }
            }.getOrNull()?.takeIf { it.isNotBlank() }
        }
    }
}
