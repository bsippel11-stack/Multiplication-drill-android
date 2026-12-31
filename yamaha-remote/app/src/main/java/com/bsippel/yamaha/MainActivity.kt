package com.bsippel.yamaha

import android.app.Activity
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
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import com.bsippel.yamaha.core.Capabilities
import com.bsippel.yamaha.core.Channels
import com.bsippel.yamaha.core.Check
import com.bsippel.yamaha.core.Controller
import com.bsippel.yamaha.core.Discovery
import com.bsippel.yamaha.core.Found
import com.bsippel.yamaha.core.Mode
import com.bsippel.yamaha.core.Prober
import com.bsippel.yamaha.core.Profile
import com.bsippel.yamaha.core.Programs
import com.bsippel.yamaha.core.Range
import com.bsippel.yamaha.core.Status
import com.bsippel.yamaha.core.UrlHttp
import com.bsippel.yamaha.core.formatDb
import java.net.Inet4Address
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : Activity() {

    private enum class Screen { SETUP, HOME, EDIT }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var store: Store
    private var screen = Screen.SETUP
    private var controller: Controller? = null
    private val polling = AtomicBoolean(false)
    private var resumed = false

    // Home views
    private var statusText: TextView? = null
    private var updatedText: TextView? = null
    private var messageText: TextView? = null
    private var volumeText: TextView? = null
    private var muteButton: Button? = null
    private var powerButton: Button? = null
    private val modeButtons = mutableMapOf<Mode, LinearLayout>()
    private var switching: Mode? = null

    companion object {
        /** One receiver command at a time, in order. Shared so it survives rotation. */
        private val io = Executors.newSingleThreadExecutor()
        private const val POLL_MS = 3000L
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = Store(this)
        val caps = store.caps
        if (caps == null) showSetup() else {
            controller = Controller(http(), caps)
            showHome()
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        // Pull the receiver's current settings right away — on first open and every time the app
        // comes back from the background — then keep them live while it's on screen.
        readStatus()
        main.postDelayed(poll, POLL_MS)
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        main.removeCallbacks(poll)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (screen != Screen.HOME && store.caps != null) showHome() else super.onBackPressed()
    }

    // ------------------------------------------------------------------ network

    /** The Wi-Fi network, even when mobile data is the phone's default route. */
    private fun wifi(): Network? {
        val cm = getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION")
        return cm.allNetworks.firstOrNull { n ->
            cm.getNetworkCapabilities(n)?.let {
                it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            } == true
        }
    }

    /** This receiver can take several seconds to answer, especially when changing a setting. */
    private fun http(timeoutMs: Int = 10_000, retries: Int = 1) =
        UrlHttp(timeoutMs, retries) { url -> wifi()?.openConnection(url) ?: url.openConnection() }

    private fun localAddress(): Inet4Address? {
        val n = wifi() ?: return null
        val lp = getSystemService(ConnectivityManager::class.java).getLinkProperties(n) ?: return null
        return lp.linkAddresses.map { it.address }.filterIsInstance<Inet4Address>().firstOrNull()
    }

    private fun background(work: () -> Unit) = io.execute {
        try {
            work()
        } catch (e: Exception) {
            main.post { message("Couldn't reach the receiver. Is it plugged in and on the Wi-Fi?") }
        }
    }

    // ------------------------------------------------------------------ home

    private fun showHome() {
        screen = Screen.HOME
        val caps = store.caps ?: return showSetup()
        val page = page()

        page.addView(title(caps.name))
        statusText = small("Checking the receiver…").also {
            it.setOnClickListener { readStatus() }   // tap the status line to re-read now
            page.addView(it)
        }
        updatedText = TextView(this).apply {
            alpha = 0.55f
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setOnClickListener { readStatus() }
        }
        page.addView(updatedText)

        for (mode in Mode.values()) {
            val button = modeButton(mode)
            modeButtons[mode] = button
            page.addView(button, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(118)).apply {
                topMargin = dp(18)
            })
            page.addView(flatButton("⚙  Adjust ${mode.title.lowercase()} speakers") { showEditor(mode) })
        }

        messageText = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(0, dp(8), 0, dp(4))
            gravity = Gravity.CENTER_HORIZONTAL
        }
        page.addView(messageText)

        // Volume
        val volRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, 0)
        }
        volRow.addView(roundButton("−") { background { controller?.stepVolume(false); refresh() } }, dp(84), dp(72))
        volumeText = TextView(this).apply {
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 22f)
            text = "Volume"
        }
        volRow.addView(volumeText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        volRow.addView(roundButton("+") { background { controller?.stepVolume(true); refresh() } }, dp(84), dp(72))
        page.addView(volRow)

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(10), 0, 0) }
        muteButton = plainButton("Mute") {
            background { controller?.let { it.setMute(!(it.last?.mute ?: false)) }; refresh() }
        }
        powerButton = plainButton("Turn off") {
            background {
                controller?.let { c ->
                    val on = c.last?.power ?: true
                    c.setPower(!on)
                    if (on) store.active = null
                }
                refresh()
            }
        }
        row.addView(muteButton, LinearLayout.LayoutParams(0, dp(56), 1f))
        row.addView(powerButton, LinearLayout.LayoutParams(0, dp(56), 1f).apply { marginStart = dp(10) })
        page.addView(row)

        page.addView(flatButton("Receiver setup") { showSetup() }.apply { alpha = 0.7f },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(28)
                gravity = Gravity.CENTER_HORIZONTAL
            })

        controller?.last?.let { showStatus(it) } ?: highlight(store.active)
    }

    private fun modeButton(mode: Mode) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        isClickable = true
        addView(TextView(context).apply {
            gravity = Gravity.CENTER
            text = (if (mode == Mode.MUSIC) "♫  " else "🎬  ") + mode.title
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
            setTypeface(typeface, Typeface.BOLD)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(TextView(context).apply {
            gravity = Gravity.CENTER
            tag = "sub"
            text = mode.subtitle
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        setOnClickListener { switchTo(mode) }
    }

    private fun color(mode: Mode) = getColor(if (mode == Mode.MUSIC) R.color.music else R.color.movie)

    private fun highlight(active: Mode?) {
        for ((mode, b) in modeButtons) {
            val on = mode == active
            b.background = GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(if (on) color(mode) else getColor(R.color.idle))
                if (on) setStroke(dp(4), Color.WHITE)
            }
            b.alpha = if (on || active == null) 1f else 0.75f
            b.findViewWithTag<TextView>("sub").text = when {
                switching == mode -> "Switching…"
                on -> "✓  On now · ${mode.subtitle}"
                else -> mode.subtitle
            }
        }
    }

    private fun profile(mode: Mode): Profile {
        val caps = store.caps!!
        return store.profile(mode) ?: Prober.defaultProfiles(caps).getValue(mode).also { store.saveProfile(mode, it) }
    }

    private fun switchTo(mode: Mode) {
        val c = controller ?: return
        if (switching != null) return
        switching = mode
        highlight(mode)
        message("")
        val p = profile(mode)
        io.execute {
            val failed = try {
                c.apply(p)
            } catch (e: Exception) {
                listOf(Prober.reason(e))
            }
            main.post {
                switching = null
                store.active = mode
                if (failed.isEmpty()) message("${mode.title} is on ✓")
                else message("${mode.title} is on, but these didn't work: ${failed.joinToString("; ")}")
                c.last?.let { showStatus(it) } ?: highlight(mode)
            }
        }
    }

    /** Which button the receiver's current sound mode matches. */
    private fun activeFor(s: Status): Mode? {
        if (!s.power) return null
        val stored = store.active
        val matches = Mode.values().filter { profile(it).program == s.program }
        return when {
            stored != null && (stored in matches || profile(stored).program == null) -> stored
            matches.size == 1 -> matches.first()
            else -> null
        }
    }

    private fun showStatus(s: Status) {
        if (screen != Screen.HOME) return
        val caps = store.caps ?: return
        statusText?.text = if (!s.power) "Off (standby). Tap Stereo or Surround to turn it on."
        else listOfNotNull("On", s.input?.let { inputLabel(it) }, s.program?.let { Programs.label(it) })
            .joinToString("  ·  ")
        volumeText?.text = when {
            !s.power -> "Off"
            s.mute -> "Muted"
            s.volumeDb != null -> formatDb(s.volumeDb)
            s.volume != null -> "Volume ${percent(s.volume, caps.volume)}"
            else -> "Volume"
        }
        muteButton?.text = if (s.mute) "Unmute" else "Mute"
        powerButton?.text = if (s.power) "Turn off" else "Turn on"
        updatedText?.text = "Updated ${now()} · tap to refresh"
        if (switching == null) highlight(activeFor(s))
    }

    private fun percent(v: Double, r: Range?): String {
        val range = r ?: return v.toInt().toString()
        return "${((v - range.min) * 100 / (range.max - range.min)).toInt()}%"
    }

    private fun refresh() {
        val c = controller ?: return
        runCatching { c.status() }
        main.post { c.last?.let { showStatus(it) } }
    }

    private val poll = object : Runnable {
        override fun run() {
            if (!resumed) return
            readStatus(showChecking = false)
            main.postDelayed(this, POLL_MS)
        }
    }

    /**
     * Reads the receiver's live settings once (power, input, sound mode, volume, mute) and shows them.
     * Used on open, on every return from the background, and by the repeating poll. Skips if a read is
     * already in flight — that one will refresh the screen in a moment.
     */
    private fun readStatus(showChecking: Boolean = true) {
        val c = controller ?: return
        if (screen != Screen.HOME) return
        if (showChecking && c.last == null) statusText?.text = "Reading the receiver…"
        if (!polling.compareAndSet(false, true)) return
        io.execute {
            val s = runCatching { c.status() }.getOrNull()
            polling.set(false)
            main.post {
                if (!resumed || screen != Screen.HOME) return@post
                if (s != null) showStatus(s)
                else statusText?.text = "Can't reach the receiver. Is it plugged in and on the Wi-Fi?"
            }
        }
    }

    private fun now(): String = java.text.SimpleDateFormat("h:mm:ss a", java.util.Locale.US).format(java.util.Date())

    private fun message(text: String) {
        messageText?.text = text
    }

    // ------------------------------------------------------------------ adjust one mode

    private fun showEditor(mode: Mode) {
        screen = Screen.EDIT
        val caps = store.caps ?: return
        val c = controller ?: return
        var p = profile(mode)
        fun save(next: Profile) {
            p = next
            store.saveProfile(mode, next)
        }

        val page = page()
        page.addView(title("${mode.title} settings"))
        page.addView(small("The receiver is playing these settings now, so you hear each change. " +
            "Everything is saved by itself; the ${mode.title} button brings it all back."))

        // Play this mode so the changes can be heard.
        store.active = mode
        io.execute { runCatching { c.apply(p) } }

        // Sound mode
        page.addView(heading("Sound mode"))
        val programs = Programs.forMode(mode, caps.programs).let { list ->
            if (p.program != null && p.program !in list) list + p.program!! else list
        }
        page.addView(spinner(programs.map { Programs.label(it) }, programs.indexOf(p.program).coerceAtLeast(0)) { i ->
            val id = programs[i]
            if (id != p.program) {
                save(p.copy(program = id))
                io.execute { runCatching { c.setProgram(id) } }
            }
        })
        if (mode == Mode.MUSIC) {
            Programs.bigRoomStereo(caps.programs)?.let { big ->
                page.addView(small("Tip for a big room: “${Programs.label(big)}” plays the music from every speaker."))
            }
        }

        // Input
        if (caps.inputs.isNotEmpty()) {
            page.addView(heading("Input"))
            val inputs = listOf<String?>(null) + caps.inputs
            val labels = inputs.map { it?.let { id -> inputLabel(id) } ?: "Leave as it is" }
            page.addView(spinner(labels, inputs.indexOf(p.input).coerceAtLeast(0)) { i ->
                val id = inputs[i]
                if (id != p.input) {
                    save(p.copy(input = id))
                    if (id != null) io.execute { runCatching { c.setInput(id) } }
                }
            })
        }

        // Speakers
        page.addView(heading("Speakers"))
        if (caps.perSpeaker) {
            if (p.program == "2ch_stereo") {
                page.addView(small("In front-speaker stereo only the front speakers and subwoofer play, " +
                    "so the others make no difference here."))
            }
            val rows = mutableMapOf<String, (Double) -> Unit>()
            for (ch in caps.channels.filterNot { Channels.isExtra(it) }) {
                val value = p.levels[ch] ?: caps.calibrated[ch] ?: 0.0
                rows[ch] = stepper(page, Channels.label(ch), value, caps.levelRange, ::formatDb) { v ->
                    save(p.copy(levels = p.levels + (ch to v)))
                    io.execute { runCatching { c.setLevel(ch, v) } }
                }
            }
            page.addView(flatButton("Reset speakers to the receiver's calibration") {
                save(p.copy(levels = caps.calibrated))
                for ((ch, show) in rows) show(caps.calibrated[ch] ?: 0.0)
                io.execute { for ((ch, v) in caps.calibrated) runCatching { c.setLevel(ch, v) } }
            })
        } else {
            page.addView(small("This receiver doesn't let apps change each speaker's level over Wi-Fi " +
                "(setup checked every known way). These are the adjustments it does allow."))
        }
        caps.subwoofer?.takeIf { !caps.perSpeaker }?.let { r ->
            stepper(page, "Subwoofer", p.subwoofer ?: 0.0, r, ::signed) { v ->
                save(p.copy(subwoofer = v)); io.execute { runCatching { c.setSubwoofer(v) } }
            }
        }
        caps.dialogue?.takeIf { !caps.perSpeaker }?.let { r ->
            stepper(page, "Voices (dialogue lift)", p.dialogue ?: 0.0, r, ::signed) { v ->
                save(p.copy(dialogue = v)); io.execute { runCatching { c.setDialogue(v) } }
            }
        }

        page.addView(bigButton("Done", getColor(R.color.brand)) { showHome() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(64)).apply { topMargin = dp(24) })
    }

    private fun signed(v: Double) = if (v > 0) "+${trim(v)}" else trim(v)

    private fun trim(v: Double) = if (v == v.toLong().toDouble()) v.toLong().toString() else v.toString()

    /** A row: name, then − value +. Returns a way to set the shown value without sending it. */
    private fun stepper(
        page: LinearLayout, label: String, start: Double, range: Range,
        format: (Double) -> String, onChange: (Double) -> Unit,
    ): (Double) -> Unit {
        var value = range.clamp(start)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(6))
        }
        row.addView(TextView(this).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val shown = TextView(this).apply {
            text = format(value)
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setTypeface(typeface, Typeface.BOLD)
        }
        fun change(delta: Double) {
            val next = range.clamp(value + delta)
            if (next == value) return
            value = next
            shown.text = format(next)
            onChange(next)
        }
        row.addView(roundButton("−") { change(-range.step) }, dp(56), dp(52))
        row.addView(shown, LinearLayout.LayoutParams(dp(92), ViewGroup.LayoutParams.WRAP_CONTENT))
        row.addView(roundButton("+") { change(range.step) }, dp(56), dp(52))
        page.addView(row)
        return { v -> value = range.clamp(v); shown.text = format(value) }
    }

    private fun inputLabel(id: String): String {
        val m = Regex("^([a-z_]+?)(\\d+)$").find(id)
        val pretty = mapOf(
            "hdmi" to "HDMI", "av" to "AV", "audio" to "Audio", "usb" to "USB", "tv" to "TV",
            "net_radio" to "Net Radio", "bluetooth" to "Bluetooth", "airplay" to "AirPlay", "server" to "Media server",
            "tuner" to "Radio", "spotify" to "Spotify", "pandora" to "Pandora", "mc_link" to "MusicCast Link",
            "aux" to "AUX", "phono" to "Phono", "optical" to "Optical", "coaxial" to "Coaxial",
        )
        return if (m != null) "${pretty[m.groupValues[1]] ?: m.groupValues[1].uppercase()} ${m.groupValues[2]}"
        else pretty[id] ?: id.replace('_', ' ').replaceFirstChar { it.uppercase() }
    }

    // ------------------------------------------------------------------ setup

    private fun showSetup() {
        screen = Screen.SETUP
        val page = page()
        page.addView(title("Set up"))
        page.addView(small("Make sure this phone is on the home Wi-Fi and the receiver is plugged in. " +
            "It can be in standby."))

        val status = small("")
        val found = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val search = bigButton("Find my receiver", getColor(R.color.brand)) {}
        search.setOnClickListener {
            search.isEnabled = false
            found.removeAllViews()
            val wm = applicationContext.getSystemService(WifiManager::class.java)
            val lock = wm.createMulticastLock("stereo").apply { setReferenceCounted(false); acquire() }
            val network = wifi()
            val local = localAddress()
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
                    if (isDestroyed) return@post
                    search.isEnabled = true
                    status.text = if (list.isEmpty()) "No Yamaha receiver answered. Check it's on the same Wi-Fi, " +
                        "or type its address below." else "Tap your receiver:"
                    for (f in list) found.addView(foundButton(f))
                }
            }.start()
        }
        page.addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(64)).apply { topMargin = dp(16) })
        page.addView(status)
        page.addView(found)

        page.addView(heading("Or type its address"))
        val ip = EditText(this).apply {
            hint = "for example 192.168.1.50"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine()
            setText(store.caps?.host ?: "")
        }
        page.addView(ip)
        page.addView(small("The receiver shows its address on the TV: press SETUP on the remote, " +
            "then Network → Information."))
        page.addView(plainButton("Use this address") {
            val host = ip.text.toString().trim().removePrefix("http://").trimEnd('/')
            if (host.isNotEmpty()) probe(Found(host, host))
        })

        if (store.caps != null) {
            page.addView(flatButton("Back") { showHome() })
        }
    }

    private fun foundButton(f: Found) = plainButton("${f.name}\n${f.host}") { probe(f) }

    private fun probe(f: Found) {
        screen = Screen.SETUP
        val page = page()
        page.addView(title("Checking ${f.name}"))
        page.addView(small("Trying every known way of controlling it, to pick the best one…"))
        val log = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(0, dp(10), 0, 0) }
        page.addView(log)
        val http = http()
        Thread {
            val (caps, checks) = try {
                Prober(http, f.host) { c -> main.post { log.addView(checkRow(c)) } }.run()
            } catch (e: Exception) {
                null to listOf(Check(false, "Setup stopped: ${Prober.reason(e)}"))
            }
            main.post {
                if (isDestroyed) return@post
                if (caps == null) {
                    page.addView(heading("That didn't work"))
                    page.addView(small("Nothing at ${f.host} answered like a Yamaha receiver. " +
                        "Check the address and that the receiver is plugged in."))
                    page.addView(plainButton("Try again") { showSetup() })
                    page.addView(flatButton("Share this report") { share(f.host, checks) })
                } else {
                    page.addView(heading("Ready"))
                    page.addView(small(summary(caps)))
                    page.addView(bigButton("Start", getColor(R.color.brand)) { finishSetup(caps) },
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(64)).apply { topMargin = dp(12) })
                    page.addView(flatButton("Share this report") { share(caps.name, checks) })
                }
            }
        }.start()
    }

    private fun summary(c: Capabilities) = buildString {
        append("Power, volume, inputs and sound modes: ${c.control.title}.\n")
        if (c.perSpeaker) append("Speaker levels: each of ${c.channels.size} speakers " +
            "(${c.channels.joinToString { Channels.label(it) }}).")
        else append("Speaker levels: not reachable over Wi-Fi on this receiver" +
            (listOfNotNull("subwoofer".takeIf { c.subwoofer != null }, "voices".takeIf { c.dialogue != null })
                .takeIf { it.isNotEmpty() }?.joinToString(" and ", prefix = "; you can still adjust ") ?: "") + ".")
    }

    private fun finishSetup(caps: Capabilities) {
        val old = store.caps
        store.caps = caps
        val defaults = Prober.defaultProfiles(caps)
        for (mode in Mode.values()) {
            val kept = store.profile(mode)?.takeIf { old?.host == caps.host }
            // Keep the old settings on a re-run, filling in any speaker that's new.
            store.saveProfile(mode, kept?.copy(levels = caps.calibrated + kept.levels.filterKeys { it in caps.channels })
                ?: defaults.getValue(mode))
        }
        controller = Controller(http(), caps)
        showHome()
    }

    private fun checkRow(c: Check) = TextView(this).apply {
        text = (if (c.ok) "✓  " else "✗  ") + c.text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTextColor(if (c.ok) Color.rgb(46, 160, 67) else Color.rgb(150, 150, 150))
        setPadding(0, dp(3), 0, dp(3))
    }

    private fun share(name: String, checks: List<Check>) {
        val text = "Stereo Remote setup report for $name\n\n" +
            checks.joinToString("\n") { (if (it.ok) "OK   " else "--   ") + it.text }
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }, "Share setup report"))
    }

    // ------------------------------------------------------------------ view helpers

    private fun page(): LinearLayout {
        modeButtons.clear()
        statusText = null; updatedText = null; messageText = null; volumeText = null; muteButton = null; powerButton = null
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(32))
        }
        setContentView(ScrollView(this).apply {
            fitsSystemWindows = true
            addView(page)
        })
        return page
    }

    private fun title(t: String) = TextView(this).apply {
        text = t
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
        setTypeface(typeface, Typeface.BOLD)
    }

    private fun heading(t: String) = TextView(this).apply {
        text = t
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(22), 0, dp(6))
    }

    private fun small(t: String) = TextView(this).apply {
        text = t
        alpha = 0.75f
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        setPadding(0, dp(6), 0, 0)
    }

    private fun bigButton(t: String, color: Int, onClick: () -> Unit) = Button(this).apply {
        text = t
        isAllCaps = false
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
        background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(color) }
        setOnClickListener { onClick() }
    }

    private fun plainButton(t: String, onClick: () -> Unit) = Button(this).apply {
        text = t
        isAllCaps = false
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        setOnClickListener { onClick() }
    }

    private fun flatButton(t: String, onClick: () -> Unit) = Button(this, null, android.R.attr.borderlessButtonStyle).apply {
        text = t
        isAllCaps = false
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        setOnClickListener { onClick() }
    }

    private fun roundButton(t: String, onClick: () -> Unit) = Button(this).apply {
        text = t
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
        setOnClickListener { onClick() }
    }

    private fun spinner(labels: List<String>, selected: Int, onPick: (Int) -> Unit) = Spinner(this).apply {
        adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, labels)
        setSelection(selected, false)
        onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = onPick(position)
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        minimumHeight = dp(52)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
