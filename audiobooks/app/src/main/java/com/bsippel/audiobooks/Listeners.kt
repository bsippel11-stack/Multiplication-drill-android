package com.bsippel.audiobooks

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.EditText
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.lang.ref.WeakReference
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * The family (shared by every device of one profile, kept on the seedbox): who listens, which listeners are kids,
 * the parent PIN, and the books / series on the kids' shelf. The newest copy wins.
 */
data class Family(
    val listeners: List<String>,
    val kids: Set<String> = emptySet(),
    val pinHash: String = "",
    val kidBooks: Set<String> = emptySet(),
    val kidSeries: Set<String> = emptySet(),
    val updated: Long = 0,
) {
    fun isKid(name: String) = name in kids
    fun forKids(b: Book) = b.id in kidBooks || b.series.isNotBlank() && b.series.trim().lowercase() in kidSeries
    fun pinOk(pin: String) = pinHash.isBlank() || hash(pin) == pinHash

    fun json(): JSONObject = JSONObject().put("listeners", JSONArray(listeners)).put("kids", JSONArray(kids.toList()))
        .put("pin", pinHash).put("kidBooks", JSONArray(kidBooks.toList())).put("kidSeries", JSONArray(kidSeries.toList()))
        .put("updated", updated)

    companion object {
        private fun JSONArray?.strings() = (0 until (this?.length() ?: 0)).map { this!!.getString(it) }
        fun from(o: JSONObject) = Family(o.optJSONArray("listeners").strings(), o.optJSONArray("kids").strings().toSet(),
            o.optString("pin"), o.optJSONArray("kidBooks").strings().toSet(), o.optJSONArray("kidSeries").strings().toSet(), o.optLong("updated"))

        fun hash(pin: String) = MessageDigest.getInstance("SHA-256").digest("audiobooks-pin:$pin".toByteArray())
            .joinToString("") { "%02x".format(it) }

        fun get(c: Context): Family {
            val s = Settings(c)
            val f = c.getSharedPreferences("family", 0).getString("family", null)
                ?.let { runCatching { from(JSONObject(it)) }.getOrNull() } ?: Family(listOf(s.listener))
            return if (s.listener in f.listeners) f else f.copy(listeners = f.listeners + s.listener)
        }

        /** Saves a change made on this device (it then wins over older copies) and sends it to the seedbox. */
        fun change(c: Context, edit: (Family) -> Family) {
            put(c, edit(get(c)).copy(updated = System.currentTimeMillis()))
            ProgressSync.soon(c, force = true)
        }

        fun put(c: Context, f: Family) = c.getSharedPreferences("family", 0).edit().putString("family", f.json().toString()).apply()

        /** What the current listener may see: everything, or only the kids' shelf for a kid. */
        fun visible(c: Context, books: List<Book>): List<Book> {
            val f = get(c)
            return if (f.isKid(Settings(c).listener)) books.filter { f.forKids(it) } else books
        }

        fun kidNow(c: Context) = get(c).isKid(Settings(c).listener)
        fun show(name: String) = name.replace('_', ' ')
    }
}

/** One listener's place in one book. [at] = when it was saved (the newest wins), [dev] = on which device. */
data class Place(val pos: Long, val done: Boolean, val at: Long, val dev: String, val title: String = "") {
    fun json(): JSONObject = JSONObject().put("pos", pos).put("done", done).put("at", at).put("dev", dev).put("title", title)
    companion object { fun from(o: JSONObject) = Place(o.optLong("pos"), o.optBoolean("done"), o.optLong("at"), o.optString("dev"), o.optString("title")) }
}

/** Listeners' places in every book: switching listener, and the local copies (synced by [ProgressSync]). */
object Listeners {
    fun toJson(m: Map<String, Place>): String = JSONObject().put("books", JSONObject().apply { m.forEach { (k, v) -> put(k, v.json()) } }).toString()
    fun fromJson(t: String): Map<String, Place> = runCatching {
        val o = JSONObject(t).getJSONObject("books")
        o.keys().asSequence().associateWith { Place.from(o.getJSONObject(it)) }
    }.getOrDefault(emptyMap())

    /** Per book, the newest place. */
    fun merge(a: Map<String, Place>, b: Map<String, Place>): Map<String, Place> =
        (a.keys + b.keys).associateWith { k -> listOfNotNull(a[k], b[k]).maxBy { it.at } }

    private fun file(c: Context, name: String) = File(File(c.filesDir, "listeners").apply { mkdirs() }, "$name.json")
    fun load(c: Context, name: String): Map<String, Place> = file(c, name).takeIf { it.exists() }?.let { fromJson(it.readText()) } ?: emptyMap()
    fun save(c: Context, name: String, m: Map<String, Place>) = file(c, name).writeText(toJson(m))

    /** The current listener's places as the library holds them now. */
    fun fromStore(c: Context, old: Map<String, Place>): Map<String, Place> {
        val dev = Settings(c).deviceName
        return Store.all(c).filter { it.positionMs > 0 || it.finished || it.lastPlayed > 0 }.associate { b ->
            val was = old[b.id]
            b.id to Place(b.positionMs, b.finished, b.lastPlayed, if (was != null && was.at == b.lastPlayed) was.dev else dev, b.title)
        }
    }

    /** Keeps the library's places for the current listener (before switching, before syncing). */
    @Synchronized fun stash(c: Context): Map<String, Place> {
        val name = Settings(c).listener
        val old = load(c, name)
        val now = merge(old, fromStore(c, old))
        save(c, name, now)
        return now
    }

    /** Puts [places] into the library (the books on this device). */
    fun apply(c: Context, places: Map<String, Place>, only: Set<String>? = null) {
        Store.updateAll(c) { b ->
            if (only != null && b.id !in only) return@updateAll b
            val p = places[b.id]
            if (p == null) b.copy(positionMs = 0, finished = false, lastPlayed = 0)
            else b.copy(positionMs = p.pos, finished = p.done, lastPlayed = p.at)
        }
    }

    /** Switch to [name]: your place is kept, theirs comes in, and the player loads the book they were on. Main thread. */
    fun switchTo(c: Context, name: String) {
        val s = Settings(c)
        if (name == s.listener) { s.listenerChosen = true; return }
        Problems.step("Listener: ${s.listener} → $name")
        PlayerService.live?.let { if (it.player.isPlaying) it.player.pause(); it.save() }
        stash(c)
        s.switchListener(name)
        apply(c, load(c, name))
        PlayerService.live?.listenerChanged()
        ProgressSync.soon(c, force = true)
    }
}

/**
 * Keeps each listener's places in step across devices through the seedbox:
 * `<books folder>/.audiobooks-listeners/family.json` and `<listener>.json`.
 */
object ProgressSync {
    const val DIR = ".audiobooks-listeners"
    private val exec = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    @Volatile private var lastRun = 0L
    @Volatile var last = ""
    /** A progress push was skipped because a sync was running; do it once the sync frees the connection. */
    @Volatile private var pending = false
    /** Another device is further along in the book loaded here: asked when a screen is open. */
    @Volatile var jump: Jump? = null
    @Volatile var resumed: WeakReference<Activity>? = null
    private val declined = mutableMapOf<String, Long>()

    data class Jump(val listener: String, val bookId: String, val title: String, val place: Place, val herePos: Long)

    /** Syncs in the background (not more than every 20 s unless [force]). */
    fun soon(c: Context, force: Boolean = false) {
        val app = c.applicationContext
        val s = Settings(app)
        if (!s.serverSet) return
        // A full sync (and its downloads) is already connected and syncs progress itself — don't open another connection.
        if (Sync.isRunning()) { pending = true; return }
        val now = System.currentTimeMillis()
        if (!force && now - lastRun < 20_000) return
        lastRun = now
        exec.execute {
            runCatching { Server.open(s.host, s.port, s.user, s.password, s.hostKey, { s.hostKey = it }).use { run(app, it) } }
                .onFailure { last = s.hide("Couldn't sync listening progress: ${it.message ?: it.javaClass.simpleName}") }
        }
    }

    /** Called when a full sync finishes: push listening progress now if one was skipped during it. */
    fun afterSync(c: Context) { if (pending) { pending = false; soon(c, force = true) } }

    private fun read(server: Server, path: String): String? =
        if (server.exists(path)) server.streamFrom(path, 0).use { it.readBytes().toString(Charsets.UTF_8) } else null

    /** One sync with an open connection (also called by the regular server check). */
    fun run(c: Context, server: Server, note: (String) -> Unit = {}) = synchronized(lock) {
        val s = Settings(c)
        val dir = "${s.booksFolder}/$DIR"
        server.mkdirs(dir)

        // The family: newest copy wins.
        val local = Family.get(c)
        val remote = read(server, "$dir/family.json")?.let { runCatching { Family.from(JSONObject(it)) }.getOrNull() }
        val family = when {
            remote != null && remote.updated > local.updated -> remote.also { Family.put(c, it) }
            else -> local.also { server.upload(it.json().toString().toByteArray(), "$dir/family.json") }
        }
        // A new device that never picked a listener takes the family's first one.
        if (!s.listenerChosen && s.listener !in family.listeners && family.listeners.isNotEmpty()) {
            val first = family.listeners.first()
            main.post { Listeners.switchTo(c, first) }
            note("listener: this device joins as ${first}")
            return@synchronized
        }
        if (s.listener !in family.listeners) Family.put(c, family.copy(listeners = family.listeners + s.listener))

        // This listener's places: newest per book, from here and from the seedbox.
        val name = s.listener
        val here = Listeners.stash(c)
        val there = read(server, "$dir/$name.json")?.let { Listeners.fromJson(it) } ?: emptyMap()
        val merged = Listeners.merge(here, there)
        Listeners.save(c, name, merged)
        if (merged != there) server.upload(Listeners.toJson(merged).toByteArray(), "$dir/$name.json")

        // Bring newer places into the library; the book loaded here only after asking.
        val books = Store.all(c).associateBy { it.id }
        val live = PlayerService.live
        val loaded = live?.book?.id ?: s.current
        val newer = merged.filter { (id, p) -> books[id]?.let { p.at > it.lastPlayed } == true }
        var ask: Jump? = null
        val quiet = newer.filter { (id, p) ->
            val b = books.getValue(id)
            if (id != loaded) return@filter true
            if (live?.player?.isPlaying == true) return@filter false
            val far = kotlin.math.abs(p.pos - b.positionMs) > 30_000 || p.done != b.finished
            if (!far) return@filter true
            if (declined[id] != p.at) ask = Jump(name, id, b.title, p, b.positionMs)
            false
        }
        if (quiet.isNotEmpty()) Listeners.apply(c, merged, quiet.keys)
        note("listening progress: ${merged.size} books for $name, ${quiet.size} updated from other devices" + if (ask != null) ", asking to jump" else "")
        last = "Progress synced ${java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date())}"

        // The book you were on last moved to another one on another device: load it here (not while playing).
        val newest = merged.maxByOrNull { it.value.at }
        main.post {
            val svc = PlayerService.live
            if (svc != null && !svc.player.isPlaying && Settings(c).listener == name) {
                if (loaded in quiet.keys) Store.get(c, loaded)?.let { svc.adopt(it) }
                else if (newest != null && newest.key != loaded && newest.key in quiet.keys && ask == null)
                    Store.get(c, newest.key)?.takeIf { it.ready }?.let { Settings(c).current = it.id; svc.adopt(it) }
            }
            if (ask != null) { jump = ask; resumed?.get()?.let { askJump(it) } }
        }
    }

    /** "Kade's tablet is at 3:12:04. Jump there?" */
    fun askJump(a: Activity) {
        val j = jump ?: return
        if (a.isFinishing) return
        jump = null
        AlertDialog.Builder(a).setTitle("Pick up where you left off?")
            .setMessage("${Family.show(j.listener)} is at ${Ui.length(j.place.pos)} in \"${j.title}\" on ${j.place.dev}" +
                (if (j.place.done) " (finished)" else "") + ". Here it's at ${Ui.length(j.herePos)}.")
            .setPositiveButton("Jump there") { _, _ ->
                Problems.step("Jump to ${j.place.dev}'s place")
                Store.update(a, j.bookId) { it?.copy(positionMs = if (j.place.done) 0 else j.place.pos, finished = j.place.done, lastPlayed = j.place.at) }
                Store.get(a, j.bookId)?.let { PlayerService.live?.adopt(it) }
            }
            .setNegativeButton("Stay here") { _, _ -> declined[j.bookId] = j.place.at }
            .show()
    }

    /** Screens call this when they open and close, so a "jump?" question finds them. */
    fun shown(a: Activity) { resumed = WeakReference(a); askJump(a); soon(a) }
    fun hidden(a: Activity) { if (resumed?.get() === a) resumed = null }
}

/** The parent PIN: asked before leaving a kid listener or opening Settings on a kid's device. */
object Pin {
    fun ask(a: Activity, why: String, ok: () -> Unit) {
        val f = Family.get(a)
        if (f.pinHash.isBlank()) { ok(); return }
        val box = EditText(a).apply {
            hint = "PIN"; setTextColor(Ui.TEXT); setHintTextColor(Ui.DIM); isSingleLine = true
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }
        AlertDialog.Builder(a).setTitle("Parent PIN").setMessage(why).setView(android.widget.FrameLayout(a).apply {
            setPadding(with(Ui) { a.dp(20) }, 0, with(Ui) { a.dp(20) }, 0); addView(box)
        })
            .setPositiveButton("OK") { _, _ ->
                if (Family.get(a).pinOk(box.text.toString())) ok()
                else android.widget.Toast.makeText(a, "Wrong PIN", android.widget.Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null).show()
    }

    /** Set or change the PIN (4 or more digits); blank removes it. */
    fun set(a: Activity, done: () -> Unit) {
        val box = EditText(a).apply {
            hint = "New PIN (4+ digits)"; setTextColor(Ui.TEXT); setHintTextColor(Ui.DIM); isSingleLine = true
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
        }
        AlertDialog.Builder(a).setTitle("Parent PIN")
            .setMessage("Asked before a kid listener can switch to a grown-up's, or open Settings. Works on all your devices. Leave blank for no PIN.")
            .setView(android.widget.FrameLayout(a).apply { setPadding(with(Ui) { a.dp(20) }, 0, with(Ui) { a.dp(20) }, 0); addView(box) })
            .setPositiveButton("Save") { _, _ ->
                val pin = box.text.toString().trim()
                if (pin.isNotEmpty() && pin.length < 4) { android.widget.Toast.makeText(a, "Use 4 or more digits", android.widget.Toast.LENGTH_SHORT).show(); return@setPositiveButton }
                Family.change(a) { it.copy(pinHash = if (pin.isEmpty()) "" else Family.hash(pin)) }
                done()
            }
            .setNegativeButton("Cancel", null).show()
    }
}

/** The "🎧 Brett ▾" button on the library: switch listener, add one. */
object ListenerPicker {
    fun show(a: Activity, done: () -> Unit) {
        val s = Settings(a)
        if (s.lockedListener.isNotBlank()) {
            android.widget.Toast.makeText(a, "This device is set to ${Family.show(s.lockedListener)} (Settings › Listeners)", android.widget.Toast.LENGTH_LONG).show()
            return
        }
        val f = Family.get(a)
        val kid = f.isKid(s.listener)
        val names = f.listeners
        val labels = names.map { (if (it == s.listener) "✓  " else "     ") + Family.show(it) + if (f.isKid(it)) "  (kid)" else "" } +
            if (kid) emptyList() else listOf("+  Add a listener…")
        AlertDialog.Builder(a).setTitle("Who's listening?").setItems(labels.toTypedArray()) { _, w ->
            if (w >= names.size) { add(a, done); return@setItems }
            val to = names[w]
            if (kid && !f.isKid(to)) Pin.ask(a, "Switch to ${Family.show(to)}?") { Listeners.switchTo(a, to); done() }
            else { Listeners.switchTo(a, to); done() }
        }.show()
    }

    fun add(a: Activity, done: () -> Unit) {
        val box = EditText(a).apply { hint = "Name, e.g. Emma"; setTextColor(Ui.TEXT); setHintTextColor(Ui.DIM); isSingleLine = true
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_WORDS }
        val kid = android.widget.CheckBox(a).apply { text = "A kid (sees only the kids' shelf)"; setTextColor(Ui.TEXT) }
        val box2 = android.widget.LinearLayout(a).apply {
            orientation = android.widget.LinearLayout.VERTICAL; setPadding(with(Ui) { a.dp(20) }, 0, with(Ui) { a.dp(20) }, 0); addView(box); addView(kid)
        }
        AlertDialog.Builder(a).setTitle("Add a listener").setView(box2)
            .setPositiveButton("Add") { _, _ ->
                val name = Settings.cleanProfile(box.text.toString())
                if (name.isBlank()) return@setPositiveButton
                Problems.step("Add listener $name")
                Family.change(a) { f -> f.copy(listeners = (f.listeners + name).distinct(), kids = if (kid.isChecked) f.kids + name else f.kids) }
                if (kid.isChecked && Family.get(a).pinHash.isBlank()) Pin.set(a, done) else done()
            }
            .setNegativeButton("Cancel", null).show()
    }
}
