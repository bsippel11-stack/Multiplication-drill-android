package com.bsippel.audiobooks

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.Toast
import android.widget.ScrollView
import android.widget.TextView
import com.bsippel.audiobooks.Ui.button
import com.bsippel.audiobooks.Ui.card
import com.bsippel.audiobooks.Ui.column
import com.bsippel.audiobooks.Ui.coverView
import com.bsippel.audiobooks.Ui.dark
import com.bsippel.audiobooks.Ui.dp
import com.bsippel.audiobooks.Ui.flatButton
import com.bsippel.audiobooks.Ui.margins
import com.bsippel.audiobooks.Ui.row
import com.bsippel.audiobooks.Ui.text

/** The library: books grouped by series, a "continue" bar, and Sync / Settings. */
class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var who: TextView
    private lateinit var addButton: android.view.View
    private lateinit var settingsButton: android.view.View
    private lateinit var list: LinearLayout
    private val main = Handler(Looper.getMainLooper())
    private var pending = false
    private val refresh: () -> Unit = {
        if (!pending) { pending = true; main.postDelayed({ pending = false; if (!isDestroyed) fill() }, 500) }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Problems.install(this)
        Problems.step("Library")
        dark()
        val page = column(14)
        val top = row()
        top.addView(text("Audiobooks", 24f, bold = true).apply { maxLines = 1 }, Ui.weight())
        top.addView(flatButton("⟳ Sync") { Problems.step("Sync now"); Sync.now(this); ProgressSync.soon(this, force = true); status.text = "Starting…" }.apply {
            setOnLongClickListener { if (!Family.kidNow(this@MainActivity)) askCheckEvery(); true }
        })
        addButton = flatButton("+") { askAdd() }.margins(l = 8)
        top.addView(addButton.apply {
            layoutParams = LinearLayout.LayoutParams(dp(52), LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(8) }
        })
        settingsButton = flatButton("⚙") { startActivity(Intent(this, SettingsActivity::class.java)) }.margins(l = 8)
        top.addView(settingsButton.apply {
            layoutParams = LinearLayout.LayoutParams(dp(52), LinearLayout.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(8) }
        })
        page.addView(top)
        // Who's listening: tap to switch; press and hold for Settings with the parent PIN (kids' devices).
        who = text("", 15f, Ui.ACCENT, true).apply {
            setPadding(0, dp(6), dp(12), dp(2))
            setOnClickListener { ListenerPicker.show(this@MainActivity) { fill() } }
            setOnLongClickListener {
                Pin.ask(this@MainActivity, "Open Settings?") { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }; true
            }
        }
        page.addView(who, Ui.wrap())
        status = text("", 13f, Ui.DIM).apply { setOnClickListener { syncDetails() } }
        page.addView(status.margins(t = 4, b = 8))
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(list)
        setContentView(ScrollView(this).apply { addView(page); isFillViewport = true })
        if (!Family.kidNow(this)) Updater.autoCheck(this)   // once a day, offers any update

        Problems.takeCrash(this)?.let { r ->
            AlertDialog.Builder(this).setTitle("The app closed unexpectedly last time")
                .setMessage("Copy the details and paste them to Claude to get it fixed.")
                .setPositiveButton("OK", null).setNeutralButton("Copy details") { _, _ -> Problems.copy(this, r) }.show()
        }
        if (b == null && SetupActivity.needed(this)) startActivity(Intent(this, SetupActivity::class.java))
        Sync.schedule(this)
        if (b == null && Settings(this).serverSet) Sync.now(this)
        takeShared(intent)
    }

    override fun onResume() {
        super.onResume()
        Settings(this).lockedListener.takeIf { it.isNotBlank() && it != Settings(this).listener }?.let { Listeners.switchTo(this, it) }
        ProgressSync.shown(this)
        Store.listen(refresh); Sync.listen(refresh); PlayerService.live?.listen(refresh)
        fill()
    }

    override fun onPause() {
        super.onPause()
        ProgressSync.hidden(this)
        Store.unlisten(refresh); Sync.unlisten(refresh); PlayerService.live?.unlisten(refresh)
    }

    private fun syncDetails() {
        val e = Sync.lastError
        if (e != null) Problems.show(this, "Couldn't check the server", "Checking the server for new books", e,
            message = Sync.last, extra = Sync.log)
        else if (Sync.log.isNotBlank()) AlertDialog.Builder(this).setTitle("Last check").setMessage(Sync.log.takeLast(3000))
            .setPositiveButton("OK", null).setNeutralButton("Copy") { _, _ -> Problems.copy(this, Sync.log) }.show()
    }

    private fun fill() {
        val s = Settings(this)
        status.text = Sync.status.ifBlank { Sync.last.ifBlank { if (s.serverSet) "Checks the server ${Settings.checkLabel(s.checkMinutes).lowercase()}" else "" } }
        status.setTextColor(if (Sync.lastError != null && Sync.status.isBlank()) Ui.RED else Ui.DIM)
        list.removeAllViews()
        val fam = Family.get(this)
        val kid = fam.isKid(s.listener)
        who.text = (if (s.lockedListener.isNotBlank()) "🔒 " else "🎧 ") + Family.show(s.listener) + (if (kid) " (kid)" else "") +
            if (s.lockedListener.isBlank()) "  ▾" else ""
        addButton.visibility = if (kid) android.view.View.GONE else android.view.View.VISIBLE
        settingsButton.visibility = addButton.visibility
        val books = Family.visible(this, Store.all(this))
        if (kid && books.isEmpty()) list.addView(text("Nothing on the kids' shelf yet. A grown-up can add books: open a book and tap " +
            "Put on the kids' shelf, or press and hold a series.", 15f, Ui.DIM).margins(b = 12))
        if (!s.serverSet) {
            val c = card()
            c.addView(text("Connect your server", 18f, bold = true))
            c.addView(text("Enter the seedbox's address, username and password in Settings. New books in its download folder then " +
                "download to this phone by themselves.", 14f, Ui.DIM).margins(t = 4, b = 8))
            c.addView(button("Settings") { startActivity(Intent(this, SettingsActivity::class.java)) }.apply { layoutParams = Ui.wrap() })
            list.addView(c.margins(b = 14))
        }
        // Continue listening.
        val cur = PlayerService.live?.book ?: s.current.takeIf { it.isNotBlank() }?.let { Store.get(this, it) }
        if (cur != null && cur.ready && books.any { it.id == cur.id }) {
            val c = card()
            val r = row()
            r.addView(coverView(cur, 56))
            val t = column(0).apply { setPadding(dp(12), 0, dp(8), 0) }
            t.addView(text("Continue", 12f, Ui.ACCENT, true))
            t.addView(text(cur.title, 16f, bold = true).apply { maxLines = 2 })
            t.addView(text("${Ui.length((cur.durationMs - cur.positionMs).coerceAtLeast(0))} left", 13f, Ui.DIM))
            r.addView(t, Ui.weight())
            val playing = PlayerService.live?.let { it.book?.id == cur.id && it.player.isPlaying } == true
            r.addView(button(if (playing) "❚❚" else "▶") {
                startActivity(Intent(this, PlayerActivity::class.java).putExtra(PlayerActivity.BOOK, cur.id)
                    .putExtra(PlayerActivity.DO, if (playing) PlayerActivity.PAUSE else PlayerActivity.PLAY))
            })
            c.addView(r)
            c.setOnClickListener { startActivity(Intent(this, PlayerActivity::class.java).putExtra(PlayerActivity.BOOK, cur.id)) }
            list.addView(c.margins(b = 14))
        }
        if (books.isEmpty() && s.serverSet && !kid) list.addView(text("No books yet. New ones on the server download here by themselves.", 15f, Ui.DIM))
        for (shelf in Shelves.group(books)) {
            if (shelf.name == "Books") {
                list.addView(text(shelf.name, 20f, bold = true).margins(t = 14, b = 6))
                shelf.books.forEach { list.addView(tile(it).margins(b = 8)) }
                continue
            }
            // A series starts folded into one card; tapping its name opens (or folds) its books.
            val key = shelf.name.lowercase()
            val isOpen = key in openSeries
            list.addView(seriesCard(shelf, isOpen) {
                if (!openSeries.add(key)) openSeries.remove(key)
                Problems.step((if (key in openSeries) "Open" else "Fold") + " series ${shelf.name}")
                fill()
            }.apply {
                if (!kid) setOnLongClickListener {
                    val names = shelf.books.map { it.series.trim().lowercase() }.filter { it.isNotBlank() }.toSet() + key
                    val on = names.any { it in fam.kidSeries }
                    AlertDialog.Builder(this@MainActivity).setTitle(shelf.name)
                        .setItems(arrayOf(if (on) "Take the series off the kids' shelf" else "Put the series on the kids' shelf")) { _, _ ->
                            Family.change(this@MainActivity) { f -> f.copy(kidSeries = if (on) f.kidSeries - names else f.kidSeries + names) }
                            fill()
                        }.show()
                    true
                }
            }.margins(t = 6, b = 8))
            if (isOpen) shelf.books.forEach { list.addView(tile(it).margins(l = 16, b = 8)) }
        }
    }

    /** Series the user has opened in the library; the rest stay folded. Kept while the app runs. */
    private val openSeries = mutableSetOf<String>()

    private fun seriesCard(shelf: Shelves.Shelf, open: Boolean, onTap: () -> Unit): LinearLayout {
        val r = row().apply { background = Ui.round(Ui.CARD, dp(12).toFloat()); setPadding(dp(10), dp(10), dp(12), dp(10)); gravity = Gravity.CENTER_VERTICAL }
        val first = shelf.books.firstOrNull { it.cover.isNotBlank() } ?: shelf.books.first()
        r.addView(coverView(first, 64))
        val t = column(0).apply { setPadding(dp(12), 0, dp(8), 0) }
        t.addView(text(shelf.name, 17f, bold = true).apply { maxLines = 2 })
        val authors = shelf.books.map { it.author }.filter { it.isNotBlank() }.distinct()
        if (authors.isNotEmpty()) t.addView(text(authors.joinToString(", "), 13f, Ui.DIM).apply { maxLines = 1 })
        val n = shelf.books.size
        val done = shelf.books.count { it.finished }
        val loading = shelf.books.count { !it.ready }
        t.addView(text(buildString {
            append("$n book${if (n == 1) "" else "s"}")
            if (done > 0) append(" · $done finished")
            if (loading > 0) append(" · $loading downloading")
        }, 13f, if (loading > 0) Ui.ACCENT else Ui.DIM))
        r.addView(t, Ui.weight())
        r.addView(text(if (open) "▾" else "▸", 22f, Ui.ACCENT))
        r.setOnClickListener { onTap() }
        return r
    }

    private fun tile(b: Book): LinearLayout {
        val r = row().apply { background = Ui.round(Ui.CARD, dp(12).toFloat()); setPadding(dp(10), dp(10), dp(10), dp(10)) }
        r.addView(coverView(b, 64))
        val t = column(0).apply { setPadding(dp(12), 0, 0, 0) }
        val num = if (b.series.isNotBlank() && b.seriesNumber.isNotBlank()) "${b.seriesNumber}. " else ""
        t.addView(text(num + b.title, 16f, bold = true).apply { maxLines = 2 })
        if (b.author.isNotBlank()) t.addView(text(b.author, 13f, Ui.DIM).apply { maxLines = 1 })
        val state = when {
            b.status == Status.SERVER -> "On the seedbox · ${b.serverPercent}%"
            !b.ready -> "Downloading to the phone · ${Sync.percent(b.downloaded, b.size)}"
            b.finished -> "Finished"
            b.positionMs > 0 && b.durationMs > 0 -> "${(b.positionMs * 100 / b.durationMs)}% · ${Ui.length(b.durationMs - b.positionMs)} left"
            else -> Ui.length(b.durationMs)
        }
        t.addView(text(state, 13f, if (!b.ready) Ui.ACCENT else Ui.DIM))
        r.addView(t, Ui.weight())
        r.gravity = Gravity.CENTER_VERTICAL
        r.setOnLongClickListener {
            if (Family.kidNow(this)) return@setOnLongClickListener true
            val onShelf = b.id in Family.get(this).kidBooks
            AlertDialog.Builder(this).setTitle(b.title)
                .setItems(arrayOf("Correct title & series", if (onShelf) "Take off the kids' shelf" else "Put on the kids' shelf", "Open")) { _, w ->
                    when (w) {
                        0 -> SeriesFix.ask(this, b) { fill() }
                        1 -> { Family.change(this) { f -> f.copy(kidBooks = if (onShelf) f.kidBooks - b.id else f.kidBooks + b.id) }; fill() }
                        else -> startActivity(Intent(this, BookActivity::class.java).putExtra(BookActivity.ID, b.id))
                    }
                }.show()
            true
        }
        r.setOnClickListener {
            Problems.step("Open book ${b.title}")
            startActivity(Intent(this, BookActivity::class.java).putExtra(BookActivity.ID, b.id))
        }
        return r
    }

    /** Press and hold Sync: how often the server is checked for new books (same setting as in Settings). */
    private fun askCheckEvery() {
        val st = Settings(this)
        Problems.step("Sync period")
        val opts = Settings.CHECK_CHOICES
        AlertDialog.Builder(this).setTitle("Check the server for new books")
            .setSingleChoiceItems(opts.map { Settings.checkLabel(it) }.toTypedArray(), opts.indexOf(st.checkMinutes)) { d, w ->
                st.checkMinutes = opts[w]
                Sync.schedule(this)
                Problems.step("Sync period: ${Settings.checkLabel(opts[w])}")
                android.widget.Toast.makeText(this, "Checking: ${Settings.checkLabel(opts[w])}", android.widget.Toast.LENGTH_SHORT).show()
                d.dismiss()
            }
            .setNegativeButton("Cancel", null).show()
    }

    // ---- Adding downloads to the seedbox: + button, a shared magnet link, or an opened .torrent file ----

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); takeShared(intent) }

    /** A magnet link or .torrent file sent to the app from the browser, Files or a share. */
    private fun takeShared(i: Intent?) {
        i ?: return
        if (i.getBooleanExtra(TAKEN, false)) return
        val text = i.dataString?.takeIf { Magnet.isMagnet(it) } ?: i.getStringExtra(Intent.EXTRA_TEXT)?.let { Magnet.find(it) }
        @Suppress("DEPRECATION")
        val uri = (if (i.action == Intent.ACTION_SEND) i.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM) else null)
            ?: i.data?.takeIf { it.scheme == "content" || it.scheme == "file" }
        if (text == null && uri == null) return
        i.putExtra(TAKEN, true)
        if (text != null) confirmAdd(text, null, null) else readTorrent(uri!!)
    }

    private fun readTorrent(uri: android.net.Uri) {
        val bytes = runCatching { contentResolver.openInputStream(uri)!!.use { it.readBytes() } }.getOrElse {
            Problems.show(this, "Couldn't open that file", "Library › Add .torrent", it); return
        }
        if (!Magnet.looksLikeTorrent(bytes)) {
            AlertDialog.Builder(this).setMessage("That file isn't a .torrent file.").setPositiveButton("OK", null).show(); return
        }
        val name = uri.lastPathSegment?.substringAfterLast('/')
        confirmAdd(null, bytes, name)
    }

    /** + : paste a magnet link (one on the clipboard is filled in) or pick a .torrent file. */
    private fun askAdd() {
        Problems.step("Add download")
        val clip = runCatching {
            getSystemService(android.content.ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
        }.getOrNull()?.let { Magnet.find(it) }
        val box = column(20)
        box.addView(text("Magnet link", 13f, Ui.DIM))
        val field = android.widget.EditText(this).apply {
            hint = "magnet:?xt=…"; setText(clip.orEmpty()); setTextColor(Ui.TEXT); setHintTextColor(Ui.DIM); maxLines = 3
        }
        box.addView(field)
        box.addView(text("Downloads to ${Settings(this).booksFolder} on the seedbox, then to this phone when it's done.", 12f, Ui.DIM).margins(t = 8))
        val d = AlertDialog.Builder(this).setTitle("Add to the seedbox").setView(box)
            .setPositiveButton("Add magnet link") { _, _ ->
                val m = Magnet.find(field.text.toString())
                if (m == null) AlertDialog.Builder(this).setMessage("That isn't a magnet link (they start with magnet:?).").setPositiveButton("OK", null).show()
                else send(m, null, null)
            }
            .setNeutralButton("Pick .torrent file") { _, _ ->
                @Suppress("DEPRECATION")
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                    .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/x-bittorrent", "application/octet-stream")), PICK_TORRENT)
            }
            .setNegativeButton("Cancel", null).create()
        d.show()
    }

    @Deprecated("") override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(req, res, data)
        if (req == PICK_TORRENT && res == RESULT_OK) data?.data?.let { readTorrent(it) }
    }

    private fun confirmAdd(magnet: String?, torrent: ByteArray?, fileName: String?) {
        val name = magnet?.let { Magnet.name(it) } ?: torrent?.let { Magnet.torrentName(it) } ?: fileName ?: "this download"
        AlertDialog.Builder(this).setTitle("Add to the seedbox?").setMessage(name)
            .setPositiveButton("Add") { _, _ -> send(magnet, torrent, fileName) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun send(magnet: String?, torrent: ByteArray?, fileName: String?) {
        Problems.step("Add ${if (magnet != null) "magnet link" else ".torrent file"}")
        status.text = "Adding to the seedbox…"
        val log = StringBuilder()
        Thread {
            try {
                val name = Sync.add(this, magnet, torrent, fileName) { log.appendLine(it) }
                runOnUiThread {
                    status.text = "Added: $name. It downloads to the phone when the seedbox is done."
                    Toast.makeText(this, "Added to the seedbox", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    status.text = "Couldn't add it"
                    Problems.show(this, "Couldn't add it to the seedbox", "Library › Add to the seedbox", e, extra = log.toString())
                }
            }
        }.start()
    }

    companion object {
        private const val PICK_TORRENT = 41
        private const val TAKEN = "audiobooks.taken"
    }
}
