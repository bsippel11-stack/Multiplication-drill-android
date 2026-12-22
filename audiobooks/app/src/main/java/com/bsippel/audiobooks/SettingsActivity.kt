package com.bsippel.audiobooks

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.Toast
import com.bsippel.audiobooks.Ui.button
import com.bsippel.audiobooks.Ui.card
import com.bsippel.audiobooks.Ui.column
import com.bsippel.audiobooks.Ui.dark
import com.bsippel.audiobooks.Ui.flatButton
import com.bsippel.audiobooks.Ui.margins
import com.bsippel.audiobooks.Ui.text
import kotlin.concurrent.thread

class SettingsActivity : Activity() {
    private lateinit var s: Settings
    private lateinit var page: LinearLayout

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Problems.install(this)
        Problems.step("Settings")
        dark()
        s = Settings(this)
        page = column(18)
        setContentView(ScrollView(this).apply { addView(page) })
        build()
    }

    private fun field(label: String, value: String, type: Int = InputType.TYPE_CLASS_TEXT, hint: String = ""): EditText {
        page.addView(text(label, 13f, Ui.DIM).margins(t = 10))
        return EditText(this).apply {
            setText(value); inputType = type; setTextColor(Ui.TEXT); setHintTextColor(0xFF666870.toInt()); this.hint = hint
            isSingleLine = true
        }.also { page.addView(it) }
    }

    private fun heading(t: String) = page.addView(text(t, 20f, bold = true).margins(t = 24, b = 2))

    private fun build() {
        page.removeAllViews()
        page.addView(text("Settings", 26f, bold = true))

        heading("Server")
        page.addView(text("Your seedbox's SFTP/SSH login (Connect page). Kept only on this phone.", 13f, Ui.DIM))
        val host = field("Host", s.host, hint = "e.g. yourname.usbx.me")
        val port = field("SSH port", s.port.toString(), InputType.TYPE_CLASS_NUMBER)
        val user = field("Username", s.user, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
        val pass = field("Password", s.password, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        page.addView(Switch(this).apply {
            text = "Show password"; setTextColor(Ui.DIM)
            setOnCheckedChangeListener { _, on ->
                pass.inputType = InputType.TYPE_CLASS_TEXT or if (on) InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD else InputType.TYPE_TEXT_VARIATION_PASSWORD
                pass.setSelection(pass.text.length)
            }
        })
        val folder = field("Download folder on the server", s.folder, hint = Settings.DEFAULT_FOLDER)
        fun saveServer() {
            val changedHost = host.text.toString().trim() != s.host
            s.host = host.text.toString(); s.port = port.text.toString().toIntOrNull() ?: 22
            s.user = user.text.toString(); s.password = pass.text.toString()
            pass.setText(s.password)
            s.folder = folder.text.toString().ifBlank { Settings.DEFAULT_FOLDER }
            if (changedHost) s.hostKey = ""
        }
        page.addView(button("Save and test the connection") {
            saveServer(); Problems.step("Test connection"); test()
        }.margins(t = 12))

        heading("Checking for new books")
        page.addView(text("How often the app looks on the server for new books (and downloads them).", 13f, Ui.DIM))
        val spin = Spinner(this)
        spin.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, Settings.CHECK_CHOICES.map { Settings.checkLabel(it) })
        spin.setSelection(Settings.CHECK_CHOICES.indexOf(s.checkMinutes).coerceAtLeast(0))
        spin.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: android.view.View?, pos: Int, id: Long) {
                val m = Settings.CHECK_CHOICES[pos]
                if (m != s.checkMinutes) { s.checkMinutes = m; Sync.schedule(this@SettingsActivity) }
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        page.addView(spin.margins(t = 6))
        page.addView(Switch(this).apply {
            text = "Download on Wi-Fi only"; isChecked = s.wifiOnly; setTextColor(Ui.TEXT)
            setOnCheckedChangeListener { _, on -> s.wifiOnly = on; Sync.schedule(this@SettingsActivity) }
        }.margins(t = 10))

        heading("Book details (Claude)")
        page.addView(text("With your Claude API key the app searches the web for each new book's series, published date, " +
            "publisher's summary and cover. Without it, it uses Google Books (less complete).", 13f, Ui.DIM))
        val key = field("Claude API key", s.apiKey, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, "sk-ant-…")
        val models = Lookup.MODELS
        val mSpin = Spinner(this)
        mSpin.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, models.map { it.second })
        mSpin.setSelection(models.indexOfFirst { it.first == s.model }.coerceAtLeast(0))
        mSpin.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: android.view.View?, pos: Int, id: Long) { s.model = models[pos].first }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        page.addView(mSpin.margins(t = 6))
        page.addView(button("Save key") {
            val newKey = key.text.toString().trim()
            if (newKey != s.apiKey) {
                s.apiKey = newKey
                // Look up again the books that only got Google Books' details.
                Store.all(this).filter { it.ready && it.lookedUp && it.series.isBlank() }.forEach { b ->
                    Store.update(this, b.id) { it?.copy(lookedUp = false) }
                }
                if (newKey.isNotBlank()) Sync.now(this)
            }
            Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show()
        }.margins(t = 10))

        heading("Setup & permissions")
        page.addView(flatButton("Notifications, battery, file access…") { startActivity(Intent(this, SetupActivity::class.java)) }.margins(t = 6))
        page.addView(flatButton("Forget the server's key") {
            s.hostKey = ""; Toast.makeText(this, "The next connection saves the server's key again", Toast.LENGTH_LONG).show()
        }.margins(t = 8))
        if (Store.ignored(this).isNotEmpty()) page.addView(flatButton("Download again the books deleted from the phone only (${Store.ignored(this).size})") {
            Store.unignoreAll(this); Sync.now(this); build()
        }.margins(t = 8))

        heading("Problem reports")
        val reports = Problems.all(this)
        if (reports.isEmpty()) page.addView(text("None. If something goes wrong, the report shows up here to copy and paste to Claude.", 13f, Ui.DIM))
        reports.forEach { r ->
            val c = card()
            c.addView(text(r.lineSequence().firstOrNull { it.startsWith("WHERE") }.orEmpty().removePrefix("WHERE: "), 15f, bold = true))
            c.addView(text(r.lineSequence().firstOrNull { it.startsWith("when:") }.orEmpty().removePrefix("when: "), 12f, Ui.DIM))
            c.addView(text(r.lineSequence().firstOrNull { it.startsWith("WHAT") }.orEmpty().take(200), 13f, Ui.DIM))
            c.addView(text("Tap to copy", 12f, Ui.ACCENT))
            c.setOnClickListener { Problems.copy(this, r) }
            page.addView(c.margins(t = 8))
        }
        if (reports.isNotEmpty()) page.addView(flatButton("Clear reports") { Problems.clear(this); build() }.margins(t = 8))
        page.addView(text("Audiobooks ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", 12f, Ui.DIM).margins(t = 24))
    }

    @Suppress("DEPRECATION")
    private fun test() {
        val wait = android.app.ProgressDialog.show(this, null, "Connecting to ${s.host}…", true)
        thread {
            val log = StringBuilder()
            try {
                log.appendLine("connect ${s.user}@${s.host}:${s.port}, password ${s.password.length} characters")
                val (books, busy) = Server.open(s.host, s.port, s.user, s.password, s.hostKey, { s.hostKey = it }).use { server ->
                    log.appendLine("connected; listing ${s.folder}")
                    val all = server.listAll(s.folder)
                    log.appendLine("${all.size} files")
                    Scan.books(s.folder, all, System.currentTimeMillis() / 1000)
                }
                runOnUiThread {
                    wait.dismiss()
                    Sync.schedule(this)
                    AlertDialog.Builder(this).setTitle("Connected")
                        .setMessage("Found ${books.size} book${if (books.size == 1) "" else "s"} in ${s.folder}" +
                            (if (busy.isNotEmpty()) " (and ${busy.size} still downloading)" else "") + ".\n\n" +
                            books.take(12).joinToString("\n") { "• " + it.guess.title } + "\n\nDownload them now?")
                        .setPositiveButton("Download") { _, _ -> Sync.now(this) }
                        .setNegativeButton("Later", null).show()
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    wait.dismiss()
                    val r = Problems.report("Settings › Test connection", e, extra = log.toString(), likely = Sync.why(e))
                    Problems.save(this, r)
                    AlertDialog.Builder(this).setTitle("Couldn't connect")
                        .setMessage("${e.message ?: e.javaClass.simpleName}\n\nLikely why: ${Sync.why(e)}")
                        .setPositiveButton("OK", null).setNeutralButton("Copy details") { _, _ -> Problems.copy(this, r) }.show()
                    build()
                }
            }
        }
    }
}
