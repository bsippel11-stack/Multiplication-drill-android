package com.bsippel.audiobooks

/**
 * The sleep timer. It counts down only while the book plays. In the last [FADE_MS] the volume fades
 * to zero; at zero playback stops. Flipping the phone over ([reset]) starts it again from the full
 * length, at full volume.
 */
class SleepTimer {
    var lengthMs = 30 * 60_000L
        private set
    var leftMs = 0L
        private set
    var running = false
        private set

    fun start(lengthMs: Long) { this.lengthMs = lengthMs; leftMs = lengthMs; running = true }
    fun cancel() { running = false; leftMs = 0 }
    /** Flip: back to the full length. */
    fun reset() { if (running) leftMs = lengthMs }

    /** Counts down [ms] of listening. True when it just ran out (stop playback). */
    fun tick(ms: Long): Boolean {
        if (!running) return false
        leftMs -= ms
        if (leftMs <= 0) { leftMs = 0; running = false; return true }
        return false
    }

    /** Playback volume now: 1 until the last 30 seconds, then down to 0. */
    val volume: Float get() = if (!running || leftMs >= FADE_MS) 1f else (leftMs.toFloat() / FADE_MS).coerceIn(0f, 1f)

    companion object {
        const val FADE_MS = 30_000L

        /** Is [now] (minutes after midnight) between [from] and [to]? Works across midnight (9 PM–6 AM). */
        fun inWindow(now: Int, from: Int, to: Int): Boolean = when {
            from == to -> false
            from < to -> now in from until to
            else -> now >= from || now < to
        }

        fun clock(minutes: Int): String {
            val h = minutes / 60 % 24; val m = minutes % 60
            val h12 = if (h % 12 == 0) 12 else h % 12
            return "%d:%02d %s".format(h12, m, if (h < 12) "AM" else "PM")
        }
    }
}

/**
 * Tells when the phone is flipped over (screen up ↔ screen down), from the accelerometer's z value
 * (about +9.8 lying screen up, −9.8 screen down). A side must hold for [HOLD_MS] to count, so picking
 * the phone up or shaking it doesn't.
 */
class FlipDetector {
    private var side = 0           // +1 up, −1 down, 0 not known yet
    private var candidate = 0
    private var since = 0L

    /** Feed each reading. True when this reading completes a flip. */
    fun feed(z: Float, timeMs: Long): Boolean {
        val now = when { z > LIMIT -> 1; z < -LIMIT -> -1; else -> 0 }
        if (now == 0) { candidate = 0; return false }
        if (now != candidate) { candidate = now; since = timeMs; return false }
        if (timeMs - since < HOLD_MS || now == side) return false
        val flipped = side != 0
        side = now
        return flipped
    }

    companion object {
        const val LIMIT = 7f
        const val HOLD_MS = 400L
    }
}
