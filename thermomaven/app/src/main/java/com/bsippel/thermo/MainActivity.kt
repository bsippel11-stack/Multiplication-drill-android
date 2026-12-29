package com.bsippel.thermo

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import okhttp3.OkHttpClient
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * One screen, no scrolling: the two probes side by side, the oven, a food picker that fills in
 * all three, and one button that starts (or updates) everything.
 */
class MainActivity : Activity() {

    private val main = Handler(Looper.getMainLooper())
    // Separate threads, so a stuck thermometer step can't hold up the oven or the other way round.
    private val tmIo = Executors.newSingleThreadExecutor()
    private val geIo = Executors.newSingleThreadExecutor()
    private lateinit var vault: Vault
    private lateinit var lastUsed: LastUsed
    private lateinit var myFoods: MyFoods
    private val http = OkHttpClient.Builder().pingInterval(0, TimeUnit.SECONDS).build()

    private lateinit var status: TextView
    private lateinit var probeArea: LinearLayout
    private lateinit var ovenArea: LinearLayout
    private lateinit var foodButton: Button
    private lateinit var startButton: Button
    private lateinit var stopButton: Button

    // ThermoMaven
    private var tm: ThermoMavenClient? = null
    private var probeLink: ProbeLink? = null
    private var devices: List<Device> = emptyList()
    private val probeCards = ArrayList<ProbeCard>()

    // GE
    private var ovenLink: GeOvenLink? = null
    private var oven: OvenState? = null
    private var ovenCard: OvenCard? = null
    private var started = false
    private var tmAttempt = 0
    private var probeWait: TextView? = null
    private var tmSignInError: String? = null

    // The plan: what Start cooking sends. Filled in by picking a food, adjusted with − / +.
    // A "dirty" value was changed here and not sent yet, so live reports don't overwrite it.
    private val planProbeF = intArrayOf(165, 165)
    private val probeDirty = booleanArrayOf(false, false)
    private var planOvenMode = Ge.Mode.BAKE
    private var planOvenF = 350
    private var ovenDirty = false
    private var food: Cook? = null

    // Which of probe 1, probe 2 and the oven this cook uses. On every time the app opens;
    // switch one off before Start cooking to leave it out (it isn't stopped if already running).
    private val use = booleanArrayOf(true, true, true)

    private var ble: BleCapture? = null

    // Auto-stop: cooks that reached their target (by AutoStop.key), and whether it turned the oven off.
    private val reachedCooks = mutableSetOf<String>()
    private var ovenAutoOff = false
    private var autoStop: Boolean
        get() = vault.prefs.getBoolean("autoStop", true)
        set(v) = vault.prefs.edit().putBoolean("autoStop", v).apply()

    /** The two probes on screen: the first thermometer's first two. */
    private val device: Device? get() = devices.firstOrNull()
    private fun probe(i: Int): Probe? = device?.probes?.getOrNull(i)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Problems.install(this)
        Diag.init(this)
        Problems.step("main screen opened")
        actionBar?.hide() // the screen has its own title row
        vault = Vault(this)
        lastUsed = LastUsed(vault.prefs)
        myFoods = MyFoods(vault.prefs)
        savedInstanceState?.getBooleanArray("use")?.copyInto(use)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(8), dp(12), dp(12)) }
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        val titles = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        titles.addView(text("Probity", 22f, bold = true))
        status = text("", 12f).apply { alpha = 0.7f; maxLines = 2 }
        titles.addView(status)
        header.addView(titles, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(Button(this, null, android.R.attr.borderlessButtonStyle).apply {
            text = "⚙"; textSize = 22f
            setOnClickListener { showMenu(this) }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        root.addView(header)

        probeArea = LinearLayout(this)
        ovenArea = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(probeArea, LinearLayout.LayoutParams(-1, -2))
        root.addView(ovenArea, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })

        // Takes up whatever room is left, so the buttons sit at the bottom.
        root.addView(View(this), LinearLayout.LayoutParams(-1, 0, 1f))

        foodButton = Button(this).apply {
            isAllCaps = false; textSize = 17f
            setOnClickListener { pickFood() }
        }
        root.addView(foodButton, LinearLayout.LayoutParams(-1, dp(64)).apply { topMargin = dp(10) })
        startButton = Button(this).apply {
            textSize = 20f; setTypeface(typeface, Typeface.BOLD)
            background = GradientDrawable().apply { cornerRadius = dp(14).toFloat(); setColor(0xFFD9480F.toInt()) }
            setTextColor(0xFFFFFFFF.toInt())
            setOnClickListener { startCooking() }
        }
        root.addView(startButton, LinearLayout.LayoutParams(-1, dp(68)).apply { topMargin = dp(8) })
        stopButton = Button(this, null, android.R.attr.borderlessButtonStyle).apply {
            text = "Stop everything"
            setOnClickListener { confirmStop() }
        }
        root.addView(stopButton, LinearLayout.LayoutParams(-1, dp(44)))

        // Android 15 draws apps under the status bar and the back / home / recents buttons:
        // pad by exactly their size (plus a little room), whatever navigation the phone uses.
        root.setOnApplyWindowInsetsListener { v, insets ->
            val (l, t, r, b) = if (android.os.Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
                listOf(bars.left, bars.top, bars.right, bars.bottom)
            } else {
                @Suppress("DEPRECATION")
                listOf(insets.systemWindowInsetLeft, insets.systemWindowInsetTop, insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            v.setPadding(dp(12) + l, dp(8) + t, dp(12) + r, dp(16) + b)
            insets
        }

        // Fills the screen; only scrolls on very small screens or with very large text.
        setContentView(ScrollView(this).apply { isFillViewport = true; addView(root) })

        renderProbeArea()
        renderOvenArea()
        refreshBottom()
        Problems.takeCrash(this)?.let { r ->
            AlertDialog.Builder(this).setTitle("The app closed unexpectedly last time")
                .setMessage(r.lineSequence().filter { it.startsWith("WHERE") || it.startsWith("WHAT") || it.startsWith("WHY") }
                    .joinToString("\n\n") + "\n\nCopy the details and paste them to Claude to get it fixed.")
                .setPositiveButton("Copy details") { _, _ -> Problems.copy(this, r + "\n\nDIAGNOSTICS (last lines):\n" + Diag.text().takeLast(4000)) }
                .setNegativeButton("Close", null).show()
        }
        Updater.autoCheck(this)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBooleanArray("use", use)
    }

    override fun onDestroy() {
        ble?.stop()
        CookWatch.stop(this)
        probeLink?.close(); probeLink = null
        ovenLink?.close(); ovenLink = null
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        started = true
        // Still connected if a cook was being watched in the background.
        if (probeLink == null) connectProbes()
        if (ovenLink == null) connectOven()
    }

    override fun onStop() {
        // While a cook is watched (auto-stop), stay connected with the screen off or another app open.
        if (CookWatch.running) { Diag.log("app", "in the background; still watching the cook"); super.onStop(); return }
        started = false
        probeLink?.close(); probeLink = null
        ovenLink?.close(); ovenLink = null
        super.onStop()
    }

    // ------------------------------------------------------------------ The plan and Start cooking

    /** Puts a food's setup into the plan: both probes and the oven. */
    private fun applySetup(cook: Cook, setup: Setup) {
        food = cook
        planProbeF[0] = setup.probe1F; planProbeF[1] = setup.probe2F
        probeDirty[0] = true; probeDirty[1] = true
        planOvenMode = setup.ovenMode; planOvenF = setup.ovenF; ovenDirty = true
        Diag.log("app", "picked ${cook.name}: ${setup.encode()}")
        probeCards.forEach { it.refresh() }
        ovenCard?.refresh()
        refreshBottom()
    }

    private fun currentSetup() = Setup(planProbeF[0], planProbeF[1], planOvenMode, planOvenF)

    private fun anythingCooking(): Boolean =
        (0..1).any { probe(it)?.isCooking == true } || oven?.isOn == true

    private fun refreshBottom() {
        val f = food
        foodButton.text = if (f == null) "🍽  Pick a food…" else "🍽  ${f.name}  ▾"
        val parts = mutableListOf<String>()
        if (tm != null) parts += "probes"
        if (ovenLink != null) parts += "oven"
        startButton.text = if (anythingCooking()) "Update cook" else "Start cooking"
        startButton.isEnabled = parts.isNotEmpty() && use.any { it }
        startButton.alpha = if (startButton.isEnabled) 1f else 0.4f
        stopButton.visibility = if (anythingCooking()) View.VISIBLE else View.INVISIBLE
    }

    /** Sends the whole plan: each probe that's out of the dock, and the oven. */
    private fun startCooking() {
        // Safety: if you've set a home Wi-Fi and you're not on it, confirm before turning the oven on remotely.
        if (use[OVEN] && awayFromHome()) {
            val home = vault.get("home.ssid"); val now = Wifi.ssid(this)
            val where = if (now != null) "You're on \"$now\", not your home Wi-Fi (\"$home\")."
                else "Couldn't confirm you're on your home Wi-Fi (\"$home\") — is Location turned on?"
            AlertDialog.Builder(this)
                .setTitle("You're not home")
                .setMessage("$where\n\nStarting this cook will turn the oven on remotely. Start anyway?")
                .setPositiveButton("Start anyway") { _, _ -> doStartCooking() }
                .setNegativeButton("Cancel", null).show()
            return
        }
        doStartCooking()
    }

    /** Whether a home Wi-Fi is set and the phone isn't on it (or the Wi-Fi can't be read). Off = never warns. */
    private fun awayFromHome(): Boolean {
        val home = vault.get("home.ssid") ?: return false
        val now = Wifi.ssid(this)
        return now == null || !now.equals(home, ignoreCase = true)
    }

    private fun doStartCooking() {
        Problems.step("Start cooking: probes ${planProbeF.toList()} oven ${planOvenMode.label} $planOvenF, use ${use.toList()}")
        reachedCooks.clear(); ovenAutoOff = false
        if (autoStop && android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFY)
        val d = device
        val sent = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        val commands = mutableListOf<Pair<String, () -> JSONObject>>()

        if (d != null && tm != null) {
            for (i in 0..1) {
                if (!use[i]) continue
                val p = probe(i) ?: continue
                val name = p.label ?: "Probe ${i + 1}"
                when {
                    p.isDocked -> skipped += "$name is in the dock"
                    p.state in setOf("searching", "lost", "disconnected", "unknown") -> skipped += "$name isn't connected"
                    else -> {
                        val f = planProbeF[i]
                        commands += "$name ${fmt(f)}" to { ThermoMaven.targetCommand(d, p, f * 10) }
                    }
                }
            }
        } else if (vault.tmEmail != null) skipped += "thermometer not connected"

        val o = oven
        val link = ovenLink
        when {
            !use[OVEN] -> {}
            link == null || o == null -> if (vault.hasGeSignIn) skipped += "oven not connected"
            !o.online -> skipped += "oven is offline"
            !o.remoteEnabled -> skipped += "oven: press Remote Enable on the range"
            else -> {
                val t = planOvenMode.fixedTempF ?: planOvenF
                if (link.start(planOvenMode, planOvenF)) {
                    sent += "oven ${planOvenMode.label} ${fmt(t)}"
                    ovenDirty = false
                } else skipped += "oven not ready yet"
            }
        }

        food?.let { lastUsed.set(it.name, currentSetup()) }
        Diag.log("app", "start cooking: probes=${commands.map { it.first }} sent=$sent skipped=$skipped")

        if (commands.isEmpty()) {
            if (sent.isEmpty() && skipped.isEmpty() && !use[0] && !use[1] && !use[OVEN]) skipped += "everything is switched off"
            report(sent, emptyList(), skipped)
            return
        }
        val client = tm ?: return
        tmIo.execute {
            val failed = mutableListOf<String>()
            for ((label, build) in commands) {
                try {
                    try {
                        client.send(build())
                    } catch (e: ApiException) {
                        if (!e.tokenExpired) throw e
                        loginTm(client, vault.tmEmail ?: throw e, vault.tmPasswordMd5 ?: throw e)
                        client.send(build())
                    }
                    sent += label
                } catch (e: SignInRefused) {
                    main.post { askTmSignIn("ThermoMaven says: ${e.message}") }
                    return@execute
                } catch (e: Throwable) {
                    Diag.error("tm", "send $label", e)
                    failed += "$label (${e.message})"
                }
            }
            main.post {
                if (failed.isEmpty()) { probeDirty[0] = false; probeDirty[1] = false }
                report(sent, failed, skipped)
            }
        }
    }

    private fun report(sent: List<String>, failed: List<String>, skipped: List<String>) {
        val lines = mutableListOf<String>()
        if (sent.isNotEmpty()) lines += "✓ " + sent.joinToString(", ")
        if (failed.isNotEmpty()) lines += "✗ Didn't send: " + failed.joinToString(", ")
        if (skipped.isNotEmpty()) lines += "Skipped: " + skipped.joinToString("; ")
        if (lines.isEmpty()) lines += "Nothing to start yet"
        setStatus(lines.joinToString("\n"))
        Toast.makeText(this, lines.joinToString("\n"), Toast.LENGTH_LONG).show()
        refreshBottom()
    }

    private fun confirmStop() {
        AlertDialog.Builder(this).setTitle("Stop everything?")
            .setMessage("Turns the oven off and finishes both probe cooks.")
            .setPositiveButton("Stop") { _, _ ->
                val d = device
                val client = tm
                if (oven?.isOn == true) ovenLink?.turnOff()
                if (d != null && client != null) {
                    val cooking = (0..1).mapNotNull { probe(it) }.filter { it.isCooking && it.cookUuid != null }
                    tmIo.execute {
                        cooking.forEach { p -> runCatching { client.send(ThermoMaven.finishCommand(d, p)) }.onFailure { Diag.error("tm", "finish", it) } }
                    }
                }
                toast("Stopping. The thermometer only ends a cook once the probe is out of the food.")
            }
            .setNegativeButton("Cancel", null).show()
    }

    /** The food list: each with the recommended setup and the one you last started. */
    private fun pickFood() {
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(4), dp(16), dp(4)) }
        val dialog = AlertDialog.Builder(this).setTitle("What are you cooking?")
            .setView(ScrollView(this).apply { addView(list) })
            .setNegativeButton("Close", null).create()
        val mine = myFoods.all()
        for (c in Presets.COOKS + mine) {
            val isMine = c in mine
            val last = lastUsed.get(c.name)
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(6), 0, dp(6)) }
            val names = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            names.addView(text((if (isMine) "★ " else "") + c.name, 16f, bold = true))
            if (c.note.isNotEmpty()) names.addView(text(c.note, 12f).apply { alpha = 0.7f })
            names.setOnClickListener { dialog.dismiss(); applySetup(c, last ?: c.recommended) }
            if (isMine) names.setOnLongClickListener {
                AlertDialog.Builder(this).setTitle("Remove ${c.name}?")
                    .setPositiveButton("Remove") { _, _ -> myFoods.remove(c.name); dialog.dismiss(); pickFood() }
                    .setNegativeButton("Cancel", null).show()
                true
            }
            row.addView(names, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(Button(this).apply {
                isAllCaps = false; textSize = 12f
                text = "Rec\n${fmt(c.probeF, unit = false)} · ${short(c.ovenMode)} ${fmt(c.ovenF, unit = false)}"
                setOnClickListener { dialog.dismiss(); applySetup(c, c.recommended) }
            }, LinearLayout.LayoutParams(dp(104), -2))
            row.addView(Button(this).apply {
                isAllCaps = false; textSize = 12f
                text = if (last != null) "Last\n${fmt(last.probe1F, unit = false)} · ${short(last.ovenMode)} ${fmt(last.ovenF, unit = false)}" else "Last\n—"
                isEnabled = last != null
                setOnClickListener { dialog.dismiss(); applySetup(c, last ?: c.recommended) }
            }, LinearLayout.LayoutParams(dp(104), -2).apply { leftMargin = dp(4) })
            list.addView(row)
        }
        list.addView(Button(this).apply {
            text = "+  Add a food"; isAllCaps = false; textSize = 16f
            setOnClickListener { dialog.dismiss(); addFood() }
        }, LinearLayout.LayoutParams(-1, dp(56)).apply { topMargin = dp(8) })
        list.addView(text("Rec = probes · oven. Tap a name for your last setup (or Rec if none)." +
            (if (mine.isNotEmpty()) " ★ = yours; hold to remove." else ""), 12f).apply {
            alpha = 0.6f; setPadding(0, dp(8), 0, 0)
        })
        dialog.show()
    }

    /**
     * Adds a food: type its name, pick a match from the built-in guide (which fills in the
     * temperatures), adjust anything, save. It joins the food list and is picked straight away.
     */
    private fun addFood() {
        var probeF = 165
        var mode = Ge.Mode.BAKE
        var ovenF = 350
        var note = ""
        val form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(8)) }
        val name = input("Food (e.g. duck breast, ribeye, lasagna)", InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        val suggestions = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val noteView = text("", 12f).apply { alpha = 0.7f }
        val probeStep = Stepper(compact = true) { probeF = it }.apply { set(probeF) }
        val ovenStep = Stepper(compact = true, stepF = 5, stepC = 5, minF = 170, maxF = 550) { ovenF = it }.apply { set(ovenF) }
        val modes = LinearLayout(this)
        fun buildModes() {
            modes.removeAllViews()
            for (m in Ge.Mode.values()) modes.addView(Button(this).apply {
                text = short(m); isAllCaps = false; textSize = 13f
                alpha = if (m == mode) 1f else 0.4f
                setOnClickListener { mode = m; buildModes() }
            }, LinearLayout.LayoutParams(0, dp(44), 1f))
        }
        buildModes()

        fun use(c: Cook) {
            probeF = c.probeF; mode = c.ovenMode; ovenF = c.ovenF; note = c.note
            probeStep.set(probeF); ovenStep.set(ovenF); buildModes()
            noteView.text = if (c.note.isNotEmpty()) "From the guide: ${c.name} · ${c.note}" else "From the guide: ${c.name}"
        }

        fun showSuggestions(q: String) {
            suggestions.removeAllViews()
            val found = FoodGuide.search(q, limit = 4)
            if (q.trim().length >= 2 && found.isEmpty()) {
                suggestions.addView(text("Not in the guide: set the temperatures below.", 12f).apply { alpha = 0.7f })
            }
            for (c in found) suggestions.addView(Button(this).apply {
                isAllCaps = false; textSize = 13f; gravity = Gravity.START or Gravity.CENTER_VERTICAL
                text = "${c.name}  ·  ${fmt(c.probeF)}  ·  ${short(c.ovenMode)} ${fmt(c.ovenF)}"
                setOnClickListener { use(c) }
            })
        }
        name.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                val q = s.toString()
                showSuggestions(q)
                // The best match fills in the temperatures as you type; tap another to change.
                FoodGuide.search(q, limit = 1).firstOrNull()?.let { use(it) }
            }
        })

        form.addView(name)
        form.addView(suggestions)
        form.addView(noteView)
        form.addView(text("Probe target", 12f).apply { alpha = 0.6f; setPadding(0, dp(8), 0, 0) })
        form.addView(probeStep.view)
        form.addView(text("Oven", 12f).apply { alpha = 0.6f; setPadding(0, dp(8), 0, 0) })
        form.addView(modes)
        form.addView(ovenStep.view)

        val dialog = AlertDialog.Builder(this).setTitle("Add a food")
            .setView(ScrollView(this).apply { addView(form) })
            .setPositiveButton("Save", null)
            .setNegativeButton("Cancel", null).create()
        dialog.setOnShowListener {
            // Check the name before closing.
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val n = name.text.toString().trim().replaceFirstChar { it.uppercase() }
                if (n.isEmpty()) return@setOnClickListener toast("Give the food a name")
                val cook = Cook(n, probeF, mode, ovenF, note)
                myFoods.add(cook)
                Diag.log("app", "added food: ${cook.name} ${cook.recommended.encode()}")
                dialog.dismiss()
                applySetup(cook, cook.recommended)
            }
        }
        dialog.show()
        name.requestFocus()
    }

    private fun short(m: Ge.Mode) = when (m) {
        Ge.Mode.BAKE -> "Bake"
        Ge.Mode.CONV_BAKE -> "Conv"
        Ge.Mode.AIR_FRY -> "Air"
        Ge.Mode.WARM -> "Warm"
    }

    // ------------------------------------------------------------------ ThermoMaven

    private fun connectProbes() {
        val email = vault.tmEmail ?: return
        val pw = vault.tmPasswordMd5
        if (pw == null) { Diag.log("tm", "no saved password; sign in again"); return }
        val region = vault.tmRegion ?: "US"
        setStatus("Connecting to the thermometer…")
        Diag.log("tm", "connecting: region $region, saved token ${vault.tmToken != null}")
        val attempt = ++tmAttempt
        // If nothing has shown up in 30 s, say so instead of spinning.
        main.postDelayed({
            if (attempt == tmAttempt && devices.isEmpty() && started) {
                Diag.log("tm", "watchdog: no thermometer data after 30 s (status: ${status.text})")
                setStatus("${status.text} — no thermometer data yet. ⋮ → Diagnostics shows what happened.")
            }
        }, 30_000)
        tmIo.execute {
            try {
                val client = ThermoMavenClient(region, vault.deviceSn, vault.tmToken)
                if (client.token == null) {
                    main.post { setStatus("Signing in to ThermoMaven…") }
                    loginTm(client, email, pw)
                }
                tm = client
                main.post { setStatus("Opening the live feed…"); refreshBottom() }
                val link = ProbeLink(client, region, { list -> main.post { onDevices(list) } }, { msg -> main.post { setStatus(msg) } })
                try {
                    link.connect()
                } catch (e: ApiException) {
                    if (!e.tokenExpired) throw e
                    Diag.log("tm", "token refused; signing in again")
                    loginTm(client, email, pw)
                    link.connect()
                }
                if (!started) { link.close(); return@execute }
                probeLink = link
                main.post { setStatus("Connected — waiting for the thermometer to report…") }
            } catch (e: SignInRefused) {
                Diag.log("tm", "sign-in refused: ${e.message}; asking for the password again")
                main.post { askTmSignIn("ThermoMaven says: ${e.message}") }
            } catch (e: Throwable) {
                Diag.error("tm", "connect", e)
                main.post { setStatus("Thermometer: ${e.message ?: e.javaClass.simpleName}") }
            }
        }
    }

    private fun loginTm(client: ThermoMavenClient, email: String, pwMd5: String) {
        val data = client.login(email, pwMd5)
        vault.tmToken = client.token
        Diag.log("tm", "signed in; unit=${data.optJSONObject("setting")?.optString("temperatureUnit")}")
        if (vault.get("unit.chosen") == null) {
            vault.celsius = data.optJSONObject("setting")?.optString("temperatureUnit") == "C"
        }
    }

    private fun onDevices(list: List<Device>) {
        val hadDevice = device != null
        devices = list
        if (status.text.startsWith("Connected") || status.text.startsWith("Opening")) setStatus("")
        for (i in 0..1) {
            val p = probe(i) ?: continue
            if (!probeDirty[i]) p.target?.let { planProbeF[i] = Math.round(it / 10.0).toInt() }
        }
        if (!hadDevice || probeCards.isEmpty()) renderProbeArea() else probeCards.forEach { it.refresh() }
        refreshBottom()
        checkAutoStop()
    }

    private fun renderProbeArea() {
        probeArea.removeAllViews()
        probeCards.clear()
        probeWait = null
        val full = LinearLayout.LayoutParams(-1, -2)
        if (!vault.hasTmSignIn) {
            probeArea.addView(tmSignInCard(), full)
            return
        }
        if (device == null) {
            probeArea.addView(card().apply {
                addView(text("Looking for your thermometer…", 17f, bold = true))
                probeWait = text(status.text.toString(), 14f).apply { setPadding(0, dp(6), 0, dp(6)) }
                addView(probeWait)
                addView(LinearLayout(this@MainActivity).apply {
                    addView(Button(this@MainActivity).apply {
                        text = "Retry"
                        setOnClickListener { probeLink?.close(); probeLink = null; connectProbes() }
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    addView(Button(this@MainActivity).apply {
                        text = "Diagnostics"
                        setOnClickListener { showDiagnostics() }
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                })
                addView(Button(this@MainActivity, null, android.R.attr.borderlessButtonStyle).apply {
                    text = "Change email or password"
                    setOnClickListener { askTmSignIn(null) }
                })
            }, full)
            return
        }
        for (i in 0..1) {
            val c = ProbeCard(i)
            probeCards += c
            probeArea.addView(c.view, LinearLayout.LayoutParams(0, -1, 1f).apply { if (i == 1) leftMargin = dp(10) })
            c.refresh()
        }
    }

    private fun tmSignInCard(): View = card().apply {
        addView(text("Sign in to ThermoMaven", 20f, bold = true))
        addView(text("The same email and password as the ThermoMaven app.", 14f).apply { alpha = 0.7f })
        tmSignInError?.let { addView(errorText(it)) }
        val email = input("Email", InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS).apply { setText(vault.tmEmail.orEmpty()) }
        val pw = input("Password", InputType.TYPE_TEXT_VARIATION_PASSWORD)
        val regions = listOf("US", "CA", "AU", "NZ", "UK", "IE", "DE", "FR", "NL", "ES", "IT", "SE", "ZA")
        val region = Spinner(this@MainActivity).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, regions)
            setSelection(regions.indexOf(vault.tmRegion ?: "US").coerceAtLeast(0))
        }
        addView(email); addView(pw); addView(region)
        if (vault.tmEmail != null) pw.requestFocus()
        addView(primaryButton("Sign in") {
            val e = email.text.toString().trim()
            val p = pw.text.toString()
            if (e.isEmpty() || p.isEmpty()) return@primaryButton toast("Enter your email and password")
            vault.tmEmail = e
            vault.tmPasswordMd5 = ThermoMaven.md5(p)
            vault.tmRegion = region.selectedItem as String
            vault.tmToken = null
            tmSignInError = null
            Diag.log("tm", "Sign in tapped (region ${vault.tmRegion})")
            renderProbeArea()
            connectProbes()
        })
    }

    /** One probe, half the width: its reading, its state and its planned target. */
    private inner class ProbeCard(private val index: Int) {
        val view = card(padding = 12)
        private val title = text("", 15f, bold = true)
        private val reading = text("", 40f, bold = true)
        private val state = text("", 12f).apply { alpha = 0.75f; maxLines = 2 }
        private val stepper = Stepper(compact = true) { planProbeF[index] = it; probeDirty[index] = true; refreshTargetLine() }
        private val targetLine = text("", 12f).apply { alpha = 0.75f; gravity = Gravity.CENTER }

        private val onOff = useSwitch(index) { refresh() }

        init {
            view.addView(LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(title, LinearLayout.LayoutParams(0, -2, 1f))
                addView(onOff)
            })
            view.addView(reading)
            view.addView(state)
            view.addView(text("Target", 12f).apply { alpha = 0.6f; setPadding(0, dp(6), 0, 0) })
            view.addView(stepper.view)
            view.addView(targetLine)
        }

        fun refresh() {
            val p = probe(index)
            title.text = p?.label ?: "Probe ${index + 1}"
            reading.text = p?.current?.let { fmt(Math.round(it / 10.0).toInt(), unit = false) } ?: "—"
            state.text = when {
                p == null -> "Not found"
                p.isDocked -> "In the dock"
                else -> p.stateText + (p.remainingSec?.takeIf { it > 0 }?.let { " · ${it / 60} min" } ?: "")
            } + (p?.battery?.let { " · $it%" } ?: "")
            stepper.set(planProbeF[index])
            onOff.isChecked = use[index]
            if (!use[index]) state.text = "Off: Start cooking leaves it out"
            view.alpha = if (!use[index]) 0.45f else if (p == null || p.isDocked) 0.6f else 1f
            refreshTargetLine()
        }

        private fun refreshTargetLine() {
            val p = probe(index)
            val now = p?.target?.let { Math.round(it / 10.0).toInt() }
            targetLine.text = when {
                p?.isCooking == true && now != null && now != planProbeF[index] -> "now ${fmt(now)} · tap Update"
                p?.isCooking == true && now != null -> "cooking to ${fmt(now)}"
                else -> ""
            }
        }
    }

    // ------------------------------------------------------------------ GE oven

    private fun connectOven() {
        val refresh = vault.geRefreshToken ?: return
        Diag.log("ge", "connecting with the saved sign-in")
        geIo.execute {
            try {
                val tokens = try {
                    GeAuth(http).refresh(refresh)
                } catch (e: ApiException) {
                    if (!e.tokenExpired) throw e
                    // The refresh token ran out: sign in again with the saved password.
                    Diag.log("ge", "saved sign-in expired; signing in again")
                    main.post { startGeLogin() }
                    return@execute
                }
                tokens.optString("refresh_token").takeIf { it.isNotBlank() }?.let { vault.geRefreshToken = it }
                openOvenLink(tokens.getString("access_token"))
            } catch (e: Throwable) {
                Diag.error("ge", "connect", e)
                main.post { setOvenNote("Oven: ${e.message ?: e.javaClass.simpleName}") }
            }
        }
    }

    private fun openOvenLink(accessToken: String) {
        val url = GeAuth(http).websocketUrl(accessToken)
        if (!started) return
        val link = GeOvenLink(http, { s -> main.post { onOven(s) } }) { msg ->
            main.post {
                setOvenNote(msg)
                // Reconnect after a dropped link, with a fresh token.
                if (msg.startsWith("Lost") && started) main.postDelayed({ if (started) connectOven() }, 5000)
            }
        }
        ovenLink?.close()
        ovenLink = link
        link.connect(url)
        main.post { refreshBottom() }
    }

    private fun onOven(s: OvenState) {
        oven = s
        if (!ovenDirty && s.isOn && s.targetF > 0) {
            planOvenF = s.targetF
            Ge.Mode.values().firstOrNull { it.code == s.modeCode }?.let { planOvenMode = it }
        }
        ovenCard?.refresh() ?: renderOvenArea()
        refreshBottom()
        checkAutoStop()
    }

    private fun startGeLogin() {
        startActivityForResult(
            Intent(this, GeLoginActivity::class.java)
                .putExtra("email", vault.geEmail)
                .putExtra("password", vault.gePassword),
            REQ_GE,
        )
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_GE) return
        val code = data?.getStringExtra("code")
        val refused = data?.getStringExtra("error")
        Diag.log("ge", "sign-in screen closed: result=$resultCode code=${code != null} refused=${refused != null}")
        if (refused != null) return askGeSignIn("GE says: $refused")
        if (code == null) {
            // Backed out, or it didn't finish: let them try again (or fix the password).
            if (vault.geRefreshToken == null) return askGeSignIn("GE sign-in didn't finish. Check the password and try again.")
            return setOvenNote("GE sign-in didn't finish. ⋮ → Diagnostics shows why.")
        }
        setOvenNote("Connecting to the oven…")
        geIo.execute {
            try {
                val tokens = GeAuth(http).exchangeCode(code)
                vault.geRefreshToken = tokens.optString("refresh_token").ifBlank { null }
                if (vault.geRefreshToken == null) Diag.log("ge", "no refresh token came back; will need to sign in each time")
                main.post { renderOvenArea(); setOvenNote("Connecting to the oven…") }
                openOvenLink(tokens.getString("access_token"))
            } catch (e: Throwable) {
                Diag.error("ge", "finish sign-in", e)
                main.post { setOvenNote("Oven: ${e.message ?: e.javaClass.simpleName}") }
            }
        }
    }

    private fun renderOvenArea() {
        ovenArea.removeAllViews()
        ovenCard = null
        if (!vault.hasGeSignIn) {
            // Compact, so it doesn't push the buttons off the screen.
            ovenArea.addView(card(padding = 12).apply {
                val row = LinearLayout(this@MainActivity).apply { gravity = Gravity.CENTER_VERTICAL }
                row.addView(text("Oven not connected", 15f, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
                row.addView(Button(this@MainActivity).apply {
                    text = "Connect GE oven"; isAllCaps = false
                    setOnClickListener { askGeSignIn(null) }
                })
                addView(row)
            })
            return
        }
        val c = OvenCard()
        ovenCard = c
        ovenArea.addView(c.view)
        c.refresh()
    }

    private fun setOvenNote(msg: String) {
        ovenCard?.note(msg) ?: toast(msg)
    }

    /** The GE sign-in form, as a dialog (email kept; [error] shown in red). */
    private fun askGeSignIn(error: String?) {
        ovenLink?.close(); ovenLink = null; oven = null
        vault.gePassword = null; vault.geRefreshToken = null
        renderOvenArea(); refreshBottom()
        val form = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        form.addView(text("Your SmartHQ (GE Appliances app) email and password. Saved encrypted on this phone so it stays signed in.", 14f).apply { alpha = 0.7f })
        error?.let { form.addView(errorText(it)) }
        val email = input("Email", InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS).apply { setText(vault.geEmail.orEmpty()) }
        val pw = input("Password", InputType.TYPE_TEXT_VARIATION_PASSWORD)
        form.addView(email); form.addView(pw)
        if (vault.geEmail != null) pw.requestFocus()
        AlertDialog.Builder(this).setTitle("Connect your GE oven").setView(form)
            .setPositiveButton("Connect") { _, _ ->
                val e = email.text.toString().trim()
                val p = pw.text.toString()
                if (e.isEmpty() || p.isEmpty()) return@setPositiveButton toast("Enter your email and password")
                vault.geEmail = e
                vault.gePassword = p
                Diag.log("ge", "Connect oven tapped")
                startGeLogin()
            }
            .setNegativeButton("Cancel", null).show()
    }

    /** The oven, full width but short: reading and state, mode, target. */
    private inner class OvenCard {
        val view = card(padding = 12)
        private val title = text("Oven", 15f, bold = true)
        private val state = text("", 12f).apply { alpha = 0.75f }
        private val reading = text("", 34f, bold = true)
        private val remote = text("", 12f).apply { setTextColor(0xFFE0A030.toInt()) }
        private val modes = LinearLayout(this@MainActivity)
        private val stepper = Stepper(compact = true, stepF = 5, stepC = 5, minF = 170, maxF = 550) {
            planOvenF = it; ovenDirty = true
        }
        private var noteText: String? = null
        private val onOff = useSwitch(OVEN) { refresh() }

        init {
            val top = LinearLayout(this@MainActivity).apply { gravity = Gravity.CENTER_VERTICAL }
            val left = LinearLayout(this@MainActivity).apply { orientation = LinearLayout.VERTICAL }
            left.addView(LinearLayout(this@MainActivity).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(title)
                addView(onOff, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(8) })
            })
            left.addView(state)
            top.addView(left, LinearLayout.LayoutParams(0, -2, 1f))
            top.addView(reading)
            view.addView(top)
            view.addView(remote)
            view.addView(modes, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(4) })
            view.addView(stepper.view)
        }

        private fun buildModes() {
            modes.removeAllViews()
            for (m in Ge.Mode.values()) {
                modes.addView(Button(this@MainActivity).apply {
                    text = short(m); isAllCaps = false; textSize = 13f
                    alpha = if (m == planOvenMode) 1f else 0.4f
                    setOnClickListener { planOvenMode = m; ovenDirty = true; refresh() }
                }, LinearLayout.LayoutParams(0, -1, 1f))
            }
        }

        fun note(msg: String) { noteText = msg; refresh() }

        fun refresh() {
            val s = oven ?: OvenState(name = "Oven")
            title.text = s.name
            state.text = noteText?.takeIf { !s.online } ?: when {
                oven == null -> "Connecting…"
                !s.online -> "Offline"
                s.isOn -> "${Ge.stateText(s.stateHex)} · set to ${fmt(s.targetF)}"
                else -> Ge.stateText(s.stateHex)
            }
            onOff.isChecked = use[OVEN]
            if (!use[OVEN]) state.text = "Off: Start cooking won't turn it on"
            view.alpha = if (use[OVEN]) 1f else 0.45f
            reading.text = s.displayF?.let { fmt(it, unit = false) } ?: "—"
            remote.text = if (s.online && !s.remoteEnabled) "Press Remote Enable on the range to start it from here" else ""
            remote.visibility = if (remote.text.isEmpty()) View.GONE else View.VISIBLE
            buildModes()
            stepper.view.visibility = if (planOvenMode.fixedTempF != null) View.INVISIBLE else View.VISIBLE
            stepper.set(planOvenF)
        }
    }

    // ------------------------------------------------------------------ Shared pieces

    /** The on/off switch for probe 1, probe 2 or the oven ([OVEN]). */
    private fun useSwitch(index: Int, changed: () -> Unit) = Switch(this).apply {
        isChecked = use[index]
        contentDescription = if (index == OVEN) "Use the oven" else "Use probe ${index + 1}"
        setOnCheckedChangeListener { _, on ->
            if (use[index] == on) return@setOnCheckedChangeListener
            use[index] = on
            Diag.log("app", "${contentDescription}: $on")
            changed()
            refreshBottom()
        }
    }

    /** − value + control. Holds whole °F; steps in the display unit. Tap the value to type one. */
    private inner class Stepper(
        compact: Boolean = false,
        private val stepF: Int = 1,
        private val stepC: Int = 1,
        private val minF: Int = 50,
        private val maxF: Int = 572,
        private val changed: (Int) -> Unit,
    ) {
        private var valueF = 165
        private val compactText = compact
        private val value = text("", if (compact) 24f else 34f, bold = true).apply { gravity = Gravity.CENTER; maxLines = 1 }
        val view = LinearLayout(this@MainActivity).apply { gravity = Gravity.CENTER_VERTICAL }
        private val size = if (compact) 48 else 72

        init {
            view.addView(roundButton("−") { step(-1) })
            view.addView(value, LinearLayout.LayoutParams(0, -2, 1f))
            view.addView(roundButton("+") { step(+1) })
            value.setOnClickListener { typeIn() }
        }

        // In the half-width cards "175°F" would wrap, so compact steppers leave the unit off.
        fun set(f: Int) { valueF = f; value.text = fmt(f, unit = !compactText) }

        private fun step(dir: Int) {
            val next = if (vault.celsius) {
                val c = Math.round(Temp.fToC(valueF.toDouble())).toInt() + dir * stepC
                Math.round(Temp.cToF(c.toDouble())).toInt()
            } else valueF + dir * stepF
            set(next.coerceIn(minF, maxF)); changed(valueF)
        }

        private fun typeIn() {
            val field = EditText(this@MainActivity).apply {
                inputType = InputType.TYPE_CLASS_NUMBER
                setText(Temp.display(valueF * 10, vault.celsius).toString()); selectAll()
            }
            AlertDialog.Builder(this@MainActivity).setTitle("Target (${unit()})").setView(field)
                .setPositiveButton("OK") { _, _ ->
                    val n = field.text.toString().toIntOrNull() ?: return@setPositiveButton
                    val f = if (vault.celsius) Math.round(Temp.cToF(n.toDouble())).toInt() else n
                    set(f.coerceIn(minF, maxF)); changed(valueF)
                }
                .setNegativeButton("Cancel", null).show()
        }

        private fun roundButton(label: String, onTap: () -> Unit) = Button(this@MainActivity).apply {
            text = label; textSize = if (size < 60) 22f else 28f
            setPadding(0, 0, 0, 0)
            layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
            setOnClickListener { onTap() }
            // Hold to keep stepping.
            setOnLongClickListener {
                val repeat = object : Runnable {
                    override fun run() { if (isPressed) { onTap(); main.postDelayed(this, 80) } }
                }
                main.post(repeat); true
            }
        }
    }

    private fun showMenu(anchor: View) {
        PopupMenu(this, anchor).apply {
            menu.add(if (vault.celsius) "Show °F" else "Show °C")
            menu.add(if (autoStop) "✓ Auto-stop at target" else "Auto-stop at target (off)")
            menu.add(if (vault.get("home.ssid") != null) "Home Wi-Fi (on)" else "Home Wi-Fi (off)")
            menu.add("Probes at another house")
            menu.add("Diagnostics")
            menu.add("Problem reports")
            menu.add("Check for updates")
            menu.add("Bluetooth recorder")
            if (vault.tmEmail != null) menu.add("Change ThermoMaven sign-in")
            menu.add(if (vault.geEmail != null || vault.geRefreshToken != null) "Change GE sign-in" else "Connect GE oven")
            if (vault.tmEmail != null) menu.add("Sign out of ThermoMaven")
            if (vault.geEmail != null || vault.geRefreshToken != null) menu.add("Remove GE oven")
            setOnMenuItemClickListener { item ->
                when (item.title.toString()) {
                    "Show °F", "Show °C" -> {
                        vault.celsius = !vault.celsius; vault.put("unit.chosen", "1")
                        renderProbeArea(); renderOvenArea(); refreshBottom()
                    }
                    "✓ Auto-stop at target", "Auto-stop at target (off)" -> {
                        autoStop = !autoStop
                        Problems.step("auto-stop ${if (autoStop) "on" else "off"}")
                        toast(if (autoStop) "Auto-stop on: probes finish and the oven turns off at the target"
                        else "Auto-stop off: the oven keeps going at the target")
                        checkAutoStop()
                    }
                    "Home Wi-Fi (on)", "Home Wi-Fi (off)" -> homeWifiDialog()
                    "Probes at another house" -> awayHelpDialog()
                    "Diagnostics" -> showDiagnostics()
                    "Problem reports" -> showProblems()
                    "Check for updates" -> Updater.check(this@MainActivity, quiet = false)
                    "Bluetooth recorder" -> openBluetoothRecorder()
                    "Change ThermoMaven sign-in" -> askTmSignIn(null)
                    "Change GE sign-in", "Connect GE oven" -> askGeSignIn(null)
                    "Sign out of ThermoMaven" -> {
                        probeLink?.close(); probeLink = null; tm = null; devices = emptyList()
                        vault.tmEmail = null; vault.tmPasswordMd5 = null; vault.tmToken = null
                        renderProbeArea(); refreshBottom()
                    }
                    "Remove GE oven" -> {
                        ovenLink?.close(); ovenLink = null; oven = null
                        vault.geEmail = null; vault.gePassword = null; vault.geRefreshToken = null
                        renderOvenArea(); refreshBottom()
                    }
                }
                true
            }
            show()
        }
    }

    /** Back to the ThermoMaven sign-in form (email kept), forgetting the saved password. */
    private fun askTmSignIn(error: String?) {
        probeLink?.close(); probeLink = null; tm = null; devices = emptyList()
        vault.tmPasswordMd5 = null; vault.tmToken = null
        tmSignInError = error
        setStatus(error ?: "")
        renderProbeArea(); refreshBottom()
    }

    private fun errorText(msg: String) = text(msg, 15f, bold = true).apply {
        setTextColor(0xFFE03131.toInt()); setPadding(0, dp(6), 0, dp(4))
    }

    // ------------------------------------------------------------------ Bluetooth recorder

    /** Settings for the home Wi-Fi: see the saved one, set it to the network you're on, or turn it off. */
    private fun homeWifiDialog() {
        val home = vault.get("home.ssid")
        val now = Wifi.ssid(this)
        val msg = buildString {
            append(if (home != null) "Home Wi-Fi: \"$home\".\n\n" else "No home Wi-Fi set.\n\n")
            append("When you start a cook away from your home Wi-Fi, the app asks \"are you sure?\" before turning the oven on, so it can't start by accident while you're out.\n\n")
            append(if (now != null) "You're on \"$now\" right now."
                else "Can't read your Wi-Fi right now — connect to Wi-Fi and turn on Location, then try again.")
        }
        val b = AlertDialog.Builder(this).setTitle("Home Wi-Fi").setMessage(msg)
        b.setPositiveButton(if (now != null) "Use \"$now\"" else "Use my Wi-Fi") { _, _ -> setHomeWifiFromCurrent() }
        if (home != null) b.setNeutralButton("Turn off") { _, _ -> vault.put("home.ssid", null); toast("Home Wi-Fi check turned off") }
        b.setNegativeButton("Close", null)
        b.show()
    }

    /** Explains how to use the probes away from home — the base's Wi-Fi is set in ThermoMaven's own app, not here. */
    private fun awayHelpDialog() {
        AlertDialog.Builder(this).setTitle("Using the probes away from home")
            .setMessage("The probes don't reach the internet themselves — they talk to the base (the dock), and the " +
                "BASE is what sends readings to ThermoMaven's cloud over Wi-Fi. This app just reads that cloud, so your " +
                "phone can be on any network.\n\n" +
                "The catch: the base only knows YOUR home Wi-Fi. At another house that network isn't there, so the base " +
                "has no internet and nothing shows up — it can't use cell data on its own.\n\n" +
                "Best fix — use your phone's hotspot (works anywhere):\n" +
                "1. Turn on your phone's hotspot (set it to 2.4 GHz).\n" +
                "2. In the ThermoMaven app, run the base's Wi-Fi setup once and pick your hotspot as its network.\n" +
                "3. From then on, wherever you are, turn the hotspot on — the base joins it and goes online through your " +
                "cell data, and the probes appear here.\n\n" +
                "Or just add the other house's Wi-Fi to the base in the ThermoMaven app (you'll need their password).\n\n" +
                "The base's Wi-Fi setup is done over Bluetooth by ThermoMaven's own app — they don't publish how, and " +
                "Android won't hand any app your saved Wi-Fi passwords, so this app can't change it for you.")
            .setPositiveButton("Got it", null).show()
    }

    private fun setHomeWifiFromCurrent() {
        if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION), REQ_WIFI)
            return
        }
        val now = Wifi.ssid(this)
        if (now == null) { typeHomeWifi(); return }
        vault.put("home.ssid", now)
        toast("Home Wi-Fi set to \"$now\"")
    }

    /** Fallback for when Android won't reveal the network name: let them type it. */
    private fun typeHomeWifi() {
        val field = EditText(this).apply {
            setText(vault.get("home.ssid").orEmpty()); hint = "Home Wi-Fi name"; isSingleLine = true
            setPadding(dp(20), dp(12), dp(20), dp(12))
        }
        AlertDialog.Builder(this)
            .setTitle("Type your home Wi-Fi name")
            .setMessage("Android wouldn't hand the app your network name. Make sure Location is on and the app's Location is set to \"Precise\" (Settings › Apps › Probity › Permissions › Location). Or just type it exactly as it shows in Wi-Fi settings.")
            .setView(field)
            .setPositiveButton("Save") { _, _ ->
                val name = field.text.toString().trim()
                if (name.isNotBlank()) { vault.put("home.ssid", name); toast("Home Wi-Fi set to \"$name\"") }
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun blePermissions(): Array<String> = if (android.os.Build.VERSION.SDK_INT >= 31)
        arrayOf(android.Manifest.permission.BLUETOOTH_SCAN, android.Manifest.permission.BLUETOOTH_CONNECT)
    else arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION)

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_WIFI) {
            if (grantResults.isNotEmpty() && grantResults.all { it == android.content.pm.PackageManager.PERMISSION_GRANTED }) setHomeWifiFromCurrent()
            else toast("Reading your Wi-Fi name needs the Location permission")
            return
        }
        if (requestCode != REQ_BLE) return
        if (grantResults.isNotEmpty() && grantResults.all { it == android.content.pm.PackageManager.PERMISSION_GRANTED }) {
            openBluetoothRecorder()
        } else toast("The recorder needs the Nearby devices (Bluetooth) permission")
    }

    /** What the cloud says right now, for lining up against the Bluetooth bytes. */
    private fun cloudSummary(): String = device?.let { d ->
        d.probes.joinToString("; ") { p ->
            "${p.color} ${p.current?.let { "%.1f°F".format(it / 10.0) } ?: "—"} ambient ${p.ambient?.let { "%.1f°F".format(it / 10.0) } ?: "—"} " +
                "target ${p.target?.let { "%.0f°F".format(it / 10.0) } ?: "—"} ${p.state} battery ${p.battery ?: "—"}"
        } + " · base battery ${d.battery ?: "—"}"
    } ?: "no cloud reading (not connected)"

    /**
     * Records what the thermometer sends over Bluetooth into the diagnostics log, so the format
     * can be worked out and Bluetooth readings added. Only listens; never sends a command.
     */
    private fun openBluetoothRecorder() {
        val missing = blePermissions().filter { checkSelfPermission(it) != android.content.pm.PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) return requestPermissions(missing.toTypedArray(), REQ_BLE)
        val cap = ble ?: BleCapture(this) { cloudSummary() }.also { ble = it }
        if (!cap.available) return toast("This phone has no Bluetooth")
        if (!cap.enabled) return toast("Turn on Bluetooth first")

        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(8)) }
        box.addView(text("ThermoMaven doesn't publish how the thermometer talks over Bluetooth. This records what " +
            "it sends, so Bluetooth readings can be added. It only listens and never changes anything.\n\n" +
            "1. Close the ThermoMaven app (the thermometer may talk to one phone at a time).\n" +
            "2. Take a probe out of the dock and warm it in your hand, so the numbers change.\n" +
            "3. Tap Search, then your thermometer. Let it record 3–5 minutes.\n" +
            "4. Stop, then ⋮ → Diagnostics → Share." +
            (if (android.os.Build.VERSION.SDK_INT < 31) "\n\nThis phone also needs Location turned on to search." else ""), 14f))
        val status = text("", 14f, bold = true).apply { setPadding(0, dp(10), 0, dp(4)) }
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val search = Button(this).apply { text = "Search"; isAllCaps = false }
        val stop = Button(this).apply { text = "Stop recording"; isAllCaps = false; visibility = View.GONE }
        box.addView(search); box.addView(status); box.addView(list); box.addView(stop)

        search.setOnClickListener {
            search.isEnabled = false
            list.removeAllViews()
            status.text = "Searching…"
            cap.scan(12, { found ->
                list.removeAllViews()
                for (f in found.take(12)) list.addView(Button(this).apply {
                    isAllCaps = false; gravity = Gravity.START or Gravity.CENTER_VERTICAL
                    text = (if (f.likely) "★ " else "") + "${f.name}  (signal ${f.rssi})"
                    setOnClickListener {
                        list.removeAllViews(); search.isEnabled = false; stop.visibility = View.VISIBLE
                        cap.record(f, 10 * 60) { msg -> status.text = msg }
                    }
                })
            }) {
                search.isEnabled = true
                status.text = if (list.childCount == 0) "Nothing found. Is the thermometer on and nearby?"
                    else "Tap your thermometer (★ = looks like one):"
            }
        }
        stop.setOnClickListener {
            cap.stop()
            stop.visibility = View.GONE; search.isEnabled = true
            status.text = "Recorded ${cap.lines} lines. Now ⋮ → Diagnostics → Share."
        }
        AlertDialog.Builder(this).setTitle("Bluetooth recorder")
            .setView(ScrollView(this).apply { addView(box) })
            .setNegativeButton("Close", null)
            .setOnDismissListener { cap.stop() }
            .show()
    }

    /** The log, with Share (to send it to whoever is fixing things) and Clear. */
    // ------------------------------------------------------------------ Auto-stop

    /** After each report: finish the probes that hit their target, then the oven once all have. */
    private fun checkAutoStop() {
        try {
            if (autoStop) runAutoStop()
            updateWatch()
        } catch (e: Exception) {
            Problems.show(this, "Auto-stop had a problem", "Auto-stop › checking the probes", e,
                extra = "probes: ${cloudSummary()}\noven: ${oven}\n\n" + Diag.text().takeLast(3000))
        }
    }

    private fun runAutoStop() {
        val probes = (0..1).map { probe(it) }
        val plan = AutoStop.decide(probes, use, oven?.isOn == true, reachedCooks, ovenAutoOff)
        if (plan.reachedNow.isEmpty() && !plan.ovenOff) return
        val said = mutableListOf<String>()
        val d = device
        val client = tm
        for (p in plan.reachedNow) {
            reachedCooks += AutoStop.key(p)
            val name = p.label ?: "Probe ${p.number}"
            val temp = (p.current ?: p.target)?.let { fmt(Math.round(it / 10.0).toInt()) } ?: ""
            said += "$name reached $temp".trim()
            Diag.log("auto", "$name reached target (${p.current}/${p.target} ${p.state}); finishing its cook")
            Problems.step("auto-stop: $name reached $temp")
            if (d != null && client != null && p.cookUuid != null) tmIo.execute {
                runCatching { client.send(ThermoMaven.finishCommand(d, p)) }.onFailure { Diag.error("auto", "finish $name", it) }
            }
        }
        if (plan.ovenOff) {
            val link = ovenLink
            val ok = link?.turnOff() == true
            Diag.log("auto", "all probes at target; oven off sent=$ok")
            Problems.step("auto-stop: oven off ${if (ok) "sent" else "FAILED"}")
            if (ok) { ovenAutoOff = true; said += "oven turned off" }
            else said += "couldn't turn the oven off: turn it off yourself"
        } else if (oven?.isOn == true && use[OVEN] && plan.reachedNow.isNotEmpty()) said += "oven stays on for the other probe"
        val what = food?.name ?: "Cook"
        val text = said.joinToString(" · ") + ". Take it out: the thermometer ends the cook once the probe is out."
        CookWatch.alert(this, "✅ $what is done", text)
        setStatus("✅ " + said.joinToString(" · "))
        refreshBottom()
    }

    /** Keeps the app running in the background while something cooks (and auto-stop is on). */
    private fun updateWatch() {
        val cooking = (0..1).any { probe(it)?.isCooking == true } || oven?.isOn == true
        if (autoStop && cooking) {
            val targets = (0..1).mapNotNull { i -> probe(i)?.takeIf { use[i] && it.isCooking }?.target?.let { fmt(Math.round(it / 10.0).toInt()) } }
            val text = if (targets.isEmpty()) "Oven on" else "Auto-stop at " + targets.joinToString(" / ") +
                (if (use[OVEN] && oven?.isOn == true) ": oven off when done" else "")
            if (!CookWatch.running || text != watchText) { watchText = text; CookWatch.start(this, text) }
        } else if (CookWatch.running) {
            CookWatch.stop(this)
            if (!started) { probeLink?.close(); probeLink = null; ovenLink?.close(); ovenLink = null }
        }
    }

    private var watchText = ""

    private fun showProblems() {
        val list = Problems.all(this)
        if (list.isEmpty()) { toast("No problem reports"); return }
        val titles = list.map { r -> r.lineSequence().firstOrNull { it.startsWith("WHERE") }?.removePrefix("WHERE: ") ?: "Report" }
        AlertDialog.Builder(this).setTitle("Problem reports (tap one to copy)")
            .setItems(titles.toTypedArray()) { _, i -> Problems.copy(this, list[i]) }
            .setNeutralButton("Clear") { _, _ -> Problems.clear(this) }
            .setNegativeButton("Close", null).show()
    }

    private fun showDiagnostics() {
        Diag.log("app", "state: thermometer=${status.text} devices=${devices.size} probes=${devices.sumOf { it.probes.size }} " +
            "ovenSignedIn=${vault.geRefreshToken != null} oven=${oven?.let { "${it.online}/${it.stateHex}/${it.modeCode}/${it.targetF}" }} " +
            "plan=${currentSetup().encode()} food=${food?.name}")
        val body = TextView(this).apply {
            text = Diag.text().ifEmpty { "(empty)" }
            typeface = Typeface.MONOSPACE; textSize = 11f; setTextIsSelectable(true)
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        val scroll = ScrollView(this).apply { addView(body) }
        AlertDialog.Builder(this).setTitle("Diagnostics").setView(scroll)
            .setPositiveButton("Share") { _, _ ->
                startActivity(Intent.createChooser(
                    Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_SUBJECT, "Probity diagnostics")
                        .putExtra(Intent.EXTRA_TEXT, Diag.text()),
                    "Share diagnostics",
                ))
            }
            .setNeutralButton("Clear") { _, _ -> Diag.clear() }
            .setNegativeButton("Close", null)
            .show()
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun unit() = if (vault.celsius) "°C" else "°F"

    /** Whole °F, shown in the chosen unit. */
    private fun fmt(f: Int, unit: Boolean = true): String =
        Temp.display(f * 10, vault.celsius).toString() + if (unit) unit() else "°"

    private fun setStatus(msg: String) {
        status.text = msg
        probeWait?.apply {
            text = msg
            // Errors in red, so they don't look like "still working".
            setTextColor(if (msg.startsWith("Thermometer:") || msg.contains("no thermometer data")) 0xFFE03131.toInt() else status.currentTextColor)
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun text(s: String, size: Float, bold: Boolean = false) = TextView(this).apply {
        text = s; textSize = size
        // The theme's main text color (black in light mode, white in dark), not the grey default.
        setTextAppearance(android.R.style.TextAppearance_DeviceDefault)
        textSize = size
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun input(hint: String, variation: Int) = EditText(this).apply {
        this.hint = hint; inputType = InputType.TYPE_CLASS_TEXT or variation; setSingleLine()
    }

    private fun primaryButton(label: String, onTap: () -> Unit) = Button(this).apply {
        text = label
        layoutParams = LinearLayout.LayoutParams(-1, dp(56)).apply { topMargin = dp(8) }
        setOnClickListener { onTap() }
    }

    private fun card(padding: Int = 16) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(padding), dp(padding - 2), dp(padding), dp(padding - 2))
        background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(0x1F888888) }
    }

    companion object {
        private const val REQ_GE = 7
        private const val REQ_BLE = 8
        /** Index of the oven in [use]; 0 and 1 are the probes. */
        private const val OVEN = 2
        private const val REQ_NOTIFY = 31
        private const val REQ_WIFI = 9
    }
}
