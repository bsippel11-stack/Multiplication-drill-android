package com.sippel.invoice

import android.Manifest
import android.app.Activity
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

    private fun start(lead: Lead, raw: String) {
        val store = Store.get(this)
        // Tapping the same address again the same day reuses the job instead of making another.
        val recent = store.jobs().firstOrNull {
            lead.hasAddress() && it.invoice.street.equals(lead.street, true) &&
                System.currentTimeMillis() - it.created < 12 * 3600_000L
        }
        val job = recent ?: Job(invoice = Invoice(
            name = lead.name, phone = lead.phone, street = lead.street,
            city = lead.city, state = lead.state, zip = lead.zip,
        )).also(store::put)

        val destination = lead.address().ifBlank { raw }
        if (!lead.hasAddress() && raw.none { it.isDigit() }) {
            // No address to drive to: just open the job to fill in.
            startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_JOB, job.id))
            finish()
            return
        }
        val who = job.invoice.name.ifBlank { "New job" }
        if (TripService.canTrack(this)) {
            TripService.start(this, job.id, who, destination)
            Toast.makeText(this, "$who: counting miles until you're home", Toast.LENGTH_LONG).show()
        } else {
            Toast.makeText(this, "$who saved. Allow location to count miles.", Toast.LENGTH_LONG).show()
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

        /**
         * Works out name, phone and address. For a tapped address, finds the text it came from
         * to get the sender's number and name (from contacts, or from how they signed the text).
         */
        fun capture(c: Context, text: String, fromMap: Boolean): Lead {
            val fromText = TextParse.parse(text)
            var lead = if (fromText.hasAddress()) fromText else fromText.copy(street = if (fromMap) text else "")
            val sms = findText(c, lead.street.ifBlank { text }, if (fromMap) null else text)
            if (sms != null) {
                val (sender, body) = sms
                val inBody = TextParse.parse(body)
                val contact = contactName(c, sender)
                lead = lead.copy(
                    name = contact ?: lead.name.ifBlank { inBody.name },
                    phone = TextParse.formatPhone(sender).takeIf { sender.any { it.isDigit() } } ?: lead.phone.ifBlank { inBody.phone },
                    city = lead.city.ifBlank { inBody.city.takeIf { inBody.street.equals(lead.street, true) }.orEmpty() },
                    state = lead.state.ifBlank { inBody.state.takeIf { inBody.street.equals(lead.street, true) }.orEmpty() },
                    zip = lead.zip.ifBlank { inBody.zip.takeIf { inBody.street.equals(lead.street, true) }.orEmpty() },
                )
            }
            return lead
        }

        /** The newest received text containing this address (or this exact text): (sender, body). */
        private fun findText(c: Context, street: String, exact: String?): Pair<String, String>? {
            if (c.checkSelfPermission(Manifest.permission.READ_SMS) != PackageManager.PERMISSION_GRANTED) return null
            val key = TextParse.searchKey(TextParse.address(street)?.street ?: street)
            val snippet = exact?.take(60)?.trim()
            if (key == null && snippet.isNullOrEmpty()) return null
            return runCatching {
                c.contentResolver.query(Telephony.Sms.Inbox.CONTENT_URI,
                    arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY), null, null, Telephony.Sms.DEFAULT_SORT_ORDER,
                )?.use { cur ->
                    var n = 0
                    while (cur.moveToNext() && n++ < 500) {
                        val body = cur.getString(1) ?: continue
                        val hit = if (snippet != null) body.contains(snippet) else
                            Regex("\\b${Regex.escape(key!!.first)}\\s+(?:\\S+\\s+){0,2}${Regex.escape(key.second)}", RegexOption.IGNORE_CASE)
                                .containsMatchIn(body)
                        if (hit) return@use (cur.getString(0) ?: "") to body
                    }
                    null
                }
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
