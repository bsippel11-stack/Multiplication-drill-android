package com.bsippel.audiobooks

import android.app.PendingIntent
import android.content.Intent
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import java.io.File
import java.time.LocalTime

/**
 * Plays the book in the background (lock screen, headphones, Bluetooth buttons), saves your place
 * every few seconds and on pause, runs the sleep timer, and keeps the home-screen widget up to date.
 * The app's screens talk to it directly through [live].
 */
/** The app's own lock-screen commands: Android only puts custom buttons beside play/pause (v2.1's seek buttons didn't show). */
val BACK_15 = androidx.media3.session.SessionCommand("audiobooks.BACK_15", android.os.Bundle.EMPTY)
val AHEAD_15 = androidx.media3.session.SessionCommand("audiobooks.AHEAD_15", android.os.Bundle.EMPTY)

/** The buttons beside play/pause on the lock screen and in the notification. */
val LOCK_SCREEN_BUTTONS: List<androidx.media3.session.CommandButton> = listOf(
    androidx.media3.session.CommandButton.Builder(androidx.media3.session.CommandButton.ICON_SKIP_BACK_15)
        .setSessionCommand(BACK_15).setDisplayName("Back 15 seconds")
        .setSlots(androidx.media3.session.CommandButton.SLOT_BACK).build(),
    androidx.media3.session.CommandButton.Builder(androidx.media3.session.CommandButton.ICON_SKIP_FORWARD_15)
        .setSessionCommand(AHEAD_15).setDisplayName("Ahead 15 seconds")
        .setSlots(androidx.media3.session.CommandButton.SLOT_FORWARD).build(),
)

/** [all] without previous/next, so the lock screen puts the 15-second skips beside play/pause instead. */
fun lockScreenCommands(all: androidx.media3.common.Player.Commands): androidx.media3.common.Player.Commands =
    all.buildUpon().removeAll(
        androidx.media3.common.Player.COMMAND_SEEK_TO_PREVIOUS, androidx.media3.common.Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
        androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT, androidx.media3.common.Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
    ).build()

class PlayerService : MediaLibraryService() {

    lateinit var player: ExoPlayer
        private set
    private var session: MediaLibrarySession? = null
    private val main = Handler(Looper.getMainLooper())
    val timer = SleepTimer()
    private val flip = FlipDetector()
    private var sensors: SensorManager? = null
    /** The book loaded in the player, or null. */
    var book: Book? = null
        private set
    /** Last error playing, for the player screen. */
    var error: PlaybackException? = null
        private set

    private val listeners = mutableListOf<() -> Unit>()
    fun listen(l: () -> Unit) { listeners += l }
    fun unlisten(l: () -> Unit) { listeners -= l }
    private fun changed() { listeners.toList().forEach { runCatching { it() } }; Widget.update(this) }

    inner class Local : Binder() { val service get() = this@PlayerService }

    override fun onCreate() {
        super.onCreate()
        Problems.install(this)
        live = this
        // Some audiobooks are VBR MP3s with no seek index, so the player can't seek and skipping jumps to the start.
        // Constant-bitrate seeking gives every MP3 a seekable position (approximate, but always moves the right way).
        val extractors = androidx.media3.extractor.DefaultExtractorsFactory()
            .setMp3ExtractorFlags(androidx.media3.extractor.mp3.Mp3Extractor.FLAG_ENABLE_CONSTANT_BITRATE_SEEKING_ALWAYS)
        player = ExoPlayer.Builder(this, androidx.media3.exoplayer.source.DefaultMediaSourceFactory(this, extractors))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .setSeekBackIncrementMs(SKIP_MS).setSeekForwardIncrementMs(SKIP_MS)
            .build()
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                save()
                if (!isPlaying) ProgressSync.soon(this@PlayerService, force = true)
                if (isPlaying) { autoSleep(); main.removeCallbacks(tick); main.postDelayed(tick, TICK_MS) }
                changed()
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) learnDuration()
                if (state == Player.STATE_ENDED) finished()
                changed()
            }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { learnDuration(); save(); changed() }
            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) { saveEmbeddedCover(mediaMetadata); changed() }
            override fun onPlayerError(e: PlaybackException) {
                error = e
                Problems.save(this@PlayerService, Problems.report("Playing \"${book?.title}\"", e,
                    extra = "file: ${book?.files?.getOrNull(player.currentMediaItemIndex)?.local}"))
                changed()
            }
        })
        player.setPlaybackSpeed(Settings(this).speed)
        val open = PendingIntent.getActivity(this, 1, Intent(this, PlayerActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        session = MediaLibrarySession.Builder(this, player, object : MediaLibrarySession.Callback {
                // Lock screen and notification: back 15 s · play/pause · ahead 15 s (no previous/next track).
                override fun onConnect(s: MediaSession, c: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
                    if (c.packageName != packageName) CarLog.add(this@PlayerService, "connect ${c.packageName} (v${c.controllerVersion}, trusted ${c.isTrusted})")
                    return MediaSession.ConnectionResult.AcceptedResultBuilder(s)
                        .setAvailablePlayerCommands(lockScreenCommands(MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS))
                        .setAvailableSessionCommands(MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
                            .add(BACK_15).add(AHEAD_15).build())
                        .setMediaButtonPreferences(LOCK_SCREEN_BUTTONS)
                        .build()
                }

                override fun onCustomCommand(s: MediaSession, c: MediaSession.ControllerInfo, cmd: androidx.media3.session.SessionCommand,
                                             args: android.os.Bundle): com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.SessionResult> {
                    when (cmd.customAction) {
                        BACK_15.customAction -> skip(-SKIP_MS)
                        AHEAD_15.customAction -> skip(SKIP_MS)
                        else -> return super.onCustomCommand(s, c, cmd, args)
                    }
                    return com.google.common.util.concurrent.Futures.immediateFuture(
                        androidx.media3.session.SessionResult(androidx.media3.session.SessionResult.RESULT_SUCCESS))
                }

                // ---- Android Auto: browse the library and play a book ----
                override fun onGetLibraryRoot(s: MediaLibrarySession, c: MediaSession.ControllerInfo, p: LibraryParams?): ListenableFuture<LibraryResult<MediaItem>> {
                    CarLog.add(this@PlayerService, "library root for ${c.packageName}")
                    return Futures.immediateFuture(LibraryResult.ofItem(CarLibrary.root(), p))
                }

                override fun onGetChildren(s: MediaLibrarySession, c: MediaSession.ControllerInfo, parent: String, page: Int, size: Int,
                                           p: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
                    Problems.step("Car: browse $parent")
                    CarLog.add(this@PlayerService, "browse $parent for ${c.packageName}")
                    val all = CarLibrary.children(parent, Family.visible(this@PlayerService, Store.all(this@PlayerService)), Settings(this@PlayerService).current) { CoverProvider.uri(this@PlayerService, it) }
                        ?: return Futures.immediateFuture(LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE))
                    return Futures.immediateFuture(LibraryResult.ofItemList(paged(all, page, size), p))
                }

                override fun onGetItem(s: MediaLibrarySession, c: MediaSession.ControllerInfo, id: String): ListenableFuture<LibraryResult<MediaItem>> {
                    val b = CarLibrary.bookId(id)?.let { Store.get(this@PlayerService, it) }
                        ?: return Futures.immediateFuture(LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE))
                    return Futures.immediateFuture(LibraryResult.ofItem(CarLibrary.book(b, CoverProvider.uri(this@PlayerService, b)), null))
                }

                override fun onSearch(s: MediaLibrarySession, c: MediaSession.ControllerInfo, q: String, p: LibraryParams?): ListenableFuture<LibraryResult<Void>> {
                    s.notifySearchResultChanged(c, q, CarLibrary.search(q, Family.visible(this@PlayerService, Store.all(this@PlayerService))).size, p)
                    return Futures.immediateFuture(LibraryResult.ofVoid())
                }

                override fun onGetSearchResult(s: MediaLibrarySession, c: MediaSession.ControllerInfo, q: String, page: Int, size: Int,
                                               p: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
                    Futures.immediateFuture(LibraryResult.ofItemList(paged(CarLibrary.search(q, Family.visible(this@PlayerService, Store.all(this@PlayerService)))
                        .map { CarLibrary.book(it, CoverProvider.uri(this@PlayerService, it)) }, page, size), p))

                /** A book tapped in the car (or "play <title>" by voice): load it at your saved place. */
                override fun onSetMediaItems(s: MediaSession, c: MediaSession.ControllerInfo, items: MutableList<MediaItem>, index: Int,
                                             pos: Long): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                    val first = items.getOrNull(index.coerceAtLeast(0)) ?: items.firstOrNull()
                    val b = first?.mediaId?.let { CarLibrary.bookId(it) }?.let { Store.get(this@PlayerService, it) }
                        ?: first?.requestMetadata?.searchQuery?.let { CarLibrary.search(it, Family.visible(this@PlayerService, Store.all(this@PlayerService))).firstOrNull() }
                        ?: (if (first?.requestMetadata?.searchQuery != null) book ?: lastBook() else null)
                    if (b == null || !b.ready) return super.onSetMediaItems(s, c, items, index, pos)
                    Problems.step("Car: play \"${b.title}\"")
                    CarLog.add(this@PlayerService, "play \"${b.title}\" for ${c.packageName}")
                    return Futures.immediateFuture(queueFor(b))
                }

                /** The car's play button with nothing loaded yet: the book you were listening to. */
                override fun onPlaybackResumption(s: MediaSession, c: MediaSession.ControllerInfo): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                    val b = book ?: lastBook()
                        ?: return Futures.immediateFailedFuture(UnsupportedOperationException("No book to resume"))
                    return Futures.immediateFuture(queueFor(b))
                }
            }).setSessionActivity(open)
            .setMediaButtonPreferences(LOCK_SCREEN_BUTTONS)
            .build().also { addSession(it) }
        // Picks up where you were (paused) so the widget and play button work straight away.
        Settings(this).current.takeIf { it.isNotBlank() }?.let { Store.get(this, it) }?.takeIf { it.ready }?.let { load(it, play = false) }
    }

    override fun onBind(intent: Intent?): IBinder? =
        if (intent?.action == LOCAL) Local() else super.onBind(intent)

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    private fun lastBook(): Book? = Settings(this).current.takeIf { it.isNotBlank() }?.let { Store.get(this, it) }?.takeIf { it.ready }

    private fun <T> paged(all: List<T>, page: Int, size: Int): ImmutableList<T> {
        if (size <= 0 || size == Int.MAX_VALUE) return ImmutableList.copyOf(all)
        val from = (page.toLong() * size).coerceAtMost(all.size.toLong()).toInt()
        return ImmutableList.copyOf(all.subList(from, (from + size).coerceAtMost(all.size)))
    }

    /** [b]'s files as the player's queue, starting at your saved place; it becomes the loaded book. */
    private fun queueFor(b: Book): MediaSession.MediaItemsWithStartPosition {
        if (book?.id == b.id && player.mediaItemCount > 0) {
            save()
            return MediaSession.MediaItemsWithStartPosition(itemsFor(b), player.currentMediaItemIndex, player.currentPosition.coerceAtLeast(0))
        }
        save()
        error = null
        var fresh = b
        if (b.finished) fresh = Store.update(this, b.id) { it?.copy(finished = false, positionMs = 0) } ?: b
        book = fresh
        Settings(this).current = fresh.id
        val (file, at) = fresh.locate(fresh.positionMs)
        main.post { changed() }
        return MediaSession.MediaItemsWithStartPosition(itemsFor(fresh), file, at)
    }

    private fun itemsFor(b: Book): List<MediaItem> {
        val dir = Store.folder(this, b.id)
        val art = CoverProvider.uri(this, b) ?: b.cover.takeIf { it.isNotBlank() && File(it).exists() }?.let { Uri.fromFile(File(it)) }
        return b.files.mapIndexed { i, f ->
            MediaItem.Builder().setMediaId("${b.id}/$i").setUri(Uri.fromFile(File(dir, f.local)))
                .setMediaMetadata(MediaMetadata.Builder().setTitle(b.title).setArtist(b.author).setAlbumTitle(b.seriesLine.ifBlank { b.title })
                    .setArtworkUri(art).setIsPlayable(true).setIsBrowsable(false).setMediaType(MediaMetadata.MEDIA_TYPE_AUDIO_BOOK).build())
                .build()
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        save()
        if (!player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        save()
        main.removeCallbacksAndMessages(null)
        stopFlip()
        session?.run { player.release(); release() }
        session = null
        if (live === this) live = null
        changed()
        super.onDestroy()
    }

    // ---------- the book ----------

    /** Loads [b] at your saved place (the start, if you haven't started it or finished it). */
    fun load(b: Book, play: Boolean) {
        if (book?.id == b.id && player.mediaItemCount > 0) { if (play) play(); return }
        save()
        error = null
        val items = itemsFor(b)
        book = b
        Settings(this).current = b.id
        val start = if (b.finished) 0 else b.positionMs
        val (file, at) = b.locate(start)
        player.setMediaItems(items, file, at)
        player.prepare()
        if (play) play()
        changed()
    }

    /** Loads [b] as it is in the library now (another device's place, or another listener's), without saving over it. */
    fun adopt(b: Book) {
        if (player.isPlaying && book?.id == b.id) return
        book = null
        if (b.ready) load(b, play = false) else unload()
    }

    /** Another listener took over: their book and speed. */
    fun listenerChanged() {
        val s = Settings(this)
        timer.cancel(); stopFlip(); player.volume = 1f
        player.setPlaybackSpeed(s.speed)
        book = null
        val b = s.current.takeIf { it.isNotBlank() }?.let { Store.get(this, it) }?.takeIf { it.ready }
        if (b != null) load(b, play = false) else { player.stop(); player.clearMediaItems(); changed() }
    }

    /** Stops and forgets the book (it's being deleted). */
    fun unload() {
        save()
        player.stop(); player.clearMediaItems()
        book = null
        Settings(this).current = ""
        timer.cancel(); stopFlip(); player.volume = 1f
        changed()
    }

    fun play() {
        val b = book ?: return
        if (player.playbackState == Player.STATE_ENDED) seekGlobal(0)
        if (b.finished) Store.update(this, b.id) { it?.copy(finished = false) }?.let { book = it }
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
        player.play()
    }

    fun toggle() = if (player.isPlaying) player.pause() else play()

    /** Where you are in the whole book, ms. */
    val position: Long get() = book?.let { it.fileStart(player.currentMediaItemIndex) + player.currentPosition.coerceAtLeast(0) } ?: 0

    fun seekGlobal(ms: Long) {
        val b = book ?: return
        // Fall back to the player's real length when the book's stored duration is missing (0), so seeks aren't clamped to 0.
        val total = if (b.durationMs > 0) b.durationMs else player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: Long.MAX_VALUE
        val (file, at) = b.locate(ms.coerceIn(0, total.coerceAtLeast(1) - 1))
        player.seekTo(file, at)
        save(); changed()
    }

    /** Skip on the player's own timeline, so a book with no parsed duration still moves instead of jumping to the start. */
    fun skip(ms: Long) {
        val dur = player.duration
        val target = player.currentPosition + ms
        when {
            target < 0 -> if (player.hasPreviousMediaItem()) player.seekTo(player.previousMediaItemIndex, 0) else player.seekTo(0)
            dur != C.TIME_UNSET && dur > 0 && target > dur ->
                if (player.hasNextMediaItem()) player.seekTo(player.nextMediaItemIndex, 0) else player.seekTo(dur)
            else -> player.seekTo(target)
        }
        save(); changed()
    }

    /** The player knows the true length once a file is ready; store it so a book that parsed no duration (shows "0 s") works. */
    private fun learnDuration() {
        val b = book ?: return
        val i = player.currentMediaItemIndex
        val dur = player.duration
        if (dur == C.TIME_UNSET || dur <= 0 || i !in b.files.indices) return
        val f = b.files[i]
        if (f.durationMs <= 0L || kotlin.math.abs(f.durationMs - dur) > 2000) {
            val files = b.files.toMutableList().apply { this[i] = f.copy(durationMs = dur) }
            book = Store.update(this, b.id) { it?.copy(files = files) } ?: b
            changed()
        }
    }

    /** If a book has no saved cover, use the one embedded in the file (what the lock screen / notification already show). */
    private fun saveEmbeddedCover(md: MediaMetadata) {
        val b = book ?: return
        if (b.cover.isNotBlank() && java.io.File(b.cover).isFile) return
        val data = md.artworkData ?: return
        runCatching {
            val f = java.io.File(Store.folder(this, b.id).apply { mkdirs() }, "cover.jpg")
            f.writeBytes(data)
            book = Store.update(this, b.id) { it?.copy(cover = f.absolutePath) } ?: b
            changed()
        }
    }

    /** Next/previous chapter. Back goes to the start of this chapter first, if you're more than 3 s into it. */
    fun chapter(step: Int) {
        val b = book ?: return
        if (b.chapters.isEmpty()) { skip(step * 5 * 60_000L); return }
        val now = position
        val i = b.chapterAt(now)
        val target = when {
            step > 0 -> b.chapters.getOrNull(i + 1)?.startMs ?: return
            now - b.chapters[i].startMs > 3000 -> b.chapters[i].startMs
            else -> b.chapters.getOrNull(i - 1)?.startMs ?: 0
        }
        seekGlobal(target)
    }

    fun setSpeed(x: Float) { player.setPlaybackSpeed(x); Settings(this).speed = x; changed() }

    /** Saves your place in the book. */
    fun save() {
        val b = book ?: return
        if (player.mediaItemCount == 0 || player.playbackState == Player.STATE_IDLE && player.currentPosition == 0L) return
        val pos = position
        book = Store.update(this, b.id) { it?.copy(positionMs = pos, lastPlayed = System.currentTimeMillis()) } ?: b
    }

    private fun finished() {
        val b = book ?: return
        book = Store.update(this, b.id) { it?.copy(positionMs = 0, finished = true, lastPlayed = System.currentTimeMillis()) } ?: b
        timer.cancel(); stopFlip(); player.volume = 1f
    }

    // ---------- sleep timer ----------

    private var lastTick = 0L
    private var lastSave = 0L
    private var lastPush = System.currentTimeMillis()
    private val tick = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            if (now - lastSave >= SAVE_MS) { lastSave = now; save() }
            if (now - lastPush >= PUSH_MS) { lastPush = now; ProgressSync.soon(this@PlayerService, force = true) }
            if (player.isPlaying) {
                val ms = if (lastTick == 0L) TICK_MS else (now - lastTick).coerceIn(0, 5000)
                if (timer.tick(ms)) {
                    // Time's up: stop, back up over the part that faded out, volume back to normal.
                    player.pause()
                    player.volume = 1f
                    skip(-SleepTimer.FADE_MS)
                    stopFlip()
                } else player.volume = timer.volume
                changed()
            }
            lastTick = if (player.isPlaying) now else 0L
            if (player.isPlaying) main.postDelayed(this, TICK_MS)
        }
    }

    /** The moon: starts the timer, or stops it if it's on. */
    fun toggleSleep() {
        if (timer.running) { timer.cancel(); player.volume = 1f; stopFlip() } else startSleep()
        changed()
    }

    fun startSleep() {
        timer.start(Settings(this).sleepMinutes * 60_000L)
        player.volume = 1f
        startFlip()
        changed()
    }

    private fun autoSleep() {
        val s = Settings(this)
        if (!s.autoSleep || timer.running) return
        val t = LocalTime.now()
        if (SleepTimer.inWindow(t.hour * 60 + t.minute, s.autoFrom, s.autoTo)) startSleep()
    }

    /** Flip over: the timer starts again and the volume comes back. */
    private fun flipped() {
        if (!timer.running) return
        timer.reset()
        player.volume = 1f
        changed()
    }

    private val sensorListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) { if (flip.feed(e.values[2], System.currentTimeMillis())) main.post { flipped() } }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    private fun startFlip() {
        if (sensors != null) return
        val sm = getSystemService(SensorManager::class.java) ?: return
        val acc = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
        sm.registerListener(sensorListener, acc, SensorManager.SENSOR_DELAY_UI)
        sensors = sm
    }

    private fun stopFlip() { sensors?.unregisterListener(sensorListener); sensors = null }

    companion object {
        const val LOCAL = "com.bsippel.audiobooks.LOCAL"
        const val SKIP_MS = 15_000L
        const val TICK_MS = 1000L
        const val SAVE_MS = 5000L
        /** While playing, the listener's place goes to the seedbox this often (and whenever you pause). */
        const val PUSH_MS = 5 * 60_000L
        /** The running service, if any (same process). */
        @Volatile var live: PlayerService? = null
            private set
    }
}
