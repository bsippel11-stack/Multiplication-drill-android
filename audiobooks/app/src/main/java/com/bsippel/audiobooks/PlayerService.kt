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
import androidx.media3.session.MediaSessionService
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

class PlayerService : MediaSessionService() {

    lateinit var player: ExoPlayer
        private set
    private var session: MediaSession? = null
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
        player = ExoPlayer.Builder(this)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .setSeekBackIncrementMs(SKIP_MS).setSeekForwardIncrementMs(SKIP_MS)
            .build()
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                save()
                if (isPlaying) { autoSleep(); main.removeCallbacks(tick); main.postDelayed(tick, TICK_MS) }
                changed()
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_ENDED) finished()
                changed()
            }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { save(); changed() }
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
        session = MediaSession.Builder(this, player).setSessionActivity(open)
            .setMediaButtonPreferences(LOCK_SCREEN_BUTTONS)
            .setCallback(object : MediaSession.Callback {
                // Lock screen and notification: back 15 s · play/pause · ahead 15 s (no previous/next track).
                override fun onConnect(s: MediaSession, c: MediaSession.ControllerInfo): MediaSession.ConnectionResult =
                    MediaSession.ConnectionResult.AcceptedResultBuilder(s)
                        .setAvailablePlayerCommands(lockScreenCommands(MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS))
                        .setAvailableSessionCommands(MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                            .add(BACK_15).add(AHEAD_15).build())
                        .setMediaButtonPreferences(LOCK_SCREEN_BUTTONS)
                        .build()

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
            })
            .build().also { addSession(it) }
        // Picks up where you were (paused) so the widget and play button work straight away.
        Settings(this).current.takeIf { it.isNotBlank() }?.let { Store.get(this, it) }?.takeIf { it.ready }?.let { load(it, play = false) }
    }

    override fun onBind(intent: Intent?): IBinder? =
        if (intent?.action == LOCAL) Local() else super.onBind(intent)

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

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
        val dir = Store.folder(this, b.id)
        val art = b.cover.takeIf { it.isNotBlank() && File(it).exists() }?.let { Uri.fromFile(File(it)) }
        val items = b.files.mapIndexed { i, f ->
            MediaItem.Builder().setMediaId("${b.id}/$i").setUri(Uri.fromFile(File(dir, f.local)))
                .setMediaMetadata(MediaMetadata.Builder().setTitle(b.title).setArtist(b.author).setAlbumTitle(b.seriesLine.ifBlank { b.title })
                    .setArtworkUri(art).setIsPlayable(true).setIsBrowsable(false).build())
                .build()
        }
        book = b
        Settings(this).current = b.id
        val start = if (b.finished) 0 else b.positionMs
        val (file, at) = b.locate(start)
        player.setMediaItems(items, file, at)
        player.prepare()
        if (play) play()
        changed()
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
        val (file, at) = b.locate(ms.coerceIn(0, b.durationMs.coerceAtLeast(1) - 1))
        player.seekTo(file, at)
        save(); changed()
    }

    fun skip(ms: Long) = seekGlobal(position + ms)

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
    private val tick = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            if (now - lastSave >= SAVE_MS) { lastSave = now; save() }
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
        /** The running service, if any (same process). */
        @Volatile var live: PlayerService? = null
            private set
    }
}
