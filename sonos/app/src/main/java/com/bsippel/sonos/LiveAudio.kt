package com.bsippel.sonos

import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * The hand-off between the capture service (which reads the phone's playing audio) and the web
 * server's /live.wav handler (which the Sonos is pulling). The service offers PCM chunks; the
 * handler takes them. One speaker consumes at a time.
 */
object LiveAudio {
    const val RATE = 44100
    const val CHANNELS = 2
    const val BITS = 16

    @Volatile var active = false
        private set

    private val queue = LinkedBlockingQueue<ByteArray>(96)

    fun start() { queue.clear(); active = true }

    fun stop() { active = false; queue.clear() }

    /** Called from the capture loop. Drops the oldest chunk if the speaker is falling behind. */
    fun offer(chunk: ByteArray) {
        if (!active) return
        if (!queue.offer(chunk)) { queue.poll(); queue.offer(chunk) }
    }

    /** Blocks up to [timeoutMs] for the next chunk; null when the stream is idle or has ended. */
    fun take(timeoutMs: Long): ByteArray? =
        if (!active) null else queue.poll(timeoutMs, TimeUnit.MILLISECONDS)
}
