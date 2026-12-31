package com.bsippel.sonos

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import kotlin.concurrent.thread

/**
 * While the phone's sound is mirrored to a speaker, this foreground service holds the screen-capture
 * grant and reads the phone's own audio playback (AudioPlaybackCapture) into [LiveAudio], which the
 * web server streams to the Sonos. Note: some apps (YouTube at times) forbid capturing their audio.
 */
class CaptureService : Service() {
    private var projection: MediaProjection? = null
    private var record: AudioRecord? = null
    @Volatile private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { stopSelf(); return START_NOT_STICKY }
        startForeground(NOTIF_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        val code = intent?.getIntExtra(EXTRA_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        @Suppress("DEPRECATION")
        val data = intent?.getParcelableExtra<Intent>(EXTRA_DATA)
        if (code != Activity.RESULT_OK || data == null) { stopSelf(); return START_NOT_STICKY }
        runCatching { startCapture(code, data) }.onFailure {
            Problems.save(this, Problems.report("Mirror phone audio", it, likely = Problems.why(it)))
            stopSelf()
        }
        return START_STICKY
    }

    private fun startCapture(code: Int, data: Intent) {
        Problems.step("Start phone-audio mirror")
        val mgr = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val proj = mgr.getMediaProjection(code, data)
        projection = proj
        proj.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stopSelf() }
        }, null)

        val config = AudioPlaybackCaptureConfiguration.Builder(proj)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(LiveAudio.RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            .build()
        val minBuf = AudioRecord.getMinBufferSize(LiveAudio.RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord.Builder()
            .setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(minBuf, 16384))
            .setAudioPlaybackCaptureConfig(config)
            .build()
        record = rec
        LiveAudio.start()
        running = true
        rec.startRecording()
        thread(isDaemon = true, name = "sonofinder-capture") {
            val buf = ByteArray(4096)
            while (running) {
                val n = rec.read(buf, 0, buf.size)
                if (n > 0) LiveAudio.offer(buf.copyOf(n)) else if (n < 0) break
            }
        }
    }

    override fun onDestroy() {
        running = false
        LiveAudio.stop()
        runCatching { record?.stop() }
        runCatching { record?.release() }
        record = null
        runCatching { projection?.stop() }
        projection = null
        super.onDestroy()
    }

    private fun notification(): Notification {
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "Playing to speaker", NotificationManager.IMPORTANCE_LOW))
        }
        val stop = PendingIntent.getService(this, 1,
            Intent(this, CaptureService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, CHANNEL)
            else @Suppress("DEPRECATION") Notification.Builder(this)
        return b.setContentTitle("SonoFinder")
            .setContentText("Playing this phone's audio on your Sonos")
            .setSmallIcon(android.R.drawable.stat_sys_headset)
            .addAction(Notification.Action.Builder(null as android.graphics.drawable.Icon?, "Stop", stop).build())
            .setOngoing(true)
            .build()
    }

    companion object {
        const val CHANNEL = "mirror"
        const val NOTIF_ID = 42
        const val ACTION_STOP = "com.bsippel.sonos.STOP"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"

        fun start(c: Context, code: Int, data: Intent) {
            val i = Intent(c, CaptureService::class.java).putExtra(EXTRA_CODE, code).putExtra(EXTRA_DATA, data)
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i) else c.startService(i)
        }

        fun stop(c: Context) = c.startService(Intent(c, CaptureService::class.java).setAction(ACTION_STOP))
    }
}
