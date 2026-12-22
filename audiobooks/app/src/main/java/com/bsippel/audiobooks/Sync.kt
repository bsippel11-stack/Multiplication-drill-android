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
            steps.append("[").append((System.currentTimeMillis() - t0) / 100 / 10.0).append("s] ").append(x).append('\n')
        }
        // Keeps Wi-Fi awake with the screen off while downloading (WorkManager already keeps the phone awake).
        val wifi = runCatching {
            (c.applicationContext.getSystemService(android.net.wifi.WifiManager::class.java))
                ?.createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "audiobooks:sync")
                ?.apply { setReferenceCounted(false); acquire() }
        }.getOrNull()
        fun say(x: String) { if (x == status) return; status = x; tell(); progress(x) }
        try {
            if (!s.serverSet) { last = "Set up the server in Settings"; return true }
            say("Connecting to ${s.host}…")
            note("connect ${s.user}@${s.host}:${s.port}, password ${s.password.length} characters, folder ${s.folder}")
            Server.open(s.host, s.port, s.user, s.password, s.hostKey, { s.hostKey = it }).use { server ->
                note("connected")
                val all = server.listAll(s.folder)
                note("${all.size} files under ${s.folder}")
                val (found, busy) = Scan.books(s.folder, all, System.currentTimeMillis() / 1000)
                note("${found.size} books, ${busy.size} still downloading: ${busy.joinToString { Scan.name(it.path) }}")
                val have = Store.all(c).associateBy { it.id }
                val ignored = Store.ignored(c)
                val todo = found.filter { f -> f.path !in ignored && (have[f.id]?.ready != true) }
                note("${todo.size} to download: ${todo.joinToString { Scan.name(it.path) }}")
                var added = 0
                for ((i, f) in todo.withIndex()) {
                    val label = f.guess.title.take(40)
                    fetch(c, server, f, s) { done -> say("Downloading ${i + 1} of ${todo.size}: $label · ${percent(done, f.size)}") }
                    note("downloaded ${f.path} (${f.size} bytes)")
                    say("Reading $label…")
                    finish(c, f.id, s, ::note)
                    added++
                }
                last = "Checked ${java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date())}" +
                    when (added) { 0 -> " · nothing new"; 1 -> " · 1 new book"; else -> " · $added new books" } +
                    if (busy.isNotEmpty()) " · ${busy.size} still downloading on the server" else ""
            }
            // Books whose details weren't found last time (e.g. no key then).
            Store.all(c).filter { it.ready && !it.lookedUp }.forEach { finish(c, it.id, s, ::note) }
            lastError = null
            return true
        } catch (e: Throwable) {
            note("error: ${e.javaClass.name}: ${e.message}")
            lastError = e
            last = "Couldn't check the server: ${e.message ?: e.javaClass.simpleName}"
            Problems.save(c, Problems.report("Checking the server for new books", e, extra = steps.toString(), likely = why(e)))
            return e is java.io.IOException || e is com.jcraft.jsch.JSchException
        } finally {
            runCatching { wifi?.release() }
            log = steps.toString()
            status = ""
            running.set(false)
            tell()
        }
    }

    /** Problems.why, plus the server's own errors. */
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

    /** Downloads every file of [f]. */
    private fun fetch(c: Context, server: Server, f: Found, s: Settings, progress: (Long) -> Unit) {
        val dir = Store.folder(c, f.id)
        val files = f.files.mapIndexed { i, rf ->
            val ext = Scan.ext(rf.path)
            BookFile(rf.path, rf.size, if (f.files.size == 1) "book.$ext" else "%03d.%s".format(i + 1, ext))
        }
        Store.update(c, f.id) { old ->
            (old ?: Book(id = f.id, remotePath = f.path, remoteIsDir = f.isDir, files = files, title = f.guess.title,
                author = f.guess.author, series = f.guess.series, seriesNumber = f.guess.number))
                .copy(files = files, remotePath = f.path, remoteIsDir = f.isDir, status = Status.DOWNLOADING)
        }
        var before = 0L
        var lastSave = 0L
        for (bf in files) {
            server.download(bf.remote, bf.size, File(dir, bf.local)) { done ->
                val total = before + done
                progress(total)
                if (System.currentTimeMillis() - lastSave > 3000) {
                    lastSave = System.currentTimeMillis()
                    Store.update(c, f.id) { it?.copy(downloaded = total) }
                }
                true
            }
            before += bf.size
        }
        f.picture?.let { pic -> runCatching { server.download(pic.path, pic.size, File(dir, "folder-picture.tmp")) { true } } }
        Store.update(c, f.id) { it?.copy(downloaded = before) }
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
            // Done for good once Claude answers, or when there's no key (Google Books only; adding a key asks again).
            var done = s.apiKey.isBlank()
            if (s.apiKey.isNotBlank()) {
                info = runCatching { Lookup.claude(s.apiKey, s.model, about) }.onFailure {
                    note("Claude lookup failed: ${it.javaClass.simpleName}: ${it.message}")
                    Problems.save(c, Problems.report("Looking up \"${book.title}\" with Claude", it, extra = Lookup.lastReport))
                    done = it is com.anthropic.errors.BadRequestException // a bad request won't get better by asking again
                }.getOrNull()
                if (info != null) done = true
                note("Claude: ${info?.let { "${it.title} · ${it.series} #${it.seriesNumber} · ${it.published}" } ?: "nothing"}")
            }
            val g = runCatching { Lookup.googleBooks(info?.title?.ifBlank { null } ?: t.album.ifBlank { b.title }, info?.author ?: b.author) }.getOrNull()
            if (g != null) note("Google Books: ${g.title} · ${g.published}")
            fun pick(a: String?, bb: String?, keep: String) = a?.takeIf { it.isNotBlank() } ?: bb?.takeIf { it.isNotBlank() } ?: keep
            b = b.copy(
                title = pick(info?.title, null, b.title), author = pick(info?.author, null, b.author),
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
