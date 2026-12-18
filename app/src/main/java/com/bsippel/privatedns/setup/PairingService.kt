package com.bsippel.privatedns.setup

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import com.bsippel.privatedns.MainActivity
import com.bsippel.privatedns.PrivateDns
import com.bsippel.privatedns.R
import io.github.muntashirakon.adb.android.AdbMdns
import java.util.concurrent.Executors

/**
 * Runs while you're in Settings during the one-time setup:
 *  1. watches for the "Pair device with pairing code" screen to open,
 *  2. pops up a notification you type the 6-digit code into,
 *  3. pairs, connects, runs `pm grant ... WRITE_SECURE_SETTINGS`,
 *  4. turns Wireless debugging back off.
 * Gives up by itself after 10 minutes.
 */
class PairingService : Service() {

    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var mdns: AdbMdns? = null
    @Volatile private var pairingPort = -1
    @Volatile private var pairingHost: String? = null
    @Volatile private var busy = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createChannels(this)
        val n = notification(getString(R.string.pair_waiting_title), getString(R.string.pair_waiting_text), false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFY_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFY_ID, n)
        }
        mdns = AdbMdns(this, AdbMdns.SERVICE_TYPE_TLS_PAIRING) { host, port ->
            main.post { onPairingScreen(host?.hostAddress, port) }
        }.also { it.start() }
        main.postDelayed({ finish(null) }, TIMEOUT_MS)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CODE -> {
                val code = RemoteInput.getResultsFromIntent(intent)
                    ?.getCharSequence(KEY_CODE)?.toString()?.filter { it.isDigit() }.orEmpty()
                pair(code, pairingHost, pairingPort)
            }
            ACTION_MANUAL -> pair(
                intent.getStringExtra(KEY_CODE).orEmpty(), null, intent.getIntExtra(EXTRA_PORT, -1))
            ACTION_CANCEL -> finish(null)
        }
        return START_NOT_STICKY
    }

    /** The pairing dialog opened (port > 0) or closed (port = -1). */
    private fun onPairingScreen(host: String?, port: Int) {
        if (busy) return
        pairingPort = port
        pairingHost = host
        if (port > 0) {
            show(getString(R.string.pair_found_title), getString(R.string.pair_found_text), askForCode = true)
        } else {
            show(getString(R.string.pair_waiting_title), getString(R.string.pair_waiting_text), askForCode = false)
        }
    }

    private fun pair(code: String, host: String?, port: Int) {
        if (busy) return
        if (code.length != 6 || port <= 0) {
            show(getString(R.string.pair_failed_title), getString(R.string.pair_bad_code), askForCode = port > 0)
            return
        }
        busy = true
        show(getString(R.string.pair_working_title), getString(R.string.pair_working_text), askForCode = false)
        worker.execute {
            val result = runCatching { grantViaAdb(code, host ?: "127.0.0.1", port) }
            main.post {
                busy = false
                result.onSuccess { finish(getString(R.string.pair_done_text)) }
                    .onFailure { e ->
                        Log.w(TAG, "Setup failed", e)
                        show(getString(R.string.pair_failed_title),
                            getString(R.string.pair_failed_text, e.message ?: e.javaClass.simpleName),
                            askForCode = pairingPort > 0)
                    }
            }
        }
    }

    /** The actual work. Runs on [worker]. */
    private fun grantViaAdb(code: String, host: String, port: Int) {
        val adb = AdbClient.get(this)
        if (!adb.pair(host, port, code)) error(getString(R.string.err_pair))
        // After pairing the phone opens a separate "connect" port; find it and log in.
        val (connectHost, connectPort) = AdbClient.discover(this, AdbMdns.SERVICE_TYPE_TLS_CONNECT, 15_000)
            ?: error(getString(R.string.err_connect_port))
        if (!adb.isConnected && !adb.connect(connectHost?.hostAddress ?: "127.0.0.1", connectPort)) {
            error(getString(R.string.err_connect))
        }
        try {
            val out = adb.shell("pm grant $packageName ${PrivateDns.PERMISSION}")
            if (!PrivateDns.canWrite(this)) error(out.ifBlank { getString(R.string.err_grant) })
            // Done with Wireless debugging: switch it off again.
            runCatching { adb.shell("settings put global adb_wifi_enabled 0") }
        } finally {
            runCatching { adb.disconnect() }
        }
    }

    private fun finish(doneText: String?) {
        main.removeCallbacksAndMessages(null)
        mdns?.stop()
        mdns = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        if (doneText != null) {
            getSystemService(NotificationManager::class.java)
                .notify(DONE_ID, notification(getString(R.string.pair_done_title), doneText, false, done = true))
            PrivateDns.refreshUi(this)
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        stopSelf()
    }

    override fun onDestroy() {
        mdns?.stop()
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun show(title: String, text: String, askForCode: Boolean) {
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFY_ID, notification(title, text, askForCode))
    }

    private fun notification(title: String, text: String, askForCode: Boolean, done: Boolean = false): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        val b = Notification.Builder(this, if (askForCode) CHANNEL_CODE else CHANNEL_STATUS)
            .setSmallIcon(R.drawable.ic_shield)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setOnlyAlertOnce(!askForCode)
            .setAutoCancel(done)
            .setOngoing(!done)
        if (askForCode) {
            val input = RemoteInput.Builder(KEY_CODE).setLabel(getString(R.string.pair_code_hint)).build()
            val reply = PendingIntent.getService(this, 1,
                Intent(this, PairingService::class.java).setAction(ACTION_CODE),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            b.addAction(Notification.Action.Builder(null, getString(R.string.pair_enter_code), reply)
                .addRemoteInput(input).build())
        }
        if (!done) {
            val cancel = PendingIntent.getService(this, 2,
                Intent(this, PairingService::class.java).setAction(ACTION_CANCEL), PendingIntent.FLAG_IMMUTABLE)
            b.addAction(Notification.Action.Builder(null, getString(R.string.pair_cancel), cancel).build())
        }
        return b.build()
    }

    companion object {
        private const val TAG = "PairingService"
        private const val NOTIFY_ID = 10
        private const val DONE_ID = 11
        private const val CHANNEL_CODE = "pair_code"
        private const val CHANNEL_STATUS = "pair_status"
        private const val TIMEOUT_MS = 10 * 60_000L
        private const val ACTION_CODE = "code"
        private const val ACTION_MANUAL = "manual"
        private const val ACTION_CANCEL = "cancel"
        private const val KEY_CODE = "code"
        private const val EXTRA_PORT = "port"

        fun start(context: Context) {
            context.startForegroundService(Intent(context, PairingService::class.java))
        }

        /** For typing the code and port into the app itself (split screen). */
        fun pairManually(context: Context, code: String, port: Int) {
            context.startForegroundService(Intent(context, PairingService::class.java)
                .setAction(ACTION_MANUAL).putExtra(KEY_CODE, code).putExtra(EXTRA_PORT, port))
        }

        private fun createChannels(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL_CODE,
                context.getString(R.string.channel_code), NotificationManager.IMPORTANCE_HIGH))
            nm.createNotificationChannel(NotificationChannel(CHANNEL_STATUS,
                context.getString(R.string.channel_status), NotificationManager.IMPORTANCE_LOW))
        }
    }
}
