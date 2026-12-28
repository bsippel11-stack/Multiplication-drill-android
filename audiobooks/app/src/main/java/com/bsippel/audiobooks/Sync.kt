package com.bsippel.audiobooks

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Checks the server for new books and downloads them, then reads their chapters and tags and looks up
 * the details and cover. Runs every [Settings.checkMinutes] (15 by default) while the phone has
 * internet (Wi-Fi only if set), and when you tap Sync.
 */
class SyncWorker(c: Context, p: WorkerParameters) : Worker(c, p) {
    override fun doWork(): Result {
        Problems.install(applicationContext)
        val r = Sync.run(applicationContext) { text -> runCatching { setForegroundAsync(Sync.foreground(applicationContext, text)) } }
        return if (r) Result.success() else Result.retry()
    }

    override fun getForegroundInfo(): ForegroundInfo = Sync.foreground(applicationContext, "Checking for new books…")
}

object Sync {
    private const val PERIODIC = "check-server"
    private const val NOW = "check-server-now"
    private const val SOON = "check-server-soon"
    private const val CHANNEL = "sync"
    private const val NOTE_ID = 7

    /** What the sync is doing now, for the library screen ("" when idle). */
    @Volatile var status = ""
    /** The last sync's outcome ("Checked 3:15 PM · 2 new books"). */
    @Volatile var last = ""
    /** The last sync's step log, for Copy details. */
    @Volatile var log = ""
    @Volatile var lastError: Throwable? = null
    private val running = java.util.concurrent.atomic.AtomicBoolean(false)
    /** True while a server check / download is connected (so the progress sync can piggyback instead of reconnecting). */
    fun isRunning() = running.get()
    private val statusListeners = mutableListOf<() -> Unit>()
    fun listen(l: () -> Unit) = synchronized(statusListeners) { statusListeners += l }
    fun unlisten(l: () -> Unit) = synchronized(statusListeners) { statusListeners -= l }
    private fun tell() = synchronized(statusListeners) { statusListeners.toList() }.forEach { runCatching { it() } }

    private fun constraints(s: Settings) = Constraints.Builder()
        .setRequiredNetworkType(if (s.wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED).build()

    /** Sets up (or changes) the regular check, per Settings. */
    fun schedule(c: Context) {
        val s = Settings(c)
        val wm = WorkManager.getInstance(c)
        if (s.checkMinutes <= 0 || !s.serverSet) { wm.cancelUniqueWork(PERIODIC); return }
        val req = PeriodicWorkRequestBuilder<SyncWorker>(s.checkMinutes.toLong().coerceAtLeast(15), TimeUnit.MINUTES)
            .setConstraints(constraints(s)).build()
        wm.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, req)
    }

    /** "Sync now". */
    fun now(c: Context) {
        val req = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
        WorkManager.getInstance(c).enqueueUniqueWork(NOW, ExistingWorkPolicy.KEEP, req)
    }

    fun foreground(c: Context, text: String): ForegroundInfo {
        val nm = c.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Downloading books", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(c, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Audiobooks").setContentText(text).setOngoing(true).setContentIntent(open).setSilent(true).build()
        return if (Build.VERSION.SDK_INT >= 29) ForegroundInfo(NOTE_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(NOTE_ID, n)
    }

    /** One check. Returns false when it should be tried again later (no connection). */
    fun run(c: Context, progress: (String) -> Unit = {}): Boolean {
        if (!running.compareAndSet(false, true)) return true
        val s = Settings(c)
        val t0 = System.currentTimeMillis()
        val steps = StringBuilder()
        fun note(x: String) {
            steps.append("[").append((System.currentTimeMillis() - t0) / 100 / 10.0).append("s] ").append(s.hide(x)).append('\n')
        }
        // Keeps Wi-Fi awake with the screen off while downloading (WorkManager already keeps the phone awake).
        val wifi = runCatching {
            (c.applicationContext.getSystemService(android.net.wifi.WifiManager::class.java))
                ?.createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "audiobooks:sync")
                ?.apply { setReferenceCounted(false); acquire() }
        }.getOrNull()
        fun say(raw: String) { val x = s.hide(raw); if (x == status) return; status = x; tell(); progress(x) }
        try {
            if (!s.serverSet) { last = "Set up the server in Settings"; return true }
            say(if (s.managed) "Connecting to the seedbox…" else "Connecting to ${s.host}…")
            note("connect ${s.user}@${s.host}:${s.port}, password ${s.password.length} characters, folder ${s.booksFolder}")
            Server.open(s.host, s.port, s.user, s.password, s.hostKey, { s.hostKey = it }).use { server ->
                note("connected")
                val (all, others) = listBooks(server, s, ::note)
                runCatching { ProgressSync.run(c, server, ::note) }.onFailure { note("listening progress: couldn't sync: ${it.message}") }
                val (scanFound, scanBusy) = Scan.books(s.scanFolder, all, System.currentTimeMillis() / 1000)
                // rTorrent says exactly which downloads are finished; without it, "no change for 10 minutes" decides.
                val rt = runCatching { RTorrent.connect(server, s, ::note) }.getOrNull()
                var rtProblem = ""
                val torrents = rt?.let { r -> runCatching { r.list() }.onFailure {
                    note("rTorrent: couldn't list torrents: ${it.message}")
                    rtProblem = if (it is RTorrent.WebLoginRefused) " · rTorrent refused the login (Settings › rTorrent)" else " · couldn't reach rTorrent"
                }.getOrNull() }
                if (torrents != null) note("rTorrent: ${torrents.size} torrents, ${torrents.count { !it.complete }} still downloading")
                val (found, busy) = split(scanFound, scanBusy, torrents, server::absolute)
                note("${found.size} books, ${busy.size} still downloading: ${busy.joinToString { Scan.name(it.path) }}")
                // Shared library: a book deleted on another device is removed here; a re-added book keeps its place.
                runCatching { Library.reconcile(c, server, (found + busy).map { it.id }.toSet(), ::note) }
                    .onFailure { note("library: couldn't sync deletions: ${it.message}") }
                val onSeedbox = torrents?.let { ts -> showOnSeedbox(c, s, ts.filter { t -> others.none { t.path.startsWith("$it/") || t.path == it } }, server::absolute) } ?: emptyList()
                val have = Store.all(c).associateBy { it.id }
                val ignored = Store.ignored(c)
                val todo = found.filter { f -> f.path !in ignored && (have[f.id]?.ready != true) }
                note("${todo.size} to download: ${todo.joinToString { Scan.name(it.path) }}")
                val open = { Server.open(s.host, s.port, s.user, s.password, s.hostKey, { s.hostKey = it }) }
                // Once per seedbox: find the fastest number of connections before the first big download.
                if (!s.connectionsTested && todo.isNotEmpty()) {
                    val big = todo.flatMap { it.files }.maxByOrNull { it.size }
                    if (big != null && big.size >= 2_000_000) {
                        say("Finding your fastest download speed…")
                        val speeds = runCatching { Server.benchmark(server, open, big.path, big.size, note = ::note) }.getOrDefault(emptyMap())
                        if (speeds.isNotEmpty()) { s.connections = Server.bestCount(speeds, s.connections); note("speed test: ${speeds.entries.joinToString { "${it.key}=${"%.1f".format(it.value)}MB/s" }} → ${s.connections}") }
                    }
                    s.connectionsTested = true
                }
                var added = 0
                for ((i, f) in todo.withIndex()) {
                    val label = f.guess.title.take(40)
                    val t = torrents?.firstOrNull { matches(server.absolute(f.path), it) }
                    val started = System.currentTimeMillis()
                    fetch(c, server, open, f, s, t?.hash.orEmpty()) { done -> say("Downloading ${i + 1} of ${todo.size}: $label · ${percent(done, f.size)}") }
                    val secs = ((System.currentTimeMillis() - started) / 1000).coerceAtLeast(1)
                    note("downloaded ${f.path} (${f.size} bytes in ${secs}s, ${f.size / secs / 1024} KB/s, ${s.connections} connections)")
                    say("Reading $label…")
                    finish(c, f.id, s, ::note)
                    added++
                    if (s.cleanup) runCatching { cleanUp(c, server, rt, t, f, found, s, ::note) }
                        .onFailure { note("clean-up of ${f.path} failed: ${it.javaClass.simpleName}: ${it.message}") }
                }
                last = "Checked ${java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date())}" +
                    when (added) { 0 -> " · nothing new"; 1 -> " · 1 new book"; else -> " · $added new books" } +
                    when {
                        onSeedbox.isNotEmpty() -> " · ${onSeedbox.size} downloading on the seedbox (${onSeedbox.joinToString { "${it.percent}%" }})"
                        busy.isNotEmpty() -> " · ${busy.size} still downloading on the server"
                        else -> ""
                    } + rtProblem
                // Something still downloading: look again soon, so it comes to the phone when it's done.
                if (busy.isNotEmpty() || onSeedbox.isNotEmpty()) soon(c, if (torrents != null) 3 else 10)
            }
            // Books whose details weren't found last time (e.g. no key then).
            Store.all(c).filter { it.ready && !it.lookedUp }.forEach { finish(c, it.id, s, ::note) }
            lastError = null
            return true
        } catch (e: Throwable) {
            note("error: ${e.javaClass.name}: ${e.message}")
            lastError = e
            last = s.hide("Couldn't check the server: ${e.message ?: e.javaClass.simpleName}")
            Problems.save(c, Problems.report("Checking the server for new books", e, extra = steps.toString(), likely = why(e)))
            return e is java.io.IOException || e is com.jcraft.jsch.JSchException
        } finally {
            runCatching { wifi?.release() }
            log = steps.toString()
            status = ""
            running.set(false)
            runCatching { ProgressSync.afterSync(c) }
            tell()
        }
    }

    /**
     * Times a few connection counts against the biggest book file on the seedbox and sets [Settings.connections]
     * to the fastest. Returns MB/s per count (empty if there's no file big enough to measure).
     */
    fun speedTest(c: Context, note: (String) -> Unit = {}): Map<Int, Double> {
        val s = Settings(c)
        if (!s.serverSet) return emptyMap()
        Server.open(s.host, s.port, s.user, s.password, s.hostKey, { s.hostKey = it }).use { server ->
            // Any big audio file will do to measure the pipe, so if the profile folder has none, look in the whole folder.
            var audio = server.listAll(s.scanFolder).filter { Scan.isAudio(it.path) }
            note("${audio.size} audio file(s) under ${s.scanFolder}")
            if (audio.isEmpty() && s.scanFolder.trimEnd('/') != s.folder.trimEnd('/')) {
                audio = server.listAll(s.folder).filter { Scan.isAudio(it.path) }
                note("${audio.size} audio file(s) under ${s.folder}")
            }
            val file = audio.maxByOrNull { it.size }
                ?: return emptyMap<Int, Double>().also { note("no audio file found on the seedbox to test with") }
            if (file.size < 2_000_000) return emptyMap<Int, Double>().also { note("the biggest file is only ${file.size / 1024} KB — too small to measure") }
            note("testing on ${Scan.name(file.path)} (${file.size / 1024 / 1024} MB)")
            val open = { Server.open(s.host, s.port, s.user, s.password, s.hostKey, { s.hostKey = it }) }
            val speeds = Server.benchmark(server, open, file.path, file.size, note = note)
            if (speeds.isNotEmpty()) { s.connections = Server.bestCount(speeds, s.connections); s.connectionsTested = true; note("fastest: ${s.connections} at once") }
            return speeds
        }
    }

    /** Problems.why, plus the server's own errors. */
    /**
     * After a failed Claude lookup, should the book be marked looked-up so sync stops retrying it?
     * Out of credit (and rate limits, timeouts, no internet) get better on their own, so no — the next sync tries again.
     * A genuinely malformed request (bad model, etc.) won't improve by asking again, so yes.
     */
    /** Whether a lookup uses Claude: a key is saved and the Google-Books-only test switch is off. */
    fun usesClaude(s: Settings) = s.apiKey.isNotBlank() && !s.googleOnly

    fun latchAfter(e: Throwable): Boolean {
        val m = generateSequence(e) { it.cause }.joinToString(" ") { it.message.orEmpty() }
        if ("credit balance" in m) return false
        return e is com.anthropic.errors.BadRequestException
    }

    fun why(e: Throwable): String {
        val m = generateSequence(e) { it.cause }.joinToString(" ") { it.message.orEmpty() }
        return when {
            e is Server.KeyChanged -> "The server answered with a different identity than the first time."
            "Auth fail" in m || "Auth cancel" in m || "authentication failures" in m ->
                "The server refused the username or password (Settings › Server). Check them against the Connect page " +
                    "(the username is case-sensitive; tap Show password to check for a typo)."
            "UnknownHost" in m || e is java.net.UnknownHostException -> "No internet, or the server's name is wrong (Settings › Server)."
            "timeout" in m.lowercase() -> "The server didn't answer in time: no internet, or the server is down."
            "No such file" in m -> "The server folder in Settings doesn't exist (it's usually downloads/rtorrent)."
            else -> Problems.why(e)
        }
    }

    fun percent(done: Long, of: Long) = if (of <= 0) "" else "${(done * 100 / of).coerceIn(0, 100)}%"

    /** Ready books on the phone with no summary yet (what "Look up missing details" would fetch). */
    fun missingDetails(c: Context) = Store.all(c).filter { it.ready && it.summary.isBlank() }

    /**
     * Looks up again every ready book that has no summary (Claude with your key, else Google Books), then checks the
     * server so the lookups run. Returns how many it will try.
     */
    fun lookUpMissing(c: Context): Int {
        val todo = missingDetails(c)
        Problems.step("Look up missing details: ${todo.size}")
        todo.forEach { b -> Store.update(c, b.id) { it?.copy(lookedUp = false) } }
        if (todo.isNotEmpty()) now(c)
        return todo.size
    }

    /** Downloads every file of [f]; big ones in several pieces at once (Settings › Download connections). */
    private fun fetch(c: Context, server: Server, open: () -> Server, f: Found, s: Settings, torrent: String, progress: (Long) -> Unit) {
        val dir = Store.folder(c, f.id)
        val files = f.files.mapIndexed { i, rf ->
            val ext = Scan.ext(rf.path)
            BookFile(rf.path, rf.size, if (f.files.size == 1) "book.$ext" else "%03d.%s".format(i + 1, ext))
        }
        Store.update(c, f.id) { old ->
            (old?.takeIf { it.status != Status.SERVER } ?: Book(id = f.id, remotePath = f.path, remoteIsDir = f.isDir, files = files,
                title = f.guess.title, author = f.guess.author, series = f.guess.series, seriesNumber = f.guess.number).let { fresh ->
                    // Corrections made while it was still on the seedbox carry over.
                    if (old == null) fresh else fresh.copy(
                        title = if (old.titleFixed) old.title else fresh.title, titleFixed = old.titleFixed,
                        series = if (old.seriesFixed) old.series else fresh.series,
                        seriesNumber = if (old.seriesFixed) old.seriesNumber else fresh.seriesNumber, seriesFixed = old.seriesFixed)
                })
                .copy(files = files, remotePath = f.path, remoteIsDir = f.isDir, status = Status.DOWNLOADING, torrent = torrent)
        }
        var before = 0L
        var lastSave = 0L
        for (bf in files) {
            Server.downloadParallel(server, open, bf.remote, bf.size, File(dir, bf.local), s.connections) { done ->
                val total = before + done
                progress(total)
                if (System.currentTimeMillis() - lastSave > 3000) {
                    lastSave = System.currentTimeMillis()
                    Store.update(c, f.id) { it?.copy(downloaded = total) }
                }
            }
            before += bf.size
        }
        f.picture?.let { pic -> runCatching { server.download(pic.path, pic.size, File(dir, "folder-picture.tmp")) { true } } }
        Store.update(c, f.id) { it?.copy(downloaded = before) }
    }

    /** Marks a profile's folder on the server, so other profiles' apps leave it alone. */
    const val MARKER = ".audiobooks-profile"

    /**
     * The files this app may see: its scan folder, less other profiles' folders (each holds a [MARKER]).
     * Returns them and those folders (from /), and makes and marks this profile's own folder.
     */
    fun listBooks(server: Server, s: Settings, note: (String) -> Unit): Pair<List<RemoteFile>, List<String>> {
        if (s.profile.isNotBlank()) {
            server.mkdirs(s.booksFolder)
            val mark = "${s.booksFolder}/$MARKER"
            if (!server.exists(mark)) runCatching { server.upload("Audiobooks profile: ${s.profile}\n".toByteArray(), mark) }
        }
        val all = server.listAll(s.scanFolder)
        val (files, others) = visible(all, s.profile.isNotBlank(), s.booksFolder)
        note("${files.size} files under ${s.scanFolder}" + if (others.isEmpty()) "" else ", skipping ${others.size} other profile folder(s)")
        return files to others.map { server.absolute(it) }
    }

    /** [all] less the marker files and, with a profile, the folders other profiles marked. */
    fun visible(all: List<RemoteFile>, hasProfile: Boolean, own: String): Pair<List<RemoteFile>, List<String>> {
        val marked = all.filter { Scan.name(it.path) == MARKER }.map { Scan.parent(it.path) }
        val others = if (hasProfile) marked.filter { it.trimEnd('/') != own.trimEnd('/') } else emptyList()
        return all.filter { f -> Scan.name(f.path) != MARKER && others.none { f.path.startsWith("$it/") } } to others
    }

    /** True when the book at [abs] (a path from /) is the torrent's download, or inside it, or holds it. */
    fun matches(abs: String, t: Torrent): Boolean {
        val a = abs.trimEnd('/'); val p = t.path.trimEnd('/')
        return a == p || a.startsWith("$p/") || p.startsWith("$a/")
    }

    /** Moves books between "ready" and "still downloading" by what rTorrent says; the rest keep the scan's call. */
    fun split(found: List<Found>, busy: List<Found>, torrents: List<Torrent>?, abs: (String) -> String): Pair<List<Found>, List<Found>> {
        if (torrents == null) return found to busy
        val ready = mutableListOf<Found>(); val wait = mutableListOf<Found>()
        for (f in found + busy) {
            val mine = torrents.filter { matches(abs(f.path), it) }
            when {
                mine.isEmpty() -> if (f in busy) wait += f else ready += f
                mine.all { it.complete } -> ready += f
                else -> wait += f
            }
        }
        return ready to wait
    }

    /**
     * Torrents rTorrent is still downloading into the books folder show in the library with their progress.
     * Returns them; entries for ones that finished (or went away) are taken out.
     */
    private fun showOnSeedbox(c: Context, s: Settings, torrents: List<Torrent>, abs: (String) -> String): List<Torrent> {
        val root = abs(s.scanFolder)
        val ignored = Store.ignored(c)
        val loading = torrents.filter { !it.complete && it.path.startsWith("$root/") }
        val ids = mutableSetOf<String>()
        for (t in loading) {
            val rel = s.scanFolder + t.path.removePrefix(root)
            if (rel in ignored) continue
            val id = Scan.id(rel); ids += id
            val g = Names.guess(if (Scan.isAudio(t.name)) t.name.substringBeforeLast('.') else t.name, null)
            Store.update(c, id) { old ->
                when {
                    old == null -> Book(id = id, remotePath = rel, remoteIsDir = true, files = emptyList(), title = g.title, author = g.author,
                        series = g.series, seriesNumber = g.number, status = Status.SERVER, serverPercent = t.percent, torrent = t.hash)
                    old.status == Status.SERVER -> old.copy(serverPercent = t.percent, torrent = t.hash)
                    else -> old
                }
            }
        }
        Store.all(c).filter { it.status == Status.SERVER && it.id !in ids }.forEach { Store.remove(c, it.id) }
        return loading
    }

    /**
     * The book is on the phone: take its torrent out of rTorrent and delete its files on the server.
     * A torrent holding several books goes once all of them are on the phone.
     */
    private fun cleanUp(c: Context, server: Server, rt: RTorrent?, t: Torrent?, f: Found, found: List<Found>, s: Settings, note: (String) -> Unit) {
        if (Store.get(c, f.id)?.ready != true) return
        val keep = setOf(server.absolute(s.folder), server.absolute(s.booksFolder), server.home, "/", "")
        if (t != null) {
            val others = found.filter { it.id != f.id && matches(server.absolute(it.path), t) }
            if (others.any { Store.get(c, it.id)?.ready != true }) { note("clean-up: ${t.name} waits for its other books"); return }
            if (rt != null) { rt.remove(t.hash); note("clean-up: took ${t.name} out of rTorrent") }
            if (t.path.trimEnd('/') !in keep) { server.delete(t.path); note("clean-up: deleted ${t.path}") }
        } else {
            if (server.absolute(f.path) in keep) return
            if (f.isDir) server.delete(f.path) else f.files.forEach { server.delete(it.path) }
            note("clean-up: deleted ${f.path}")
        }
        val meta = f.path + ".meta"
        if (server.exists(meta)) server.delete(meta)
    }

    /** One more check in [minutes] (a torrent is still downloading). */
    fun soon(c: Context, minutes: Long) {
        val req = OneTimeWorkRequestBuilder<SyncWorker>().setInitialDelay(minutes, TimeUnit.MINUTES)
            .setConstraints(constraints(Settings(c))).build()
        WorkManager.getInstance(c).enqueueUniqueWork(SOON, ExistingWorkPolicy.REPLACE, req)
    }

    /**
     * Sends a magnet link or a .torrent file to the seedbox. Magnet links go to rTorrent directly (or, if it
     * can't be reached, into the watch folder as a small file rTorrent reads); .torrent files go into the watch
     * folder. Returns what it did, in words.
     */
    fun add(c: Context, magnet: String?, torrent: ByteArray?, fileName: String?, note: (String) -> Unit): String {
        val s = Settings(c)
        if (!s.serverSet) throw IllegalStateException("Set up the server in Settings first.")
        note("connect ${s.user}@${s.host}:${s.port}")
        val name: String
        Server.open(s.host, s.port, s.user, s.password, s.hostKey, { s.hostKey = it }).use { server ->
            val rt = RTorrent.connect(server, s, note)
            // With a profile, the download goes into its own folder: only rTorrent's control can choose that.
            val into = if (s.profile.isNotBlank()) server.absolute(s.booksFolder).also { server.mkdirs(it) } else ""
            if (torrent != null) {
                name = Magnet.torrentName(torrent) ?: fileName?.removeSuffix(".torrent") ?: "torrent"
                val sent = into.isNotBlank() && rt != null && runCatching { rt.addTorrent(torrent, into); note("rTorrent: load.raw_start into $into") }
                    .onFailure { note("rTorrent: load.raw_start failed: ${it.message}") }.isSuccess
                if (sent) {
                } else if (s.rtWatch.isNotBlank()) {
                    val to = "${s.rtWatch}/${Magnet.safeFile(name)}.torrent"
                    server.upload(torrent, to); note("put $to")
                } else if (rt != null) { rt.addTorrent(torrent, into); note("rTorrent: load.raw_start") }
                else throw java.io.IOException("Couldn't find rTorrent's watch folder or control socket. Enter them in Settings › rTorrent.")
            } else {
                val uri = magnet ?: throw IllegalArgumentException("No magnet link")
                name = Magnet.name(uri)
                val direct = rt?.let { r -> runCatching { r.addMagnet(uri, into); note("rTorrent: load.start magnet${if (into.isBlank()) "" else " into $into"}") }
                    .onFailure { note("rTorrent: load.start failed: ${it.message}") }.isSuccess } == true
                if (!direct) {
                    if (s.rtWatch.isBlank()) throw java.io.IOException("Couldn't reach rTorrent or find its watch folder. Enter them in Settings › rTorrent.")
                    val to = "${s.rtWatch}/${Magnet.safeFile(name)}.torrent"
                    server.upload(Magnet.asTorrentFile(uri), to); note("put magnet file $to")
                }
            }
        }
        soon(c, 2)
        return name
    }

    /** Reads the downloaded files (length, chapters, tags, cover) and looks up the details. */
    fun finish(c: Context, id: String, s: Settings, note: (String) -> Unit) {
        val book = Store.get(c, id) ?: return
        val dir = Store.folder(c, id)
        val tags = book.files.map { Tags.read(File(dir, it.local)) }
        val files = book.files.zip(tags) { f, t -> f.copy(durationMs = t.durationMs.takeIf { it > 0 } ?: f.durationMs) }
        // Chapters: each file's own, placed after the files before it; a file with none is one chapter.
        val chapters = mutableListOf<Chapter>()
        var offset = 0L
        for ((i, f) in files.withIndex()) {
            val marks = Chapters.read(File(dir, f.local)).filter { it.startMs < f.durationMs || f.durationMs == 0L }
            if (marks.size > 1 || (marks.size == 1 && files.size == 1)) {
                marks.forEachIndexed { n, m -> chapters += Chapter(m.title.ifBlank { "Chapter ${chapters.size + 1}" }, offset + m.startMs) }
            } else if (files.size > 1) {
                val t = tags[i].title.takeIf { it.isNotBlank() && tags.map { x -> x.title }.distinct().size > 1 }
                chapters += Chapter(t ?: marks.firstOrNull()?.title?.ifBlank { null } ?: "Part ${i + 1}", offset)
            }
            offset += f.durationMs
        }
        note("${book.title}: ${files.size} files, ${offset / 60000} min, ${chapters.size} chapters")
        // Cover: the picture in the file, or one next to it on the server.
        val coverFile = File(dir, "cover.jpg")
        var cover = book.cover.takeIf { it.isNotBlank() && File(it).exists() }
        if (cover == null) tags.firstNotNullOfOrNull { it.picture }?.let { coverFile.writeBytes(it); cover = coverFile.absolutePath }
        val folderPic = File(dir, "folder-picture.tmp")
        if (cover == null && folderPic.length() > 1000) { folderPic.renameTo(coverFile); cover = coverFile.absolutePath }
        folderPic.delete()

        val t = tags.first()
        var b = book.copy(files = files, chapters = chapters, status = Status.READY, cover = cover.orEmpty(),
            author = book.author.ifBlank { t.artist.ifBlank { t.albumArtist } }, published = book.published.ifBlank { t.year })
        Store.put(c, b)

        if (!b.lookedUp) {
            val about = buildString {
                appendLine("Server path: ${book.remotePath}")
                if (files.size > 1) appendLine("${files.size} audio files")
                tags.firstOrNull()?.describe()?.takeIf { it.isNotBlank() }?.let { appendLine("Tags: $it") }
                appendLine("Guess from the name: title \"${book.title}\", author \"${book.author}\", series \"${book.series}\" #${book.seriesNumber}")
                appendLine("Length: ${offset / 3_600_000} h ${offset / 60_000 % 60} min")
            }
            var info: Lookup.Info? = null
            val useClaude = usesClaude(s)
            // Done for good once Claude answers; with Google Books only, one pass is all there is.
            var done = !useClaude
            if (useClaude) {
                info = runCatching { Lookup.claude(s.apiKey, s.model, about) }.onFailure {
                    note("Claude lookup failed: ${it.javaClass.simpleName}: ${it.message}")
                    Problems.save(c, Problems.report("Looking up \"${book.title}\" with Claude", it, extra = Lookup.lastReport))
                    done = latchAfter(it) // out of credit will work once you add credit, so don't latch those
                }.getOrNull()
                if (info != null) done = true
                note("Claude: ${info?.let { "${it.title} · ${it.series} #${it.seriesNumber} · ${it.published}" } ?: "nothing"}")
            }
            val g = runCatching { Lookup.googleBooks(info?.title?.ifBlank { null } ?: t.album.ifBlank { b.title }, info?.author ?: b.author) }.getOrNull()
            if (g != null) note("Google Books: ${g.title} · ${g.published}")
            fun pick(a: String?, bb: String?, keep: String) = a?.takeIf { it.isNotBlank() } ?: bb?.takeIf { it.isNotBlank() } ?: keep
            b = b.copy(
                title = if (b.titleFixed) b.title else pick(info?.title, null, b.title), author = pick(info?.author, null, b.author),
                narrator = pick(info?.narrator, null, b.narrator.ifBlank { t.composer }),
                series = if (info != null && !b.seriesFixed) info.series else b.series,
                seriesNumber = if (info != null && !b.seriesFixed) info.seriesNumber else b.seriesNumber,
                published = pick(info?.published, g?.published, b.published), publisher = pick(info?.publisher, g?.publisher, b.publisher),
                summary = pick(info?.summary, g?.summary, b.summary), lookedUp = done,
            )
            if (b.cover.isBlank()) {
                for (url in listOfNotNull(info?.coverUrl, g?.coverUrl).filter { it.isNotBlank() }) {
                    if (Lookup.saveImage(url, coverFile)) { b = b.copy(cover = coverFile.absolutePath); note("cover from $url"); break }
                }
            }
            Store.update(c, id) { cur -> cur?.let { b.copy(positionMs = it.positionMs, finished = it.finished, lastPlayed = it.lastPlayed) } }
        }
    }
}
