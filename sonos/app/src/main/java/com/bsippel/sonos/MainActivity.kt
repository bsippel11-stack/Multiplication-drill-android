package com.bsippel.sonos

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import kotlin.concurrent.thread

/**
 * SonoFinder's one screen: scan the Wi-Fi for Sonos speakers, show each by its programmed room name,
 * tap one to play a locating tone so you can tell which box it is, then play audio from the phone
 * (a file, or the phone's live sound) on it. Settings live behind the ⚙ cog, top-right.
 */
class MainActivity : Activity() {

    private val brand = Color.parseColor("#1D4E89")
    private val store by lazy { Store(this) }
    private val server by lazy { WebServer(contentResolver) }

    private var speakers: List<Speaker> = emptyList()
    private var selected: Speaker? = null
    @Volatile private var mirroring = false
    private var pendingMirror: Speaker? = null
    private var pendingFileFor: Speaker? = null

    private lateinit var root: LinearLayout
    private lateinit var listBox: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var multicast: WifiManager.MulticastLock

    private val REQ_FILE = 1
    private val REQ_PROJECTION = 2
    private val REQ_PERMS = 3

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Problems.install(this)
        Problems.step("Main screen")
        val wifi = applicationContext.getSystemService(WIFI_SERVICE) as WifiManager
        multicast = wifi.createMulticastLock("sonofinder").apply { setReferenceCounted(false) }
        runCatching { server.start() }
        buildUi()
        showCrashIfAny()
        Updater.autoCheck(this)
        scan()
    }

    override fun onDestroy() {
        runCatching { if (multicast.isHeld) multicast.release() }
        if (!isChangingConfigurations) { stopMirror(silent = true); runCatching { server.stop() } }
        super.onDestroy()
    }

    // ---------- UI ----------

    private fun buildUi() {
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0E1420"))
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT)
        }
        root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.systemWindowInsetTop
            val b = insets.systemWindowInsetBottom
            v.setPadding(dp(14), bars + dp(10), dp(14), b + dp(10))
            insets
        }

        // Header: title + ⚙ cog.
        val header = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        header.addView(TextView(this).apply {
            text = "SonoFinder"; setTextColor(Color.WHITE); textSize = 24f; setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        })
        header.addView(TextView(this).apply {
            text = "⚙"; setTextColor(Color.WHITE); textSize = 26f
            setPadding(dp(10), dp(4), dp(4), dp(4))
            setOnClickListener { openSettings() }
        })
        root.addView(header)

        root.addView(TextView(this).apply {
            text = "Speakers on your Wi-Fi. Tap one to beep it or play sound from this phone."
            setTextColor(Color.parseColor("#9FB0C8")); textSize = 14f
            layoutParams = lp(top = 4)
        })

        val scanBtn = filledButton("🔎  Scan for speakers") { scan() }
        scanBtn.layoutParams = lp(top = 12)
        root.addView(scanBtn)

        statusText = TextView(this).apply {
            setTextColor(Color.parseColor("#9FB0C8")); textSize = 13f; layoutParams = lp(top = 8)
        }
        root.addView(statusText)

        val scroll = ScrollView(this).apply { layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f) }
        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(listBox)
        root.addView(scroll)

        setContentView(root)
    }

    private fun renderList() {
        listBox.removeAllViews()
        if (speakers.isEmpty()) {
            listBox.addView(TextView(this).apply {
                text = "No speakers yet. Make sure the phone is on the same Wi-Fi as the Sonos, then tap Scan."
                setTextColor(Color.parseColor("#9FB0C8")); textSize = 14f; layoutParams = lp(top = 16)
            })
            return
        }
        for (sp in speakers) {
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundColor(if (sp == selected) Color.parseColor("#17243A") else Color.parseColor("#121B2B"))
                setPadding(dp(14), dp(12), dp(14), dp(12))
                layoutParams = lp(top = 10)
                setOnClickListener { selected = if (selected == sp) null else sp; store.lastSpeaker = sp.udn; renderList() }
            }
            card.addView(TextView(this).apply {
                text = sp.label(); setTextColor(Color.WHITE); textSize = 18f; setTypeface(typeface, Typeface.BOLD)
            })
            card.addView(TextView(this).apply {
                text = "${sp.model} · ${sp.ip}"; setTextColor(Color.parseColor("#8294AD")); textSize = 13f
            })
            if (sp == selected) card.addView(actionsFor(sp))
            listBox.addView(card)
        }
    }

    private fun actionsFor(sp: Speaker): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutParams = lp(top = 12) }

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(filledButton("🔔  Beep this one") { playTone(sp) }.also {
            it.layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { rightMargin = dp(6) }
        })
        row.addView(plainButton("■  Stop") { stopAll(sp) }.also {
            it.layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { leftMargin = dp(6) }
        })
        box.addView(row)

        // Volume for this speaker.
        box.addView(TextView(this).apply {
            text = "Volume"; setTextColor(Color.parseColor("#9FB0C8")); textSize = 13f; layoutParams = lp(top = 12)
        })
        box.addView(SeekBar(this).apply {
            max = 100; progress = store.playVolume
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, v: Int, fromUser: Boolean) {}
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {
                    store.playVolume = progress
                    thread { runCatching { Sonos.setVolume(sp.ip, progress) }.onFailure { showErr("Set volume", it) } }
                }
            })
        })

        box.addView(filledButton("🎵  Play a sound file from phone") { pickFile(sp) }.also { it.layoutParams = lp(top = 12) })

        box.addView(plainButton(if (mirroring) "⏹  Stop mirroring phone audio" else "📲  Play this phone's audio") {
            if (mirroring) stopMirror() else startMirror(sp)
        }.also { it.layoutParams = lp(top = 8) })

        box.addView(TextView(this).apply {
            text = "“Play this phone's audio” sends whatever the phone is playing (music, a video's sound) to this " +
                "speaker, with a short delay. A few apps block it — if nothing comes out, a sound file always works."
            setTextColor(Color.parseColor("#6F819B")); textSize = 12f; layoutParams = lp(top = 8)
        })
        return box
    }

    // ---------- actions ----------

    private fun scan() {
        statusText.text = "Scanning…"
        thread {
            runCatching { if (!multicast.isHeld) multicast.acquire() }
            val found = runCatching { Sonos.discover(store.scanSeconds * 1000) }
                .onFailure { Problems.save(this, Problems.report("Scan", it, likely = Problems.why(it))) }
                .getOrDefault(emptyList())
            runCatching { if (multicast.isHeld) multicast.release() }
            runOnUiThread {
                speakers = found
                if (selected != null && speakers.none { it.udn == selected!!.udn }) selected = null
                statusText.text = if (found.isEmpty()) "Found no Sonos speakers." else "Found ${found.size} speaker${if (found.size == 1) "" else "s"}."
                renderList()
            }
        }
    }

    private fun playTone(sp: Speaker) {
        Problems.step("Beep ${sp.label()}")
        thread {
            runCatching {
                Sonos.setVolume(sp.ip, store.toneVolume)
                Sonos.playUri(sp.ip, server.url("/tone.wav"), "audio/wav", "SonoFinder tone")
            }.onFailure { showErr("Beep the speaker", it) }
        }
        toast("Beeping ${sp.label()}…")
    }

    private fun stopAll(sp: Speaker) {
        if (mirroring) stopMirror(silent = true)
        thread { runCatching { Sonos.stop(sp.ip) }.onFailure { showErr("Stop", it) } }
    }

    private fun pickFile(sp: Speaker) {
        pendingFileFor = sp
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE); type = "audio/*"
        }
        runCatching { startActivityForResult(i, REQ_FILE) }
            .onFailure { showErr("Pick a file", it) }
    }

    private fun startMirror(sp: Speaker) {
        val need = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) need += Manifest.permission.RECORD_AUDIO
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) need += Manifest.permission.POST_NOTIFICATIONS
        if (need.isNotEmpty()) {
            pendingMirror = sp
            requestPermissions(need.toTypedArray(), REQ_PERMS)
            return
        }
        pendingMirror = sp
        val mgr = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        runCatching { startActivityForResult(mgr.createScreenCaptureIntent(), REQ_PROJECTION) }
            .onFailure { showErr("Start mirroring", it) }
    }

    private fun stopMirror(silent: Boolean = false) {
        if (!mirroring) return
        mirroring = false
        CaptureService.stop(this)
        selected?.let { sp -> thread { runCatching { Sonos.stop(sp.ip) } } }
        if (!silent) toast("Stopped.")
        renderList()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMS) {
            val audioOk = grantResults.isNotEmpty() && permissions.zip(grantResults.toList())
                .firstOrNull { it.first == Manifest.permission.RECORD_AUDIO }?.second != PackageManager.PERMISSION_DENIED
            val sp = pendingMirror
            if (sp != null && audioOk) startMirror(sp)
            else toast("Microphone permission is needed to mirror the phone's audio.")
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQ_FILE -> if (resultCode == RESULT_OK) data?.data?.let { onFilePicked(it) }
            REQ_PROJECTION ->
                if (resultCode == RESULT_OK && data != null) onProjectionGranted(resultCode, data)
                else toast("Screen-capture was declined, so phone audio can't be mirrored.")
        }
    }

    private fun onFilePicked(uri: Uri) {
        val sp = pendingFileFor ?: selected ?: return
        runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        var name = "audio"; var size = -1L
        runCatching {
            contentResolver.query(uri, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME); if (ni >= 0) name = c.getString(ni) ?: name
                    val si = c.getColumnIndex(OpenableColumns.SIZE); if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                }
            }
        }
        val type = contentResolver.getType(uri) ?: "audio/*"
        server.setFile(uri, type, size)
        Problems.step("Play file on ${sp.label()}")
        thread {
            runCatching {
                Sonos.setVolume(sp.ip, store.playVolume)
                Sonos.playUri(sp.ip, server.url("/file"), type, name)
            }.onFailure { showErr("Play the file", it) }
        }
        toast("Playing “$name” on ${sp.label()}…")
    }

    private fun onProjectionGranted(code: Int, data: Intent) {
        val sp = pendingMirror ?: selected ?: return
        CaptureService.start(this, code, data)
        mirroring = true
        renderList()
        thread {
            Thread.sleep(400)   // let capture + server settle before the speaker pulls the stream
            runCatching {
                Sonos.setVolume(sp.ip, store.playVolume)
                Sonos.playUri(sp.ip, server.url("/live.wav"), "audio/wav", "SonoFinder (this phone)", broadcast = true)
            }.onFailure { showErr("Mirror phone audio", it) }
        }
        toast("Mirroring this phone to ${sp.label()}. Start your music/video.")
    }

    // ---------- settings ----------

    private fun openSettings() {
        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.parseColor("#0E1420"))
            setPadding(dp(18), dp(18), dp(18), dp(18))
        }
        scroll.addView(col)
        col.addView(TextView(this).apply { text = "Settings"; setTextColor(Color.WHITE); textSize = 22f; setTypeface(typeface, Typeface.BOLD) })

        col.addView(settingRow("Scan length", "${store.scanSeconds} seconds") { promptNumber("Scan length (2–10 seconds)", store.scanSeconds) { store.scanSeconds = it; openSettingsReopen() } })
        col.addView(settingRow("Beep volume", "${store.toneVolume}") { promptNumber("Beep volume (0–100)", store.toneVolume) { store.toneVolume = it; openSettingsReopen() } })
        col.addView(settingRow("Play volume", "${store.playVolume}") { promptNumber("Play volume (0–100)", store.playVolume) { store.playVolume = it; openSettingsReopen() } })

        col.addView(divider())
        col.addView(settingRow("Check for updates", "Current: ${pkgVersion()}") { Updater.check(this, quiet = false) })
        col.addView(settingRow("Problem reports", "${Problems.all(this).size} saved · tap to view") { showReports() })

        col.addView(divider())
        col.addView(TextView(this).apply {
            text = "SonoFinder ${pkgVersion()}\nFinds Sonos speakers on your home Wi-Fi and plays sound from this phone on them. No account, nothing leaves your network."
            setTextColor(Color.parseColor("#8294AD")); textSize = 13f; layoutParams = lp(top = 12)
        })

        settingsDialog = AlertDialog.Builder(this).setView(scroll).setPositiveButton("Done", null).create()
        settingsDialog?.show()
    }

    private var settingsDialog: AlertDialog? = null
    private fun openSettingsReopen() { settingsDialog?.dismiss(); openSettings() }

    private fun settingRow(title: String, sub: String, onClick: () -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(0, dp(12), 0, dp(12)); isClickable = true
            setOnClickListener { onClick() }
        }
        row.addView(TextView(this).apply { text = title; setTextColor(Color.WHITE); textSize = 16f })
        row.addView(TextView(this).apply { text = sub; setTextColor(Color.parseColor("#8294AD")); textSize = 13f })
        return row
    }

    private fun divider() = View(this).apply {
        setBackgroundColor(Color.parseColor("#223049")); layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(1)).apply { topMargin = dp(8); bottomMargin = dp(8) }
    }

    private fun promptNumber(title: String, current: Int, onSet: (Int) -> Unit) {
        val input = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER; setText(current.toString()) }
        AlertDialog.Builder(this).setTitle(title).setView(input)
            .setPositiveButton("Save") { _, _ -> input.text.toString().toIntOrNull()?.let(onSet) }
            .setNegativeButton("Cancel", null).show()
    }

    private fun showReports() {
        val reports = Problems.all(this)
        if (reports.isEmpty()) { toast("No problem reports."); return }
        val titles = reports.map { it.lineSequence().take(2).joinToString(" · ").take(60) }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Problem reports")
            .setItems(titles) { _, i -> Problems.copy(this, reports[i]) }
            .setNeutralButton("Clear") { _, _ -> Problems.clear(this); toast("Cleared.") }
            .setPositiveButton("Close", null).show()
    }

    private fun showCrashIfAny() {
        val crash = Problems.takeCrash(this) ?: return
        AlertDialog.Builder(this).setTitle("The app closed unexpectedly last time")
            .setMessage("Tap Copy details and paste it to Claude so it can be fixed.")
            .setPositiveButton("OK", null)
            .setNeutralButton("Copy details") { _, _ -> Problems.copy(this, crash) }.show()
    }

    // ---------- helpers ----------

    private fun showErr(where: String, e: Throwable) = runOnUiThread {
        Problems.show(this, "That didn't work", where, e)
    }

    private fun pkgVersion() = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: "?"

    private fun filledButton(text: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text; setTextColor(Color.WHITE); setBackgroundColor(brand); isAllCaps = false; textSize = 16f
        setOnClickListener { onClick() }
    }

    private fun plainButton(text: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text; setTextColor(Color.WHITE); setBackgroundColor(Color.parseColor("#2A3A55")); isAllCaps = false; textSize = 16f
        setOnClickListener { onClick() }
    }

    private fun lp(top: Int = 0) = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(top) }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
