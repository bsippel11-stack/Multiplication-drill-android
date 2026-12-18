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
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import okhttp3.OkHttpClient
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MainActivity : Activity() {

    private val main = Handler(Looper.getMainLooper())
    // Separate threads, so a stuck thermometer step can't hold up the oven or the other way round.
    private val tmIo = Executors.newSingleThreadExecutor()
    private val geIo = Executors.newSingleThreadExecutor()
    private lateinit var vault: Vault
    private lateinit var lastUsed: LastUsed
    private val http = OkHttpClient.Builder().pingInterval(0, TimeUnit.SECONDS).build()

    private lateinit var status: TextView
    private lateinit var probeArea: LinearLayout
    private lateinit var ovenArea: LinearLayout

    // ThermoMaven
    private var tm: ThermoMavenClient? = null
    private var probeLink: ProbeLink? = null
    private var devices: List<Device> = emptyList()
    private val probeCards = LinkedHashMap<String, ProbeCard>()

    // GE
    private var ovenLink: GeOvenLink? = null
    private var oven: OvenState? = null
    private var ovenCard: OvenCard? = null
    private var started = false
    private var tmAttempt = 0
    private var ovenNote: TextView? = null
    private var probeWait: TextView? = null
    private var tmSignInError: String? = null
    private var geSignInError: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Diag.init(this)
        vault = Vault(this)
        lastUsed = LastUsed(vault.prefs)

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(20), dp(16), dp(32)) }
        val header = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(text("Grill Temps", 26f, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(Button(this, null, android.R.attr.borderlessButtonStyle).apply {
            text = "⋮"; textSize = 24f
            setOnClickListener { showMenu(this) }
        })
        root.addView(header)
        status = text("", 14f).apply { alpha = 0.7f }
        root.addView(status)
        probeArea = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        ovenArea = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(probeArea)
        root.addView(ovenArea)
        setContentView(ScrollView(this).apply { isFillViewport = true; addView(root) })

        renderProbeArea()
        renderOvenArea()
    }

    override fun onStart() {
        super.onStart()
        started = true
        connectProbes()
        connectOven()
    }

    override fun onStop() {
        started = false
        probeLink?.close(); probeLink = null
        ovenLink?.close(); ovenLink = null
        super.onStop()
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
                main.post { setStatus("Opening the live feed…") }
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

    /** Sends a ThermoMaven command, signing in again once if the token has expired. */
    private fun sendTm(command: () -> org.json.JSONObject, done: String) {
        val client = tm ?: return toast("Not connected yet")
        tmIo.execute {
            try {
                try {
                    Diag.log("tm", "sending: ${command().optJSONObject("cmdData")}")
                    client.send(command())
                } catch (e: ApiException) {
                    if (!e.tokenExpired) throw e
                    loginTm(client, vault.tmEmail ?: throw e, vault.tmPasswordMd5 ?: throw e)
                    client.send(command())
                }
                main.post { toast(done) }
            } catch (e: SignInRefused) {
                main.post { askTmSignIn("ThermoMaven says: ${e.message}") }
            } catch (e: Throwable) {
                Diag.error("tm", "send", e)
                main.post { toast("Didn't send: ${e.message}") }
            }
        }
    }

    private fun onDevices(list: List<Device>) {
        val before = devices.flatMap { d -> d.probes.map { "${d.id}/${it.color}" } }
        devices = list
        val after = list.flatMap { d -> d.probes.map { "${d.id}/${it.color}" } }
        if (before != after || probeCards.isEmpty()) renderProbeArea()
        for (d in list) for (p in d.probes) probeCards["${d.id}/${p.color}"]?.bind(d, p)
    }

    private fun renderProbeArea() {
        probeArea.removeAllViews()
        probeCards.clear()
        probeWait = null
        if (vault.tmEmail == null || vault.tmPasswordMd5 == null) {
            probeArea.addView(tmSignInCard())
            return
        }
        if (devices.isEmpty()) {
            probeArea.addView(card().apply {
                addView(text("Looking for your thermometer…", 18f, bold = true))
                probeWait = text(status.text.toString(), 15f).apply { setPadding(0, dp(6), 0, dp(6)) }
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
            })
            return
        }
        for (d in devices) for (p in d.probes) {
            val c = ProbeCard()
            probeCards["${d.id}/${p.color}"] = c
            probeArea.addView(c.view)
            c.bind(d, p)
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
        if (vault.tmEmail != null) pw.requestFocus()
        addView(email); addView(pw); addView(region)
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

    /** One probe: what it reads, and the target to set. */
    private inner class ProbeCard {
        val view = card()
        private val title = text("", 20f, bold = true)
        private val state = text("", 14f).apply { alpha = 0.75f }
        private val reading = text("", 44f, bold = true)
        private val targetNow = text("", 14f).apply { alpha = 0.75f }
        private val stepper = Stepper { pendingF = it; dirty = true; refreshButton() }
        private val food = Button(this@MainActivity).apply { isAllCaps = false }
        private val send = Button(this@MainActivity)
        private val finish = Button(this@MainActivity, null, android.R.attr.borderlessButtonStyle).apply { text = "Finish cook" }
        private var device: Device? = null
        private var probe: Probe? = null
        private var pendingF = 165
        private var dirty = false
        private var preset: Preset? = null

        init {
            view.addView(title); view.addView(state)
            val row = LinearLayout(this@MainActivity).apply { gravity = Gravity.BOTTOM }
            row.addView(reading)
            row.addView(targetNow, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(12); bottomMargin = dp(10) })
            view.addView(row)
            view.addView(text("Target", 14f).apply { alpha = 0.75f; setPadding(0, dp(8), 0, 0) })
            view.addView(stepper.view)
            view.addView(food, LinearLayout.LayoutParams(-1, -2))
            view.addView(send, LinearLayout.LayoutParams(-1, dp(56)).apply { topMargin = dp(8) })
            view.addView(finish, LinearLayout.LayoutParams(-1, -2))
            food.setOnClickListener {
                pickPreset("Quick picks — probe", Presets.FOOD, "probe") { p, tempF ->
                    preset = p; pendingF = tempF; dirty = true; refresh()
                }
            }
            send.setOnClickListener {
                val d = device ?: return@setOnClickListener
                val pr = probe ?: return@setOnClickListener
                val tempF = pendingF
                preset?.let { lastUsed.set("probe", it.name, tempF) }
                dirty = false
                sendTm({ ThermoMaven.targetCommand(d, pr, tempF * 10) },
                    "${pr.label ?: "Probe ${pr.number}"} set to ${fmt(tempF)}")
            }
            finish.setOnClickListener {
                val d = device ?: return@setOnClickListener
                val pr = probe ?: return@setOnClickListener
                sendTm({ ThermoMaven.finishCommand(d, pr) }, "Finishing the cook")
            }
        }

        fun bind(d: Device, p: Probe) {
            device = d; probe = p
            if (!dirty) p.target?.let { pendingF = Math.round(it / 10.0).toInt() }
            refresh()
        }

        private fun refresh() {
            val p = probe ?: return
            title.text = p.label ?: "Probe ${p.number}"
            val battery = p.battery?.let { " · battery $it%" } ?: ""
            val left = p.remainingSec?.takeIf { it > 0 }?.let { " · about ${it / 60} min left" } ?: ""
            state.text = p.stateText + battery + left
            reading.text = p.current?.let { fmt(Math.round(it / 10.0).toInt(), unit = false) } ?: "—"
            targetNow.text = p.target?.let { "set to ${fmt(Math.round(it / 10.0).toInt())}" } ?: ""
            stepper.set(pendingF)
            food.text = preset?.let { "🍖  ${it.name}" } ?: "🍖  Quick picks…"
            finish.visibility = if (p.isCooking && p.cookUuid != null) View.VISIBLE else View.GONE
            refreshButton()
        }

        private fun refreshButton() {
            val p = probe ?: return
            val same = p.isCooking && p.target != null && Math.round(p.target / 10.0).toInt() == pendingF
            send.text = when {
                same -> "Target is ${fmt(pendingF)}"
                p.isCooking -> "Change target to ${fmt(pendingF)}"
                else -> "Start cook at ${fmt(pendingF)}"
            }
            send.isEnabled = !same
            if (p.isDocked) state.text = "In the dock — take it out to start a cook"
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
        val link = GeOvenLink(http, { s -> main.post { oven = s; ovenCard?.bind(s) ?: renderOvenArea() } }) { msg ->
            main.post {
                setOvenNote(msg)
                // Reconnect after a dropped link, with a fresh token.
                if (msg.startsWith("Lost") && started) main.postDelayed({ if (started) connectOven() }, 5000)
            }
        }
        ovenLink?.close()
        ovenLink = link
        link.connect(url)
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
        if (vault.geRefreshToken == null) {
            ovenArea.addView(geSignInCard())
            return
        }
        val c = OvenCard()
        ovenCard = c
        ovenArea.addView(c.view)
        c.bind(oven ?: OvenState(name = "Oven"))
    }

    private fun setOvenNote(msg: String) {
        // Before the oven card exists (still signing in), show it on the sign-in card's status line.
        ovenCard?.note(msg) ?: run { ovenNote?.text = msg; toast(msg) }
    }

    private fun geSignInCard(): View = card().apply {
        addView(text("Add your GE oven", 20f, bold = true))
        addView(text("Your SmartHQ (GE Appliances app) email and password. Saved encrypted on this phone so it stays signed in.", 14f).apply { alpha = 0.7f })
        geSignInError?.let { addView(errorText(it)) }
        val email = input("Email", InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS).apply { setText(vault.geEmail.orEmpty()) }
        val pw = input("Password", InputType.TYPE_TEXT_VARIATION_PASSWORD)
        addView(email); addView(pw)
        if (vault.geEmail != null) pw.requestFocus()
        ovenNote = text("", 14f).apply { alpha = 0.8f }
        addView(ovenNote)
        addView(primaryButton("Connect oven") {
            val e = email.text.toString().trim()
            val p = pw.text.toString()
            if (e.isEmpty() || p.isEmpty()) return@primaryButton toast("Enter your email and password")
            vault.geEmail = e
            vault.gePassword = p
            geSignInError = null
            Diag.log("ge", "Connect oven tapped")
            startGeLogin()
        })
    }

    private inner class OvenCard {
        val view = card()
        private val title = text("Oven", 20f, bold = true)
        private val state = text("", 14f).apply { alpha = 0.75f }
        private val reading = text("", 44f, bold = true)
        private val targetNow = text("", 14f).apply { alpha = 0.75f }
        private val remote = text("", 14f).apply { setTextColor(0xFFE0A030.toInt()) }
        private val modes = LinearLayout(this@MainActivity)
        private val stepper = Stepper(stepF = 5, stepC = 5, minF = 170, maxF = 550) { pendingF = it; dirty = true; refreshButton() }
        private val food = Button(this@MainActivity).apply { isAllCaps = false }
        private val send = Button(this@MainActivity)
        private val off = Button(this@MainActivity, null, android.R.attr.borderlessButtonStyle).apply { text = "Turn oven off" }
        private var s = OvenState()
        private var pendingF = 350
        private var mode = Ge.Mode.BAKE
        private var dirty = false
        private var preset: Preset? = null

        init {
            view.addView(title); view.addView(state)
            val row = LinearLayout(this@MainActivity).apply { gravity = Gravity.BOTTOM }
            row.addView(reading)
            row.addView(targetNow, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(12); bottomMargin = dp(10) })
            view.addView(row)
            view.addView(remote)
            view.addView(modes, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
            view.addView(stepper.view)
            view.addView(food, LinearLayout.LayoutParams(-1, -2))
            view.addView(send, LinearLayout.LayoutParams(-1, dp(56)).apply { topMargin = dp(8) })
            view.addView(off, LinearLayout.LayoutParams(-1, -2))
            food.setOnClickListener {
                pickPreset("Quick picks — oven", Presets.OVEN, "oven") { p, tempF ->
                    preset = p; pendingF = tempF; p.mode?.let { mode = it }; dirty = true; refresh()
                }
            }
            send.setOnClickListener {
                val link = ovenLink ?: return@setOnClickListener toast("Oven not connected yet")
                preset?.let { lastUsed.set("oven", it.name, pendingF) }
                dirty = false
                if (link.start(mode, pendingF)) toast("Oven: ${mode.label} ${fmt(mode.fixedTempF ?: pendingF)}")
                else toast("Oven not ready yet")
            }
            off.setOnClickListener {
                if (ovenLink?.turnOff() == true) toast("Turning the oven off") else toast("Oven not connected yet")
            }
            buildModes()
        }

        private fun buildModes() {
            modes.removeAllViews()
            for (m in Ge.Mode.values()) {
                modes.addView(Button(this@MainActivity).apply {
                    text = m.label.replace("Convection bake", "Conv."); isAllCaps = false; textSize = 13f
                    alpha = if (m == mode) 1f else 0.45f
                    setOnClickListener { mode = m; dirty = true; buildModes(); refresh() }
                }, LinearLayout.LayoutParams(0, -2, 1f))
            }
        }

        fun note(msg: String) { state.text = msg }

        fun bind(state: OvenState) {
            s = state
            if (!dirty && state.isOn && state.targetF > 0) {
                pendingF = state.targetF
                Ge.Mode.values().firstOrNull { it.code == state.modeCode }?.let { mode = it; buildModes() }
            }
            refresh()
        }

        private fun refresh() {
            title.text = s.name
            state.text = if (!s.online) "Offline" else Ge.stateText(s.stateHex)
            reading.text = s.displayF?.let { fmt(it, unit = false) } ?: "—"
            targetNow.text = if (s.isOn && s.targetF > 0) "set to ${fmt(s.targetF)}" else ""
            remote.text = if (s.online && !s.remoteEnabled) "Press Remote Enable on the range to start it from here" else ""
            remote.visibility = if (remote.text.isEmpty()) View.GONE else View.VISIBLE
            stepper.view.visibility = if (mode.fixedTempF != null) View.GONE else View.VISIBLE
            stepper.set(pendingF)
            food.text = preset?.let { "🍽  ${it.name}" } ?: "🍽  Quick picks…"
            off.visibility = if (s.isOn) View.VISIBLE else View.GONE
            refreshButton()
        }

        private fun refreshButton() {
            val t = mode.fixedTempF ?: pendingF
            send.text = if (s.isOn) "Change to ${mode.label} ${fmt(t)}" else "Start oven: ${mode.label} ${fmt(t)}"
            send.isEnabled = s.online
        }
    }

    // ------------------------------------------------------------------ Shared pieces

    /** Quick picks: each food with its recommended and last-used temperature. */
    private fun pickPreset(title: String, presets: List<Preset>, place: String, chosen: (Preset, Int) -> Unit) {
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(8), dp(16), dp(8)) }
        val dialog = AlertDialog.Builder(this).setTitle(title)
            .setView(ScrollView(this).apply { addView(list) })
            .setNegativeButton("Close", null).create()
        for (p in presets) {
            val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(6), 0, dp(6)) }
            val names = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            names.addView(text(p.name, 16f, bold = true))
            val sub = listOfNotNull(p.mode?.label?.takeIf { place == "oven" }, p.note.takeIf { it.isNotEmpty() }).joinToString(" · ")
            if (sub.isNotEmpty()) names.addView(text(sub, 13f).apply { alpha = 0.7f })
            row.addView(names, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(Button(this).apply {
                isAllCaps = false; text = "Rec\n${fmt(p.recommendedF)}"; textSize = 13f
                setOnClickListener { dialog.dismiss(); chosen(p, p.recommendedF) }
            }, LinearLayout.LayoutParams(dp(84), -2))
            val last = lastUsed.get(place, p.name)
            row.addView(Button(this).apply {
                isAllCaps = false; textSize = 13f
                text = if (last != null) "Last\n${fmt(last)}" else "Last\n—"
                isEnabled = last != null
                setOnClickListener { dialog.dismiss(); chosen(p, last ?: p.recommendedF) }
            }, LinearLayout.LayoutParams(dp(84), -2).apply { leftMargin = dp(4) })
            names.setOnClickListener { dialog.dismiss(); chosen(p, last ?: p.recommendedF) }
            list.addView(row)
        }
        dialog.show()
    }

    /** Big − value + control. Holds whole °F; steps in the display unit. */
    private inner class Stepper(
        private val stepF: Int = 1,
        private val stepC: Int = 1,
        private val minF: Int = 50,
        private val maxF: Int = 572,
        private val changed: (Int) -> Unit,
    ) {
        private var valueF = 165
        private val value = text("", 34f, bold = true).apply { gravity = Gravity.CENTER }
        val view = LinearLayout(this@MainActivity).apply { gravity = Gravity.CENTER_VERTICAL }

        init {
            view.addView(roundButton("−") { step(-1) })
            view.addView(value, LinearLayout.LayoutParams(0, -2, 1f))
            view.addView(roundButton("+") { step(+1) })
            value.setOnClickListener { typeIn() }
        }

        fun set(f: Int) { valueF = f; value.text = fmt(f) }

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
            text = label; textSize = 28f
            layoutParams = LinearLayout.LayoutParams(dp(72), dp(72))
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
            menu.add("Diagnostics")
            if (vault.tmEmail != null) menu.add("Change ThermoMaven sign-in")
            if (vault.geEmail != null || vault.geRefreshToken != null) menu.add("Change GE sign-in")
            if (vault.tmEmail != null) menu.add("Sign out of ThermoMaven")
            if (vault.geEmail != null || vault.geRefreshToken != null) menu.add("Remove GE oven")
            setOnMenuItemClickListener { item ->
                when (item.title.toString()) {
                    "Show °F", "Show °C" -> {
                        vault.celsius = !vault.celsius; vault.put("unit.chosen", "1")
                        renderProbeArea(); onDevices(devices); renderOvenArea()
                    }
                    "Diagnostics" -> showDiagnostics()
                    "Change ThermoMaven sign-in" -> askTmSignIn(null)
                    "Change GE sign-in" -> askGeSignIn(null)
                    "Sign out of ThermoMaven" -> {
                        probeLink?.close(); probeLink = null; tm = null; devices = emptyList()
                        vault.tmEmail = null; vault.tmPasswordMd5 = null; vault.tmToken = null
                        renderProbeArea()
                    }
                    "Remove GE oven" -> {
                        ovenLink?.close(); ovenLink = null; oven = null
                        vault.geEmail = null; vault.gePassword = null; vault.geRefreshToken = null
                        renderOvenArea()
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
        renderProbeArea()
    }

    /** Back to the GE sign-in form (email kept), forgetting the saved password and sign-in. */
    private fun askGeSignIn(error: String?) {
        ovenLink?.close(); ovenLink = null; oven = null
        vault.gePassword = null; vault.geRefreshToken = null
        geSignInError = error
        renderOvenArea()
    }

    private fun errorText(msg: String) = text(msg, 15f, bold = true).apply {
        setTextColor(0xFFE03131.toInt()); setPadding(0, dp(6), 0, dp(4))
    }

    /** The log, with Share (to send it to whoever is fixing things) and Clear. */
    private fun showDiagnostics() {
        Diag.log("app", "state: thermometer=${status.text} devices=${devices.size} probes=${devices.sumOf { it.probes.size }} " +
            "ovenSignedIn=${vault.geRefreshToken != null} oven=${oven?.let { "${it.online}/${it.stateHex}/${it.modeCode}/${it.targetF}" }}")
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
                        .putExtra(Intent.EXTRA_SUBJECT, "Grill Temps diagnostics")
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

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(14), dp(16), dp(14))
        background = GradientDrawable().apply { cornerRadius = dp(16).toFloat(); setColor(0x1F888888) }
        layoutParams = LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(14) }
    }

    companion object {
        private const val REQ_GE = 7
    }
}
