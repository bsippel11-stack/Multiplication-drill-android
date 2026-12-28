package com.bsippel.audiobooks

import android.app.Activity
import android.app.AlertDialog
import android.app.ProgressDialog
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Toast
import com.bsippel.audiobooks.Ui.button
import com.bsippel.audiobooks.Ui.column
import com.bsippel.audiobooks.Ui.coverView
import com.bsippel.audiobooks.Ui.dark
import com.bsippel.audiobooks.Ui.dp
import com.bsippel.audiobooks.Ui.flatButton
import com.bsippel.audiobooks.Ui.margins
import com.bsippel.audiobooks.Ui.row
import com.bsippel.audiobooks.Ui.text
import kotlin.concurrent.thread

/** A book: cover at the top, its details, and Listen / Delete. */
class BookActivity : Activity() {
    private lateinit var page: LinearLayout
    private lateinit var id: String
    private val refresh: () -> Unit = { runOnUiThread { if (!isDestroyed) build() } }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Problems.install(this)
        id = intent.getStringExtra(ID).orEmpty()
        Problems.step("Book details")
        dark()
        page = column(18)
        setContentView(ScrollView(this).apply { addView(page) })
    }

    override fun onResume() { super.onResume(); Store.listen(refresh); build() }
    override fun onPause() { super.onPause(); Store.unlisten(refresh) }

    private fun build() {
        val b = Store.get(this, id) ?: run { finish(); return }
        page.removeAllViews()
        val big = Ui.cover(b.cover, dp(340))
        if (big != null) page.addView(ImageView(this).apply {
            setImageBitmap(big); adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER
            clipToOutline = true; background = Ui.round(Ui.CARD, dp(12).toFloat())
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(320)).apply { gravity = Gravity.CENTER_HORIZONTAL }
        }) else page.addView(coverView(b, 220).apply {
            (layoutParams as LinearLayout.LayoutParams).gravity = Gravity.CENTER_HORIZONTAL
        })

        page.addView(text(b.title, 24f, bold = true).apply { gravity = Gravity.CENTER }.margins(t = 16))
        if (b.author.isNotBlank()) page.addView(text(b.author, 17f, Ui.DIM).apply { gravity = Gravity.CENTER }.margins(t = 2))
        if (b.seriesLine.isNotBlank()) page.addView(text(b.seriesLine, 15f, Ui.ACCENT).apply { gravity = Gravity.CENTER }.margins(t = 4))

        val buttons = row().apply { gravity = Gravity.CENTER }
        val listenLabel = when {
            b.status == Status.SERVER -> "On the seedbox ${b.serverPercent}%"
            !b.ready -> "Downloading ${Sync.percent(b.downloaded, b.size)}"
            else -> "▶  Listen"
        }
        buttons.addView(button(listenLabel) {
            if (!b.ready) return@button
            Problems.step("Listen")
            startActivity(Intent(this, PlayerActivity::class.java).putExtra(PlayerActivity.BOOK, b.id).putExtra(PlayerActivity.DO, PlayerActivity.PLAY))
        }, Ui.weight())
        val kid = Family.kidNow(this)
        if (!kid) buttons.addView(button("Delete", Ui.RED, Ui.TEXT) { askDelete(b) }.apply {
            layoutParams = Ui.weight().apply { leftMargin = dp(12) }
        })
        page.addView(buttons.margins(t = 18, b = 14))

        if (b.positionMs > 0 && !b.finished && b.durationMs > 0)
            page.addView(text("You're ${b.positionMs * 100 / b.durationMs}% in · ${Ui.length(b.durationMs - b.positionMs)} left", 14f, Ui.DIM)
                .apply { gravity = Gravity.CENTER }.margins(b = 10))

        fun line(name: String, value: String) {
            if (value.isBlank()) return
            val r = row()
            r.addView(text(name, 14f, Ui.DIM).apply { layoutParams = LinearLayout.LayoutParams(dp(110), LinearLayout.LayoutParams.WRAP_CONTENT) })
            r.addView(text(value, 15f), Ui.weight())
            page.addView(r.margins(b = 6))
        }
        line("Title", b.title)
        line("Author", b.author)
        line("Narrator", b.narrator)
        line("Series", b.seriesLine)
        line("Published", b.published)
        line("Publisher", b.publisher)
        if (b.durationMs > 0) line("Length", Ui.length(b.durationMs) + if (b.chapters.isNotEmpty()) " · ${b.chapters.size} chapters" else "")

        if (b.summary.isNotBlank()) {
            page.addView(text("Summary", 18f, bold = true).margins(t = 14, b = 6))
            page.addView(text(b.summary, 15f).apply { setLineSpacing(0f, 1.2f) })
        } else if (b.ready) page.addView(text(
            if (Settings(this).apiKey.isBlank()) "No summary found. Add a Claude API key in Settings to look books up on the web."
            else "No summary found yet.", 14f, Ui.DIM).margins(t = 12))

        if (kid) return
        page.addView(flatButton("Correct title & series") { SeriesFix.ask(this, b) { build() } }.apply { layoutParams = Ui.wrap() }.margins(t = 18))
        val fam = Family.get(this)
        val onShelf = b.id in fam.kidBooks || b.series.isNotBlank() && b.series.trim().lowercase() in fam.kidSeries
        page.addView(text(if (onShelf) "\u2713 A kids' book" else "Not a kids' book", 14f, if (onShelf) Ui.ACCENT else Ui.DIM).margins(t = 14))
        page.addView(flatButton(if (b.id in fam.kidBooks) "Remove from kids' books" else "Mark as a kids' book") {
            Family.change(this) { f -> f.copy(kidBooks = if (b.id in f.kidBooks) f.kidBooks - b.id else f.kidBooks + b.id) }; build()
        }.apply { layoutParams = Ui.wrap() }.margins(t = 4))
        if (b.id !in fam.kidBooks && b.series.isNotBlank() && b.series.trim().lowercase() in fam.kidSeries)
            page.addView(text("On the kids' shelf because the whole series is. Press and hold the series in the library to change that.", 12f, Ui.DIM).margins(t = 2))
        if (b.ready) page.addView(flatButton("Look up details again") { lookUp(b) }.apply { layoutParams = Ui.wrap() }.margins(t = 8))
    }

    private fun lookUp(b: Book) {
        Problems.step("Look up again")
        Toast.makeText(this, "Looking up \"${b.title}\"…", Toast.LENGTH_SHORT).show()
        thread {
            val log = StringBuilder()
            try {
                Store.update(this, b.id) { it?.copy(lookedUp = false, cover = "", summary = "") }
                java.io.File(Store.folder(this, b.id), "cover.jpg").delete()
                Sync.finish(this, b.id, Settings(this)) { log.appendLine(it) }
                runOnUiThread { Toast.makeText(this, "Updated", Toast.LENGTH_SHORT).show() }
            } catch (e: Throwable) {
                runOnUiThread { Problems.show(this, "Couldn't look it up", "Book details › Look up again", e, extra = log.toString() + Lookup.lastReport) }
            }
        }
    }

    private fun askDelete(b: Book) {
        Problems.step("Delete?")
        AlertDialog.Builder(this).setTitle("Delete \"${b.title}\"")
            .setItems(arrayOf("Remove from this phone only", "Delete everywhere (phone + seedbox)")) { _, w ->
                when (w) { 0 -> phoneOnly(b); 1 -> confirmEverywhere(b) }
            }
            .setNegativeButton("Cancel", null).show()
    }

    /** Frees space here and stops this phone re-downloading it; the seedbox copy and other devices are untouched. */
    private fun phoneOnly(b: Book) {
        Problems.step("Remove from this phone")
        PlayerService.live?.let { if (it.book?.id == b.id) it.unload() }
        Store.ignore(this, b.remotePath); Store.remove(this, b.id)
        Toast.makeText(this, "Removed from this phone", Toast.LENGTH_SHORT).show(); finish()
    }

    private fun confirmEverywhere(b: Book) {
        AlertDialog.Builder(this).setTitle("Delete everywhere?")
            .setMessage("Removes \"${b.title}\" from this phone and the seedbox (${Scan.name(b.remotePath)}), and your other " +
                "devices on this profile will remove it on their next sync. This can't be undone.")
            .setPositiveButton("Delete everywhere") { _, _ -> delete(b) }
            .setNegativeButton("Cancel", null).show()
    }

    @Suppress("DEPRECATION")
    private fun delete(b: Book) {
        Problems.step("Delete")
        PlayerService.live?.let { if (it.book?.id == b.id) it.unload() }
        val wait = ProgressDialog.show(this, null, "Deleting…", true)
        thread {
            val log = StringBuilder()
            try {
                val s = Settings(this)
                Server.open(s.host, s.port, s.user, s.password, s.hostKey, { s.hostKey = it }).use { server ->
                    log.appendLine("connected")
                    // Take its torrent out of rTorrent first, so rTorrent doesn't complain about missing files.
                    runCatching {
                        RTorrent.connect(server, s) { log.appendLine(it) }?.let { rt ->
                            val abs = server.absolute(b.remotePath)
                            val t = rt.list().firstOrNull { it.hash == b.torrent || Sync.matches(abs, it) }
                            if (t != null) { rt.remove(t.hash); log.appendLine("took ${t.name} out of rTorrent") }
                        }
                    }.onFailure { log.appendLine("rTorrent: ${it.message}") }
                    if (b.remoteIsDir) server.delete(b.remotePath)
                    else b.files.forEach { server.delete(it.remote) }
                    log.appendLine("deleted ${b.remotePath}")
                    // rtorrent's note about the download, if it sits next to it.
                    val meta = b.remotePath + ".meta"
                    if (server.exists(meta)) { server.delete(meta); log.appendLine("deleted $meta") }
                    // Tell the other devices on this profile to remove it too.
                    runCatching { Library.tombstone(this, server, b.id) }.onFailure { log.appendLine("library: ${it.message}") }
                }
                Store.remove(this, b.id)
                runOnUiThread { wait.dismiss(); Toast.makeText(this, "Deleted", Toast.LENGTH_SHORT).show(); finish() }
            } catch (e: Throwable) {
                runOnUiThread {
                    wait.dismiss()
                    val r = Problems.report("Book › Delete \"${b.title}\" on the server", e, extra = log.toString(), likely = Sync.why(e))
                    Problems.save(this, r)
                    AlertDialog.Builder(this).setTitle("Couldn't delete it on the server")
                        .setMessage(Problems.scrub("${e.message ?: e.javaClass.simpleName}") + "\n\nLikely why: ${Sync.why(e)}\n\n" +
                            "You can delete it from this phone only; the app then won't download it again.")
                        .setPositiveButton("Delete from phone only") { _, _ ->
                            Store.ignore(this, b.remotePath); Store.remove(this, b.id); finish()
                        }
                        .setNegativeButton("Cancel", null)
                        .setNeutralButton("Copy details") { _, _ -> Problems.copy(this, r) }.show()
                }
            }
        }
    }

    companion object { const val ID = "id" }
}
