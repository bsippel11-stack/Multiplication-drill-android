package com.bsippel.netscan

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import com.bsippel.netscan.scan.Classifier
import com.bsippel.netscan.scan.Device
import com.bsippel.netscan.scan.NetEnv
import com.bsippel.netscan.scan.Report
import com.bsippel.netscan.scan.ScanResult
import com.bsippel.netscan.scan.Scanner
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.Socket

class MainActivity : Activity() {

    private val main = Handler(Looper.getMainLooper())
    private lateinit var scanButton: Button
    private lateinit var progress: ProgressBar
    private lateinit var status: TextView
    private lateinit var actions: View
    private lateinit var hideNames: CheckBox
    private lateinit var results: LinearLayout

    companion object {
        // Survives the activity being recreated (e.g. rotation) mid-scan.
        private var lastResult: ScanResult? = null
        private var scanning = false
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        scanButton = findViewById(R.id.scan)
        progress = findViewById(R.id.progress)
        status = findViewById(R.id.status)
        actions = findViewById(R.id.actions)
        hideNames = findViewById(R.id.hide_names)
        results = findViewById(R.id.results)

        hideNames.isChecked = prefs().getBoolean("hide_names", false)
        hideNames.setOnCheckedChangeListener { _, on -> prefs().edit().putBoolean("hide_names", on).apply() }
        scanButton.setOnClickListener { startScan() }
        findViewById<Button>(R.id.share).setOnClickListener { share() }
        findViewById<Button>(R.id.copy).setOnClickListener { copy() }
        lastResult?.let { show(it) }
        scanButton.isEnabled = !scanning
    }

    private fun prefs() = getSharedPreferences("netscan", Context.MODE_PRIVATE)

    private fun labels(): Map<String, String> =
        prefs().all.filterKeys { it.startsWith("label_") }
            .mapNotNull { (k, v) -> (v as? String)?.let { k.removePrefix("label_") to it } }.toMap()

    // ------------------------------------------------------------------ scan

    private fun startScan() {
        val env = wifiEnv()
        if (env == null) {
            status.text = getString(R.string.no_wifi)
            return
        }
        scanning = true
        scanButton.isEnabled = false
        progress.visibility = View.VISIBLE
        progress.progress = 0
        val wifi = applicationContext.getSystemService(WifiManager::class.java)
        val lock = wifi.createMulticastLock("netscan").apply { setReferenceCounted(false); acquire() }
        val labels = labels()

        Thread {
            val result = try {
                Scanner(env, labels).run { msg, pct -> main.post { status.text = msg; progress.progress = pct } }
            } catch (e: Exception) {
                null
            } finally {
                lock.release()
            }
            main.post {
                scanning = false
                if (isDestroyed) return@post
                scanButton.isEnabled = true
                progress.visibility = View.GONE
                if (result == null) {
                    status.text = "The scan failed. Check you're on Wi-Fi and try again."
                } else {
                    lastResult = result
                    show(result)
                }
            }
        }.start()
    }

    /** The Wi-Fi (or Ethernet) network, even when mobile data is the default route. */
    private fun wifiEnv(): NetEnv? {
        val cm = getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        val network = cm.allNetworks.firstOrNull { n ->
            cm.getNetworkCapabilities(n)?.let {
                it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            } == true
        } ?: return null
        val lp = cm.getLinkProperties(network) ?: return null
        val link = lp.linkAddresses.firstOrNull { it.address is Inet4Address } ?: return null
        val gateway = lp.routes.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway?.hostAddress
        val dns = lp.dnsServers.filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress }
        return AndroidNetEnv(network, link.address as Inet4Address, link.prefixLength, gateway, dns)
    }

    private class AndroidNetEnv(
        val network: Network,
        override val localAddress: Inet4Address,
        override val prefixLength: Int,
        override val gateway: String?,
        override val dnsServers: List<String>,
    ) : NetEnv {
        override fun bind(socket: DatagramSocket) = network.bindSocket(socket)
        override fun newSocket(): Socket = network.socketFactory.createSocket()
    }

    // ------------------------------------------------------------------ results

    private fun show(r: ScanResult) {
        status.text = "Found ${r.devices.size} devices on ${r.subnet} in ${r.seconds} s"
        scanButton.setText(R.string.scan_again)
        actions.visibility = View.VISIBLE
        results.removeAllViews()
        for ((cat, list) in r.devices.groupBy { it.category }.toSortedMap()) {
            results.addView(TextView(this).apply {
                text = "${cat.emoji}  ${cat.title} (${list.size})"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, dp(18), 0, dp(4))
            })
            list.forEach { results.addView(deviceRow(it)) }
        }
    }

    private fun deviceRow(d: Device): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(4), dp(8), dp(4), dp(8))
        isClickable = true
        setBackgroundResource(TypedValue().also {
            theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true)
        }.resourceId)
        addView(TextView(context).apply {
            text = d.name ?: listOfNotNull(d.make, d.model).joinToString(" ").ifBlank { "Unknown device" }
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        })
        val sub = listOfNotNull(
            listOfNotNull(d.make, d.model).joinToString(" ").ifBlank { null }.takeIf { d.name != null },
            d.ip,
            if (d.label != null) "named by you" else null,
        ).joinToString(" · ")
        addView(TextView(context).apply {
            text = sub
            alpha = 0.65f
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        })
        setOnClickListener { editLabel(d) }
    }

    private fun editLabel(d: Device) {
        val input = EditText(this).apply {
            hint = getString(R.string.label_hint)
            setText(d.label ?: "")
            setSingleLine()
        }
        val box = LinearLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(input) }
        AlertDialog.Builder(this)
            .setTitle(R.string.label_title)
            .setMessage(d.ip)
            .setView(box)
            .setPositiveButton(R.string.save) { _, _ -> setLabel(d, input.text.toString().trim().ifEmpty { null }) }
            .setNeutralButton(R.string.clear) { _, _ -> setLabel(d, null) }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun setLabel(d: Device, label: String?) {
        prefs().edit().apply { if (label == null) remove("label_${d.ip}") else putString("label_${d.ip}", label) }.apply()
        d.label = label
        Classifier.classify(d)
        lastResult?.let { show(it) }
    }

    // ------------------------------------------------------------------ share

    private fun report(): String? = lastResult?.let { Report.build(it, hideNames.isChecked) }

    private fun share() {
        val text = report() ?: return
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Home network scan")
            putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(Intent.createChooser(send, getString(R.string.share)))
    }

    private fun copy() {
        val text = report() ?: return
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Home network scan", text))
        Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show()
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
