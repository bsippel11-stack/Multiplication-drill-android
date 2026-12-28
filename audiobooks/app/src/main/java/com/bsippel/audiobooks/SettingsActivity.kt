package com.bsippel.audiobooks

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.widget.AdapterView
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.Toast
import com.bsippel.audiobooks.Ui.button
import com.bsippel.audiobooks.Ui.card
import com.bsippel.audiobooks.Ui.choices
import com.bsippel.audiobooks.Ui.column
import com.bsippel.audiobooks.Ui.dark
import com.bsippel.audiobooks.Ui.dp
import com.bsippel.audiobooks.Ui.flatButton
import com.bsippel.audiobooks.Ui.margins
import com.bsippel.audiobooks.Ui.row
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
            setText(value); setTextColor(Ui.TEXT); setHintTextColor(Ui.DIM); this.hint = hint
            isSingleLine = true
            // inputType LAST: isSingleLine installs a single-line transformation that otherwise unmasks a password field.
            inputType = type
        }.also { page.addView(it) }
    }

    private fun heading(t: String) = page.addView(text(t, 20f, bold = true).margins(t = 24, b = 2))

    private fun build() {
        page.removeAllViews()
        val head = row().apply { gravity = android.view.Gravity.CENTER_VERTICAL }
        head.addView(text("Settings", 26f, bold = true), Ui.weight())
        head.addView(flatButton("⟳ Updates") { Updater.check(this, quiet = false) })
        page.addView(head)

        heading("Server")
        if (s.managed) {
            // Set up from an invite: the login stays out of sight.
            val c = card()
            c.addView(text("✓  Set up from an invite", 17f, Ui.ACCENT, true))
            c.addView(text("Connected to the seedbox. The login came locked in the invite and isn't shown on this phone.", 13f, Ui.DIM).margins(t = 4))
            page.addView(c.margins(t = 6))
            val profile = field("Your name (your own folder)", s.profile, hint = "e.g. Mike")
            page.addView(button("Save and test the connection") {
                s.profile = profile.text.toString().ifBlank { s.profile }; profile.setText(s.profile)
                Problems.step("Test connection"); test()
            }.margins(t = 12))
            page.addView(flatButton("Remove this setup") {
                AlertDialog.Builder(this).setTitle("Remove this setup?")
                    .setMessage("Takes the seedbox login off this phone. Your downloaded books stay. To connect again you'll need the invite file and passphrase.")
                    .setPositiveButton("Remove") { _, _ -> s.forgetServer(); Sync.schedule(this); build() }
                    .setNegativeButton("Cancel", null).show()
            }.apply { layoutParams = Ui.wrap() }.margins(t = 8))
        } else {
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
            val profile = field("Profile name (your own folder)", s.profile, hint = "e.g. Brett")
            val main = Switch(this).apply {
                text = "Also show books in the main folder"; isChecked = s.includeMain; setTextColor(Ui.TEXT)
                setOnCheckedChangeListener { _, on -> s.includeMain = on }
            }
            page.addView(text("Sharing the seedbox? Give each phone its own profile name. The app then uses only " +
                "${s.folder.trimEnd('/')}/<name>, so each person sees only their own books. Leave it blank for the whole folder.", 12f, Ui.DIM))
            page.addView(main)
            page.addView(text("With a profile: also shows books lying in the main folder from before profiles (never another " +
                "profile's folder). New downloads still go in your own folder.", 12f, Ui.DIM))
            fun saveServer() {
                val changedHost = host.text.toString().trim() != s.host
                s.host = host.text.toString(); s.port = port.text.toString().toIntOrNull() ?: 22
                s.user = user.text.toString(); s.password = pass.text.toString()
                pass.setText(s.password)
                s.folder = folder.text.toString().ifBlank { Settings.DEFAULT_FOLDER }
                s.profile = profile.text.toString(); profile.setText(s.profile)
                if (changedHost) s.hostKey = ""
            }
            page.addView(button("Save and test the connection") {
                saveServer(); Problems.step("Test connection"); test()
            }.margins(t = 12))
        }

        heading("Checking for new books")
        page.addView(text("How often the app looks on the server for new books (and downloads them).", 13f, Ui.DIM))
        val spin = Spinner(this)
        choices(spin, Settings.CHECK_CHOICES.map { Settings.checkLabel(it) })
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

        page.addView(text("Download speed", 13f, Ui.DIM).margins(t = 12))
        page.addView(text("Big books come down in several pieces at once. The app measures your seedbox and uses the " +
            "fastest number by itself — it does this automatically before the first big download. It currently uses " +
            "${s.connections} at once${if (s.connectionsTested) " (measured)" else " (not measured yet)"}.", 12f, Ui.DIM))
        page.addView(flatButton("Test my download speed now") { speedTest() }.apply { layoutParams = Ui.wrap() }.margins(t = 6))

        heading("rTorrent")
        page.addView(text("The app talks to rTorrent through your server login: it downloads books as soon as rTorrent finishes " +
            "them, shows their progress, and adds magnet links and .torrent files. It finds rTorrent by itself; fill these in only if it can't.", 13f, Ui.DIM))
        val rtFields = if (s.managed) null else run {
            val sock = field("Control (RPC web address, socket path, or host:port)", s.rtSocket, hint = "found automatically")
            val rtUser = field("RPC / ruTorrent username", s.rtUser, hint = "same as the server's")
            val rtPass = field("RPC / ruTorrent password", s.rtPassword,
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, hint = "same as the server's")
            page.addView(text("On Ultra.cc these are on the control panel under ruTorrent: the RPC address " +
                "(https://you.server.usbx.me/RPC2) and its username and password.", 12f, Ui.DIM))
            val watch = field("Watch folder for .torrent files", s.rtWatch, hint = "found automatically")
            listOf(sock, rtUser, rtPass, watch)
        }
        val cleanupSwitch = Switch(this)
        page.addView(cleanupSwitch.apply {
            text = "Delete each book from the seedbox after it downloads"; isChecked = s.cleanup; setTextColor(Ui.TEXT)
            setOnCheckedChangeListener { _, on ->
                if (on && !s.cleanup) {
                    // Turning it on removes seedbox copies — make sure that's what they want, and never flip it silently.
                    isChecked = false
                    AlertDialog.Builder(this@SettingsActivity).setTitle("Delete from the seedbox?")
                        .setMessage("After a book finishes downloading to this phone, its files are removed from the seedbox and it stops seeding. " +
                            "Your other devices won't be able to download it after that. Leave this OFF to keep your seedbox copies.")
                        .setPositiveButton("Turn on deleting") { _, _ -> s.cleanup = true; isChecked = true }
                        .setNegativeButton("Keep off", null).show()
                } else s.cleanup = on
            }
        }.margins(t = 8))
        page.addView(text("Off by default. When on, a downloaded book's files are deleted from the seedbox and it stops seeding — " +
            "only turn this on to free seedbox space, and only if you don't need the book on your other devices.", 12f, Ui.DIM))
        page.addView(button("Save and find rTorrent") {
            rtFields?.let { (sock, rtUser, rtPass, watch) ->
                s.rtSocket = sock.text.toString(); s.rtUser = rtUser.text.toString()
                s.rtPassword = rtPass.text.toString(); s.rtWatch = watch.text.toString()
            }
            Problems.step("Find rTorrent"); findRtorrent()
        }.margins(t = 12))

        if (!s.managed) {
            heading("Share with a friend")
            page.addView(text("Make an invite: your seedbox login in a file locked with a passphrase. Send it with the app; a " +
                "friend's app sets itself up from it with their own profile folder. Your Claude key isn't in it.", 13f, Ui.DIM))
            page.addView(flatButton("Make an invite") { Invite.make(this, MAKE_INVITE) }.apply { layoutParams = Ui.wrap() }.margins(t = 8))
            page.addView(flatButton("Join with an invite") { Invite.join(this, PICK_INVITE) }.apply { layoutParams = Ui.wrap() }.margins(t = 8))
        }

        heading("Book details (Claude)")
        page.addView(text("With your Claude API key the app searches the web for each new book's series, published date, " +
            "publisher's summary and cover. Without it, it uses Google Books (less complete).", 13f, Ui.DIM))
        val key = field("Claude API key", s.apiKey, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, "sk-ant-…")
        page.addView(Switch(this).apply {
            text = "Use Google Books only (skip Claude)"; isChecked = s.googleOnly; setTextColor(Ui.TEXT)
            setOnCheckedChangeListener { _, on ->
                s.googleOnly = on
                // Take effect now: let books without a summary be looked up again.
                Store.all(this@SettingsActivity).filter { it.ready && it.summary.isBlank() }.forEach { b -> Store.update(this@SettingsActivity, b.id) { it?.copy(lookedUp = false) } }
                build()
            }
        }.margins(t = 8))
        if (s.googleOnly) page.addView(text("Claude is off. New books (and Look up missing details) use Google Books only, " +
            "so niche titles may get no summary. Your key stays saved.", 12f, Ui.DIM))
        val models = Lookup.MODELS
        val mSpin = Spinner(this)
        choices(mSpin, models.map { it.second })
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
                // Look up again every book that still has no summary, so the new key fills them in.
                Store.all(this).filter { it.ready && it.summary.isBlank() }.forEach { b ->
                    Store.update(this, b.id) { it?.copy(lookedUp = false) }
                }
                if (newKey.isNotBlank()) Sync.now(this)
            }
            Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show()
        }.margins(t = 10))
        val missing = Sync.missingDetails(this).size
        if (missing > 0) {
            page.addView(text("$missing book${if (missing == 1) " has" else "s have"} no summary yet.", 13f, Ui.DIM).margins(t = 10))
            page.addView(flatButton("Look up missing details now") {
                val n = Sync.lookUpMissing(this)
                Toast.makeText(this, if (s.apiKey.isBlank() || s.googleOnly) "Looking up $n with Google Books" else "Looking up $n with Claude…", Toast.LENGTH_LONG).show()
            }.apply { layoutParams = Ui.wrap() }.margins(t = 6))
        }

        heading("Setup & permissions")
        page.addView(flatButton("Notifications, battery, file access…") { startActivity(Intent(this, SetupActivity::class.java)) }.margins(t = 6))
        page.addView(flatButton("Forget the server's key") {
            s.hostKey = ""; Toast.makeText(this, "The next connection saves the server's key again", Toast.LENGTH_LONG).show()
        }.margins(t = 8))
        if (Store.ignored(this).isNotEmpty()) page.addView(flatButton("Download again the books deleted from the phone only (${Store.ignored(this).size})") {
            Store.unignoreAll(this); Sync.now(this); build()
        }.margins(t = 8))

        heading("Listeners")
        page.addView(text("Each listener has their own place in every book, kept in step on all your devices through the seedbox. " +
            "Kids see only the kids' shelf (press and hold a series, or open a book, to put it there).", 13f, Ui.DIM))
        val fam = Family.get(this)
        fam.listeners.forEach { name ->
            val r = row().apply { gravity = android.view.Gravity.CENTER_VERTICAL }
            r.addView(text(Family.show(name) + (if (name == s.listener) "  · listening here" else ""), 16f,
                if (name == s.listener) Ui.ACCENT else Ui.TEXT, name == s.listener), Ui.weight())
            r.addView(Switch(this).apply {
                text = "Kid "; isChecked = fam.isKid(name); setTextColor(Ui.DIM)
                setOnCheckedChangeListener { _, on ->
                    Family.change(this@SettingsActivity) { f -> f.copy(kids = if (on) f.kids + name else f.kids - name) }
                    if (on && Family.get(this@SettingsActivity).pinHash.isBlank()) Pin.set(this@SettingsActivity) { build() } else build()
                }
            })
            if (name != s.listener && fam.listeners.size > 1) r.addView(flatButton("✕") {
                AlertDialog.Builder(this).setTitle("Remove ${Family.show(name)}?")
                    .setMessage("Their places in books stay on the seedbox; add them again to get them back.")
                    .setPositiveButton("Remove") { _, _ ->
                        Family.change(this) { f -> f.copy(listeners = f.listeners - name, kids = f.kids - name) }
                        if (s.lockedListener == name) s.lockedListener = ""
                        build()
                    }.setNegativeButton("Cancel", null).show()
            }.apply { setPadding(0, 0, 0, 0); layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)).apply { leftMargin = dp(8) } })
            page.addView(r.margins(t = 6))
        }
        page.addView(flatButton("+  Add a listener") { ListenerPicker.add(this) { build() } }.apply { layoutParams = Ui.wrap() }.margins(t = 8))

        page.addView(text("Lock this device to", 13f, Ui.DIM).margins(t = 14))
        val lockSpin = Spinner(this)
        val lockOpts = listOf("") + fam.listeners
        choices(lockSpin, lockOpts.map { if (it.isBlank()) "Not locked (anyone can switch)" else Family.show(it) })
        lockSpin.setSelection(lockOpts.indexOf(s.lockedListener).coerceAtLeast(0))
        lockSpin.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: android.view.View?, pos: Int, id: Long) {
                val to = lockOpts[pos]
                if (to == s.lockedListener) return
                s.lockedListener = to
                if (to.isNotBlank()) Listeners.switchTo(this@SettingsActivity, to)
                Problems.step("Lock device to ${to.ifBlank { "nobody" }}")
                build()
            }
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        page.addView(lockSpin)
        page.addView(text("For a kid's tablet: it always opens as them, with no switching.", 12f, Ui.DIM))

        val dev = field("This device's name (shown on your other devices)", s.deviceName)
        page.addView(flatButton(if (fam.pinHash.isBlank()) "Set a parent PIN" else "Change the parent PIN") { Pin.set(this) { build() } }
            .apply { layoutParams = Ui.wrap() }.margins(t = 10))
        page.addView(button("Save and sync progress now") {
            s.deviceName = dev.text.toString()
            ProgressSync.soon(this, force = true)
            Toast.makeText(this, "Syncing listening progress…", Toast.LENGTH_SHORT).show()
        }.margins(t = 10))
        if (ProgressSync.last.isNotBlank()) page.addView(text(ProgressSync.last, 12f, Ui.DIM).margins(t = 4))

        heading("Android Auto")
        page.addView(text("Not showing in the car? Plug in or connect to the car, open Android Auto, then come back and copy this.", 13f, Ui.DIM))
        page.addView(text(CarLog.all(this).lines().takeLast(5).joinToString("\n").ifBlank { "Android Auto hasn't contacted the app yet." }, 12f, Ui.DIM).margins(t = 6))
        page.addView(flatButton("Copy Android Auto check") { Problems.copy(this, CarLog.report(this)) }.apply { layoutParams = Ui.wrap() }.margins(t = 6))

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
        page.addView(text("Audiobooks ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · checks for updates automatically.", 12f, Ui.DIM).margins(t = 24))
    }

    @Suppress("DEPRECATION")
    /** Looks for rTorrent on the server and lists what it's downloading. */
    private fun findRtorrent() {
        val wait = android.app.ProgressDialog.show(this, null, "Looking for rTorrent…", true)
        thread {
            val log = StringBuilder()
            try {
                val torrents = Server.open(s.host, s.port, s.user, s.password, s.hostKey, { s.hostKey = it }).use { server ->
                    log.appendLine("connected")
                    val rt = RTorrent.connect(server, s) { log.appendLine(it) }
                        ?: throw java.io.IOException("Couldn't find rTorrent's control socket on the server.")
                    rt.list()
                }
                runOnUiThread {
                    wait.dismiss()
                    AlertDialog.Builder(this).setTitle("rTorrent found")
                        .setMessage((if (s.managed) "" else "Control: ${s.rtSocket}\nWatch folder: ${s.rtWatch.ifBlank { "(none found)" }}\n\n") +
                            "${torrents.size} torrents, ${torrents.count { !it.complete }} downloading.\n\n" +
                            torrents.filter { !it.complete }.take(8).joinToString("\n") { "• ${it.name} · ${it.percent}%" })
                        .setPositiveButton("OK", null).show()
                    build()
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    wait.dismiss()
                    val r = Problems.report("Settings › Find rTorrent", e, extra = log.toString(), likely = Sync.why(e))
                    Problems.save(this, r)
                    AlertDialog.Builder(this).setTitle("Couldn't reach rTorrent")
                        .setMessage(Problems.scrub("${e.message ?: e.javaClass.simpleName}") + "\n\nLikely why: ${Sync.why(e)}\n\nWithout it, the app still downloads " +
                            "books once they stop changing for 10 minutes.")
                        .setPositiveButton("OK", null).setNeutralButton("Copy details") { _, _ -> Problems.copy(this, r) }.show()
                    build()
                }
            }
        }
    }

    /** Measures a few connection counts against the biggest book and sets the fastest. */
    private fun speedTest() {
        Problems.step("Speed test")
        val wait = android.app.ProgressDialog.show(this, null, "Testing download speed (this reads a sample a few times)…", true)
        thread {
            val log = StringBuilder()
            val speeds = runCatching { Sync.speedTest(this) { log.appendLine(it) } }
                .getOrElse { e ->
                    runOnUiThread {
                        wait.dismiss()
                        val r = Problems.report("Settings › Test download speed", e, extra = log.toString(), likely = Sync.why(e))
                        Problems.save(this, r)
                        AlertDialog.Builder(this).setTitle("Couldn't test the speed")
                            .setMessage(Problems.scrub("${e.message ?: e.javaClass.simpleName}") + "\n\nLikely why: ${Sync.why(e)}")
                            .setPositiveButton("OK", null).setNeutralButton("Copy details") { _, _ -> Problems.copy(this, r) }.show()
                    }
                    return@thread
                }
            runOnUiThread {
                wait.dismiss()
                if (speeds.isEmpty()) {
                    val r = Problems.report("Settings › Test download speed", Exception("No file to measure"), extra = log.toString(), likely = "")
                    AlertDialog.Builder(this)
                        .setTitle("Couldn't find a file to measure")
                        .setMessage("No audio file big enough was found where the app looks. Here's what it saw:\n\n" + log.toString().trim())
                        .setPositiveButton("OK", null)
                        .setNeutralButton("Copy details") { _, _ -> Problems.copy(this, r) }.show()
                }
                else AlertDialog.Builder(this).setTitle("Fastest: ${s.connections} at once")
                    .setMessage(speeds.entries.sortedBy { it.key }.joinToString("\n") {
                        (if (it.key == s.connections) "✓ " else "    ") + "${it.key} at once — ${"%.1f".format(it.value)} MB/s"
                    } + "\n\nDownloads now use ${s.connections} connection${if (s.connections == 1) "" else "s"} at once.")
                    .setPositiveButton("OK", null).show()
                build()
            }
        }
    }

    private fun test() {
        val wait = android.app.ProgressDialog.show(this, null, if (s.managed) "Connecting to the seedbox…" else "Connecting to ${s.host}…", true)
        thread {
            val log = StringBuilder()
            try {
                log.appendLine(s.hide("connect ${s.user}@${s.host}:${s.port}, password ${s.password.length} characters"))
                val (books, busy) = Server.open(s.host, s.port, s.user, s.password, s.hostKey, { s.hostKey = it }).use { server ->
                    log.appendLine("connected; listing ${s.scanFolder}")
                    val all = Sync.listBooks(server, s) { log.appendLine(it) }.first
                    log.appendLine("${all.size} files")
                    Scan.books(s.scanFolder, all, System.currentTimeMillis() / 1000)
                }
                runOnUiThread {
                    wait.dismiss()
                    Sync.schedule(this)
                    AlertDialog.Builder(this).setTitle("Connected")
                        .setMessage("Found ${books.size} book${if (books.size == 1) "" else "s"} in ${s.scanFolder}" +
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
                        .setMessage(Problems.scrub("${e.message ?: e.javaClass.simpleName}") + "\n\nLikely why: ${Sync.why(e)}")
                        .setPositiveButton("OK", null).setNeutralButton("Copy details") { _, _ -> Problems.copy(this, r) }.show()
                    build()
                }
            }
        }
    }

    @Deprecated("") override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(req, res, data)
        val uri = data?.data ?: return
        if (res != RESULT_OK) return
        if (req == MAKE_INVITE) Invite.saved(this, uri)
        if (req == PICK_INVITE) Invite.picked(this, uri) { build() }
    }

    companion object {
        private const val MAKE_INVITE = 51
        private const val PICK_INVITE = 52
    }
}
