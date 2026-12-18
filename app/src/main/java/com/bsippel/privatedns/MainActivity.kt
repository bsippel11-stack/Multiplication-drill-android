package com.bsippel.privatedns

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import com.bsippel.privatedns.setup.PairingService

/**
 * Before setup: walks you through letting the app give itself permission.
 * After setup: switch on/off and pick the DNS server.
 */
class MainActivity : Activity() {

    private val samsung = Build.MANUFACTURER.equals("samsung", ignoreCase = true)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        DnsWatchJob.schedule(this)

        findViewById<Button>(R.id.toggle).setOnClickListener {
            if (!PrivateDns.toggle(this)) {
                val msg = if (PrivateDns.hostname(this).isEmpty()) R.string.main_server_needed else R.string.main_failed
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
            }
            refresh()
        }
        findViewById<Button>(R.id.save).setOnClickListener {
            val host = findViewById<EditText>(R.id.server).text.toString().trim()
                .removePrefix("https://").removePrefix("tls://").trimEnd('/')
            val ok = host.contains('.') && PrivateDns.setHostname(this, host)
            Toast.makeText(this, if (ok) R.string.main_saved else R.string.main_failed, Toast.LENGTH_LONG).show()
            refresh()
        }

        findViewById<TextView>(R.id.dev_text).setText(
            if (samsung) R.string.step_dev_text_samsung else R.string.step_dev_text)
        findViewById<Button>(R.id.dev_button).setOnClickListener {
            open(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))
        }
        findViewById<Button>(R.id.notif_button).setOnClickListener {
            if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        findViewById<Button>(R.id.go_button).setOnClickListener {
            PairingService.start(this)
            // Developer options, scrolled to the Wireless debugging switch.
            val args = Bundle().apply { putString(":settings:fragment_args_key", "toggle_adb_wireless") }
            open(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                .putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
                .putExtra(":settings:show_fragment_args", args))
        }
        findViewById<Button>(R.id.manual_button).setOnClickListener {
            val code = findViewById<EditText>(R.id.manual_code).text.toString()
            val port = findViewById<EditText>(R.id.manual_port).text.toString().toIntOrNull() ?: -1
            PairingService.pairManually(this, code, port)
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) =
        refresh()

    private fun refresh() {
        val ready = PrivateDns.canWrite(this)
        findViewById<View>(R.id.ready_section).visibility = if (ready) View.VISIBLE else View.GONE
        findViewById<View>(R.id.setup_section).visibility = if (ready) View.GONE else View.VISIBLE

        if (ready) {
            val on = PrivateDns.state(this) == PrivateDns.State.ON
            findViewById<TextView>(R.id.status).text =
                getString(R.string.main_status, PrivateDns.statusLabel(this))
            findViewById<Button>(R.id.toggle).setText(if (on) R.string.main_turn_off else R.string.main_turn_on)
            val server = findViewById<EditText>(R.id.server)
            if (server.text.isEmpty()) server.setText(PrivateDns.hostname(this))
            return
        }

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            findViewById<TextView>(R.id.setup_intro).setText(R.string.setup_too_old)
            findViewById<View>(R.id.steps).visibility = View.GONE
            return
        }
        val devOn = Settings.Global.getInt(contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1
        val notifOn = Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        setState(R.id.dev_state, devOn)
        setState(R.id.notif_state, notifOn)
        setState(R.id.wifi_state, onWifi())
        findViewById<View>(R.id.notif_step).visibility = if (Build.VERSION.SDK_INT >= 33) View.VISIBLE else View.GONE
        findViewById<Button>(R.id.notif_button).isEnabled = !notifOn
        findViewById<Button>(R.id.go_button).isEnabled = devOn && notifOn
    }

    private fun setState(id: Int, done: Boolean) = findViewById<TextView>(id).apply {
        setText(if (done) R.string.step_done else R.string.step_todo)
        setTextColor(if (done) Color.rgb(0x2E, 0x9D, 0x4F) else Color.rgb(0xC6, 0x5A, 0x00))
    }

    private fun onWifi(): Boolean {
        val cm = getSystemService(ConnectivityManager::class.java)
        return cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }

    private fun open(intent: Intent) {
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }
}
