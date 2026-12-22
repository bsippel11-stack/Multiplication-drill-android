package com.bsippel.audiobooks

import android.app.Activity
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.res.ColorStateList
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import com.bsippel.audiobooks.Ui.choices
import com.bsippel.audiobooks.Ui.column
import com.bsippel.audiobooks.Ui.dark
import com.bsippel.audiobooks.Ui.dp
import com.bsippel.audiobooks.Ui.flatButton
import com.bsippel.audiobooks.Ui.margins
import com.bsippel.audiobooks.Ui.row
import com.bsippel.audiobooks.Ui.text

/**
 * Listening: cover, chapter, author, the chapter's progress bar with time gone and left, then
 * previous chapter · back 15 s · play/pause · ahead 15 s · next chapter, and speed · sleep timer · chapters.
 * Tap the moon to start the sleep timer (tap again to stop it); press and hold it to set the length
 * and the automatic hours.
 */
class PlayerActivity : Activity() {
    private var svc: PlayerService? = null
    private val main = Handler(Looper.getMainLooper())
    private var pendingBook: String? = null
    private var pendingDo: String? = null

    private lateinit var cover: ImageView
    private lateinit var chapterTitle: TextView
    private lateinit var author: TextView
    private lateinit var bar: SeekBar
    private lateinit var gone: TextView
    private lateinit var left: TextView
    private lateinit var bookLeft: TextView
    private lateinit var playBtn: ImageButton
    private lateinit var speedBtn: TextView
    private lateinit var moonBtn: TextView
    private lateinit var errorLine: TextView
    private var dragging = false
    private var shownCover = ""

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val s = (binder as? PlayerService.Local)?.service ?: return
            svc = s
            s.listen(onChange)
            act()
            show()
        }
        override fun onServiceDisconnected(name: ComponentName?) { svc = null }
    }
    private val onChange: () -> Unit = { main.post { show() } }
    private val ticker = object : Runnable { override fun run() { show(); main.postDelayed(this, 500) } }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Problems.install(this)
        Problems.step("Player")
        dark()
        build()
        take(intent)
        val i = Intent(this, PlayerService::class.java)
        runCatching { startService(i) }
        bindService(Intent(this, PlayerService::class.java).setAction(PlayerService.LOCAL), conn, Context.BIND_AUTO_CREATE)
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); take(intent); if (svc != null) act() }

    override fun onResume() { super.onResume(); main.post(ticker) }
    override fun onPause() { super.onPause(); main.removeCallbacks(ticker) }

    override fun onDestroy() {
        svc?.unlisten(onChange)
        runCatching { unbindService(conn) }
        super.onDestroy()
    }

    /** What the widget or library asked for (play, pause, skip). */
    private fun take(i: Intent) {
        pendingBook = i.getStringExtra(BOOK) ?: pendingBook
        pendingDo = i.getStringExtra(DO)
        i.removeExtra(DO)
    }

    private fun act() {
        val s = svc ?: return
        val id = pendingBook ?: Settings(this).current.takeIf { it.isNotBlank() }
        val b = id?.let { Store.get(this, it) }
        val what = pendingDo
        pendingDo = null
        if (b != null && b.ready) {
            val play = what == PLAY || what == TOGGLE && !(s.book?.id == b.id && s.player.isPlaying)
            if (s.book?.id != b.id) s.load(b, play = false)
            Problems.step("Player: $what")
            when (what) {
                PLAY -> s.play()
                PAUSE -> s.player.pause()
                TOGGLE -> if (play) s.play() else s.player.pause()
                BACK -> s.skip(-PlayerService.SKIP_MS)
                FORWARD -> s.skip(PlayerService.SKIP_MS)
            }
        } else if (b == null && s.book == null) finish()
    }

    // ---------- the screen ----------

    private fun icon(res: Int, sizeDp: Int, onClick: () -> Unit) = ImageButton(this).apply {
        setImageResource(res); imageTintList = ColorStateList.valueOf(Ui.TEXT)
        background = null; scaleType = ImageView.ScaleType.FIT_CENTER
        setPadding(dp(6), dp(6), dp(6), dp(6))
        layoutParams = LinearLayout.LayoutParams(0, dp(sizeDp), 1f)
        setOnClickListener { onClick() }
    }

    private fun build() {
        val page = column(20).apply { gravity = Gravity.CENTER_HORIZONTAL }
        val top = row()
        top.addView(text("⌄", 28f, Ui.DIM).apply { setPadding(dp(4), 0, dp(16), 0); setOnClickListener { finish() } })
        top.addView(View(this), android.widget.LinearLayout.LayoutParams(0, 1, 1f))
        top.addView(text("Library", 15f, Ui.DIM).apply {
            setOnClickListener { startActivity(Intent(this@PlayerActivity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)); finish() }
        })
        page.addView(top, Ui.full())
        // Spaces that share out the room left on the screen, so the player fills it evenly (no gap at the bottom).
        fun gap(w: Float = 1f) = page.addView(View(this), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, w))
        gap(0.6f)

        cover = ImageView(this).apply {
            adjustViewBounds = true; scaleType = ImageView.ScaleType.FIT_CENTER
            clipToOutline = true; background = Ui.round(Ui.CARD, dp(14).toFloat())
            setOnClickListener { svc?.book?.let { startActivity(Intent(this@PlayerActivity, BookActivity::class.java).putExtra(BookActivity.ID, it.id)) } }
        }
        // As wide as the screen allows (336 dp on the S24 Ultra), up to 360 dp.
        val side = dp((resources.configuration.screenWidthDp - 48).coerceIn(220, 360))
        page.addView(cover, LinearLayout.LayoutParams(side, side).apply { topMargin = dp(6) })
        gap()

        chapterTitle = text("", 20f, bold = true).apply { gravity = Gravity.CENTER; maxLines = 2 }
        page.addView(chapterTitle.margins(t = 8))
        author = text("", 15f, Ui.DIM).apply { gravity = Gravity.CENTER; maxLines = 1 }
        page.addView(author.margins(t = 4))
        gap()

        bar = SeekBar(this).apply {
            progressTintList = ColorStateList.valueOf(Ui.ACCENT); thumbTintList = ColorStateList.valueOf(Ui.ACCENT)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) chapterTimes(p * 1000L)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) { dragging = true }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    dragging = false
                    val s = svc ?: return; val b = s.book ?: return
                    val (start, _) = chapterSpan(b, s.position)
                    s.seekGlobal(start + (sb?.progress ?: 0) * 1000L)
                }
            })
        }
        page.addView(bar.margins(t = 8))
        val times = row()
        gone = text("0:00", 13f, Ui.DIM)
        left = text("-0:00", 13f, Ui.DIM)
        times.addView(gone); times.addView(View(this), android.widget.LinearLayout.LayoutParams(0, 1, 1f)); times.addView(left)
        page.addView(times, Ui.full())
        bookLeft = text("", 13f, Ui.DIM).apply { gravity = Gravity.CENTER }
        page.addView(bookLeft.margins(t = 2))
        gap()

        val controls = row().apply { gravity = Gravity.CENTER }
        controls.addView(icon(androidx.media3.session.R.drawable.media3_icon_previous, 48) { svc?.chapter(-1) })
        controls.addView(icon(androidx.media3.session.R.drawable.media3_icon_skip_back_15, 56) { svc?.skip(-PlayerService.SKIP_MS) })
        playBtn = icon(androidx.media3.session.R.drawable.media3_icon_play, 84) { svc?.toggle() }.apply {
            imageTintList = ColorStateList.valueOf(Ui.BG)
            background = Ui.round(Ui.TEXT, dp(42).toFloat()); setPadding(dp(18), dp(18), dp(18), dp(18))
            layoutParams = LinearLayout.LayoutParams(dp(84), dp(84)).apply { leftMargin = dp(10); rightMargin = dp(10) }
        }
        controls.addView(playBtn)
        controls.addView(icon(androidx.media3.session.R.drawable.media3_icon_skip_forward_15, 56) { svc?.skip(PlayerService.SKIP_MS) })
        controls.addView(icon(androidx.media3.session.R.drawable.media3_icon_next, 48) { svc?.chapter(1) })
        page.addView(controls.margins(t = 8), Ui.full())
        gap()

        val bottom = row().apply { gravity = Gravity.CENTER }
        speedBtn = text("1.0×", 17f, bold = true).apply { gravity = Gravity.CENTER; setPadding(0, dp(12), 0, dp(12)); setOnClickListener { askSpeed() } }
        moonBtn = text("☾", 22f).apply {
            gravity = Gravity.CENTER; setPadding(0, dp(8), 0, dp(8))
            setOnClickListener { Problems.step("Sleep timer tap"); svc?.toggleSleep() }
            setOnLongClickListener { askSleep(); true }
        }
        val chaptersBtn = text("☰", 22f).apply { gravity = Gravity.CENTER; setPadding(0, dp(8), 0, dp(8)); setOnClickListener { askChapter() } }
        bottom.addView(speedBtn, Ui.weight()); bottom.addView(moonBtn, Ui.weight()); bottom.addView(chaptersBtn, Ui.weight())
        page.addView(bottom, Ui.full())
        val labels = row()
        listOf("Speed", "Sleep timer", "Chapters").forEach { labels.addView(text(it, 12f, Ui.DIM).apply { gravity = Gravity.CENTER }, Ui.weight()) }
        page.addView(labels, Ui.full())
        gap(0.6f)

        errorLine = text("", 14f, Ui.RED).apply { gravity = Gravity.CENTER; visibility = View.GONE }
        page.addView(errorLine.margins(t = 12))
        setContentView(ScrollView(this).apply { addView(page); isFillViewport = true })
    }

    /** (start, end) of the chapter at [pos], or the whole book if it has none. */
    private fun chapterSpan(b: Book, pos: Long): Pair<Long, Long> {
        val i = b.chapterAt(pos)
        return if (i < 0) 0L to b.durationMs else b.chapters[i].startMs to b.chapterEnd(i)
    }

    private fun chapterTimes(intoChapter: Long) {
        val s = svc ?: return; val b = s.book ?: return
        val (start, end) = chapterSpan(b, s.position)
        val speed = s.player.playbackParameters.speed.coerceAtLeast(0.1f)
        gone.text = Ui.clock(intoChapter)
        left.text = "-" + Ui.clock(((end - start - intoChapter) / speed).toLong())
    }

    private fun show() {
        val s = svc
        val b = s?.book ?: (pendingBook ?: Settings(this).current).takeIf { it.isNotBlank() }?.let { Store.get(this, it) } ?: return
        if (s?.book == null) { preview(b); return }
        if (shownCover != b.cover + b.id) {
            shownCover = b.cover + b.id
            val bmp = Ui.cover(b.cover, dp(600))
            if (bmp != null) cover.setImageBitmap(bmp) else cover.setImageDrawable(null)
        }
        val pos = s.position
        val i = b.chapterAt(pos)
        chapterTitle.text = if (i >= 0) b.chapters[i].title.ifBlank { "Chapter ${i + 1}" } else b.title
        author.text = listOf(b.author, if (i >= 0) b.title else "").filter { it.isNotBlank() }.joinToString(" · ")
        val (start, end) = chapterSpan(b, pos)
        if (!dragging) {
            bar.max = ((end - start) / 1000).toInt().coerceAtLeast(1)
            bar.progress = ((pos - start) / 1000).toInt()
            chapterTimes(pos - start)
        }
        val speed = s.player.playbackParameters.speed.coerceAtLeast(0.1f)
        bookLeft.text = buildString {
            if (i >= 0) append("${i + 1} of ${b.chapters.size} · ")
            append(Ui.length(((b.durationMs - pos) / speed).toLong())).append(" left in the book")
        }
        playBtn.setImageResource(if (s.player.playWhenReady) androidx.media3.session.R.drawable.media3_icon_pause
            else androidx.media3.session.R.drawable.media3_icon_play)
        speedBtn.text = "%s×".format(speedLabel(speed))
        moonBtn.text = if (s.timer.running) "☾ " + Ui.clock(s.timer.leftMs) else "☾"
        moonBtn.setTextColor(if (s.timer.running) Ui.ACCENT else Ui.TEXT)
        val err = s.error
        errorLine.visibility = if (err != null) View.VISIBLE else View.GONE
        if (err != null) {
            errorLine.text = "Couldn't play this file (tap for details)"
            errorLine.setOnClickListener { Problems.show(this, "Couldn't play", "Player", err) }
        }
    }

    /** Before the player is ready: the book's cover, chapter and place from the library. */
    private fun preview(b: Book) {
        if (shownCover != b.cover + b.id) {
            shownCover = b.cover + b.id
            Ui.cover(b.cover, dp(600))?.let { cover.setImageBitmap(it) }
        }
        val pos = if (b.finished) 0 else b.positionMs
        val i = b.chapterAt(pos)
        chapterTitle.text = if (i >= 0) b.chapters[i].title.ifBlank { "Chapter ${i + 1}" } else b.title
        author.text = listOf(b.author, if (i >= 0) b.title else "").filter { it.isNotBlank() }.joinToString(" · ")
        val (start, end) = chapterSpan(b, pos)
        bar.max = ((end - start) / 1000).toInt().coerceAtLeast(1)
        bar.progress = ((pos - start) / 1000).toInt()
        gone.text = Ui.clock(pos - start); left.text = "-" + Ui.clock(end - pos)
        bookLeft.text = Ui.length(b.durationMs - pos) + " left in the book"
    }

    private fun speedLabel(x: Float) = if (x * 10 % 1f == 0f) "%.1f".format(x) else "%.2f".format(x)

    private fun askSpeed() {
        val s = svc ?: return
        val choices = floatArrayOf(0.8f, 0.9f, 1.0f, 1.1f, 1.2f, 1.25f, 1.3f, 1.4f, 1.5f, 1.75f, 2.0f, 2.5f)
        val cur = s.player.playbackParameters.speed
        AlertDialog.Builder(this).setTitle("Speed")
            .setSingleChoiceItems(choices.map { speedLabel(it) + "×" }.toTypedArray(), choices.indexOfFirst { kotlin.math.abs(it - cur) < 0.01f }) { d, w ->
                s.setSpeed(choices[w]); d.dismiss()
            }.show()
    }

    /** The chapter list: one line each, its length on the right, the one playing in orange. */
    private fun askChapter() {
        val s = svc ?: return; val b = s.book ?: return
        if (b.chapters.isEmpty()) { AlertDialog.Builder(this).setMessage("This book has no chapters.").setPositiveButton("OK", null).show(); return }
        val now = b.chapterAt(s.position)
        val adapter = object : android.widget.BaseAdapter() {
            override fun getCount() = b.chapters.size
            override fun getItem(i: Int) = b.chapters[i]
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, old: View?, parent: android.view.ViewGroup?): View {
                val r = row().apply { setPadding(dp(20), dp(11), dp(20), dp(11)) }
                val c = b.chapters[i]
                val color = if (i == now) Ui.ACCENT else Ui.TEXT
                r.addView(text(c.title.ifBlank { "Chapter ${i + 1}" }, 14f, color, bold = i == now).apply {
                    maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                }, Ui.weight())
                r.addView(text(Ui.clock(b.chapterEnd(i) - c.startMs), 13f, if (i == now) Ui.ACCENT else Ui.DIM).apply {
                    setPadding(dp(12), 0, 0, 0)
                })
                return r
            }
        }
        val d = AlertDialog.Builder(this).setTitle("Chapters · ${b.chapters.size}")
            .setAdapter(adapter) { d, w -> s.seekGlobal(b.chapters[w].startMs); d.dismiss() }
            .setNegativeButton("Close", null).create()
        d.setOnShowListener { d.listView?.setSelection((now - 3).coerceAtLeast(0)) }
        d.show()
    }

    /** Press and hold the moon: the timer's length, and the hours it starts by itself. */
    private fun askSleep() {
        Problems.step("Sleep timer settings")
        val st = Settings(this)
        val box = column(20)
        val lengths = intArrayOf(5, 10, 15, 20, 30, 45, 60, 90, 120)
        var pick = st.sleepMinutes
        box.addView(text("Length", 15f, Ui.DIM))
        val lenRow = android.widget.Spinner(this)
        choices(lenRow, lengths.map { "$it minutes" })
        lenRow.setSelection(lengths.indexOfFirst { it >= pick }.coerceAtLeast(0))
        lenRow.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long) { pick = lengths[pos] }
            override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
        }
        box.addView(lenRow.margins(b = 16))
        val auto = Switch(this).apply { text = "Start it automatically at night"; isChecked = st.autoSleep; setTextColor(Ui.TEXT) }
        box.addView(auto)
        var from = st.autoFrom; var to = st.autoTo
        val fromBtn = flatButton("From ${SleepTimer.clock(from)}") {}
        val toBtn = flatButton("Until ${SleepTimer.clock(to)}") {}
        fromBtn.setOnClickListener {
            TimePickerDialog(this, { _, h, m -> from = h * 60 + m; fromBtn.text = "From ${SleepTimer.clock(from)}" }, from / 60, from % 60, false).show()
        }
        toBtn.setOnClickListener {
            TimePickerDialog(this, { _, h, m -> to = h * 60 + m; toBtn.text = "Until ${SleepTimer.clock(to)}" }, to / 60, to % 60, false).show()
        }
        val times = row()
        times.addView(fromBtn, Ui.weight()); times.addView(toBtn, Ui.weight().apply { leftMargin = dp(8) })
        box.addView(times.margins(t = 8))
        box.addView(text("Between these times the timer starts by itself when you press play. Otherwise tap the moon to start it. " +
            "Flip the phone over to start it again; the last 30 seconds fade out.", 13f, Ui.DIM).margins(t = 10))
        AlertDialog.Builder(this).setTitle("Sleep timer").setView(box)
            .setPositiveButton("Start now") { _, _ ->
                save(st, pick, auto.isChecked, from, to); svc?.startSleep()
            }
            .setNeutralButton("Save") { _, _ -> save(st, pick, auto.isChecked, from, to) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun save(st: Settings, minutes: Int, auto: Boolean, from: Int, to: Int) {
        st.sleepMinutes = minutes; st.autoSleep = auto; st.autoFrom = from; st.autoTo = to
    }

    companion object {
        const val BOOK = "book"
        const val DO = "do"
        const val PLAY = "play"
        const val PAUSE = "pause"
        const val TOGGLE = "toggle"
        const val BACK = "back"
        const val FORWARD = "forward"
    }
}
