package com.bsippel.yamahascan

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.TypedValue
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.view.WindowManager
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import com.bsippel.yamaha.core.Discovery
import com.bsippel.yamaha.core.Found
import com.bsippel.yamaha.core.UrlHttp
import java.io.File
import java.net.Inet4Address

/** Find the receiver, scan it, share the report. */
class MainActivity : Activity() {

    private val main = Handler(Looper.getMainLooper())
    private lateinit var page: LinearLayout
    private lateinit var status: TextView
    private lateinit var found: LinearLayout
    private lateinit var ip: EditText
    private lateinit var log: TextView
    private lateinit var actions: LinearLayout
    private lateinit var bar: ProgressBar
    private lateinit var shareButton: Button
    private var scanner: Scanner? = null
    private var report: String? = null
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(20), dp(20), dp(32)) }
        setContentView(ScrollView(this).apply { fitsSystemWindows = true; addView(page) })

        page.addView(TextView(this).apply {
            text = "Yamaha Scan"; setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f); setTypeface(typeface, Typeface.BOLD)
        })
        page.addView(small("Finds the receiver on this Wi-Fi and checks every known way of controlling it: " +
            "the MusicCast API, the XML API, YNCA, UPnP and its web page. It reads every setting it can and " +
            "writes a report. It doesn't change anything (the speaker-level check writes one level back unchanged)."))

        page.addView(big("Find the receiver") { find() }, LinearLayout.LayoutParams(-1, dp(60)).apply { topMargin = dp(16) })
        status = small("")
        page.addView(status)
        found = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        page.addView(found)

        page.addView(small("Or type its address (on the TV: SETUP → Network → Information):"))
        ip = EditText(this).apply {
            hint = "for example 192.168.1.50"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine()
        }
        page.addView(ip)
        page.addView(Button(this).apply {
            text = "Scan this address"; isAllCaps = false
            setOnClickListener {
                val h = ip.text.toString().trim().removePrefix("http://").trimEnd('/')
                if (h.isNotEmpty()) scan(Found(h, h))
            }
        })

        bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100; visibility = View.GONE
        }
        page.addView(bar, LinearLayout.LayoutParams(-1, dp(24)).apply { topMargin = dp(16) })

        actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; visibility = View.GONE }
        shareButton = big("Share report") { share() }
        actions.addView(shareButton, LinearLayout.LayoutParams(0, dp(56), 1f))
        actions.addView(Button(this).apply {
            text = "Copy"; isAllCaps = false; setOnClickListener { copy() }
        }, LinearLayout.LayoutParams(-2, dp(56)).apply { marginStart = dp(8) })
        page.addView(actions, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })

        log = TextView(this).apply {
            typeface = Typeface.MONOSPACE; setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTextIsSelectable(true); setPadding(0, dp(12), 0, 0)
        }
        page.addView(log)
    }

    private fun wifi(): Network? {
        val cm = getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        return cm.allNetworks.firstOrNull { n ->
            cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        }
    }

    /** The RX-V681 can take several seconds to answer, so wait and retry once. */
    private fun http(timeout: Int, retries: Int = 1) =
        UrlHttp(timeout, retries) { url -> wifi()?.openConnection(url) ?: url.openConnection() }

    private fun find() {
        if (busy) return
        busy = true
        found.removeAllViews()
        val network = wifi()
        val local = network?.let { n ->
            getSystemService(ConnectivityManager::class.java).getLinkProperties(n)
                ?.linkAddresses?.map { it.address }?.filterIsInstance<Inet4Address>()?.firstOrNull()
        }
        val lock = applicationContext.getSystemService(WifiManager::class.java)
            .createMulticastLock("scan").apply { setReferenceCounted(false); acquire() }
        Thread {
            val list = try {
                Discovery(http(4000), { s -> network?.bindSocket(s) }, http(800, 0))
                    .find(local) { msg -> main.post { status.text = msg } }
            } catch (e: Exception) {
                emptyList()
            } finally {
                lock.release()
            }
            main.post {
                busy = false
                status.text = if (list.isEmpty()) "No Yamaha receiver answered. Type its address below." else "Tap the receiver to scan it:"
                for (f in list) found.addView(Button(this).apply {
                    text = "${f.name}\n${f.host}"; isAllCaps = false
                    setOnClickListener { scan(f) }
                })
            }
        }.start()
    }

    private fun scan(f: Found) {
        if (busy) return
        busy = true
        report = null
        log.text = ""
        found.removeAllViews()
        status.text = "Scanning ${f.name}…"
        bar.progress = 0
        bar.visibility = View.VISIBLE
        // Sharing works part-way too, in case a step gets stuck.
        actions.visibility = View.VISIBLE
        shareButton.text = "Share what's found so far"
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val http = http(10_000)
        var lastStep = ""
        val sc = Scanner(http, f.host) { step, percent ->
            main.post {
                bar.progress = percent
                status.text = "$percent%  ·  $step"
                // Log each section once, not every setting it reads.
                val section = step.substringBefore(":")
                if (section != lastStep) { lastStep = section; log.append("… $step\n") }
            }
        }
        scanner = sc
        Thread {
            val text = try {
                sc.run()
            } catch (e: Throwable) {
                sc.snapshot() + "\n\nScan stopped: $e"
            }
            main.post {
                busy = false
                report = text
                bar.progress = 100
                status.text = "100%  ·  Done. Tap Share report and send it to Claude."
                shareButton.text = "Share report"
                log.text = text.take(60_000)
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }.start()
    }

    /** The finished report, or what the running scan has so far. */
    private fun current(): String? = report ?: scanner?.snapshot()

    private fun share() {
        val text = current() ?: return
        val summary = text.substringBefore("\n====").take(20_000)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Yamaha Scan report")
        }
        try {
            val dir = File(cacheDir, "reports").apply { mkdirs() }
            val file = File(dir, "yamaha-scan.txt").apply { writeText(text) }
            val uri = FileProvider.getUriForFile(this, "com.bsippel.yamahascan.files", file)
            send.putExtra(Intent.EXTRA_TEXT, summary + "\n\n(The full report is in the attached file.)")
            send.putExtra(Intent.EXTRA_STREAM, uri)
            // Grants the receiving app access to the file (EXTRA_STREAM alone isn't always enough).
            send.clipData = ClipData.newRawUri("report", uri)
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: Exception) {
            // No file: share as much text as a message can carry.
            send.putExtra(Intent.EXTRA_TEXT, text.take(90_000))
        }
        startActivity(Intent.createChooser(send, "Share report"))
    }

    private fun copy() {
        val text = current() ?: return
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Yamaha Scan", text))
        Toast.makeText(this, "Copied the whole report", Toast.LENGTH_SHORT).show()
    }

    private fun small(t: String) = TextView(this).apply {
        text = t; alpha = 0.75f; setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f); setPadding(0, dp(8), 0, 0)
    }

    private fun big(t: String, onClick: () -> Unit) = Button(this).apply {
        text = t; isAllCaps = false; setTextColor(Color.WHITE); setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(getColor(R.color.brand)) }
        setOnClickListener { onClick() }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
