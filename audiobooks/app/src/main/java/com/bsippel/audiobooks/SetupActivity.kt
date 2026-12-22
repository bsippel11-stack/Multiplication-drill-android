package com.bsippel.audiobooks

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import android.widget.LinearLayout
import android.widget.ScrollView
import com.bsippel.audiobooks.Ui.button
import com.bsippel.audiobooks.Ui.card
import com.bsippel.audiobooks.Ui.column
import com.bsippel.audiobooks.Ui.dark
import com.bsippel.audiobooks.Ui.flatButton
import com.bsippel.audiobooks.Ui.margins
import com.bsippel.audiobooks.Ui.text

/**
 * First-run setup (and Settings › Setup & permissions): everything the app needs to keep playing and
 * downloading with the screen off — notifications, no battery limits, optional file access, Samsung's
 * "Never sleeping apps", and the server login.
 */
class SetupActivity : Activity() {
    private lateinit var page: LinearLayout

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        Problems.install(this)
        Problems.step("Setup screen")
        dark()
        page = column(18)
        setContentView(ScrollView(this).apply { addView(page) })
        build()
    }

    override fun onResume() { super.onResume(); build() }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults); build()
    }

    private fun build() {
        page.removeAllViews()
        page.addView(text("Set up Audiobooks", 26f, bold = true))
        page.addView(text("So books keep playing and downloading with the screen off, and Android's power saving never stops them.",
            15f, Ui.DIM).margins(t = 6, b = 12))

        step("1. Notifications", notificationsOn(this),
            "Shows the player controls on the lock screen, and download progress. Android stops background playback without it.",
            "Allow notifications") {
            if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
            else openAppInfo()
        }
        step("2. Run in the background (no battery limits)", batteryFree(this),
            "Lets the app play and download with the screen off, and keeps Android's battery saver from closing it.",
            "Allow") { askBattery() }
        step("3. File access (optional)", Store.canUsePublic(),
            "Saves books in an \"Audiobooks\" folder you can see in My Files (and they stay if the app is removed). " +
                "Without it they're kept in the app's own storage, which works fine too.",
            "Allow file access") { askFiles() }
        val samsung = Build.MANUFACTURER.equals("samsung", true)
        step("4. ${if (samsung) "Samsung: never put to sleep" else "Phone's own battery saver"}", null,
            if (samsung) "Samsung puts unused apps to sleep on its own. In the page this opens: Battery › Unrestricted. Then " +
                "Settings › Battery › Background usage limits › Never sleeping apps › + › Audiobooks."
            else "Some phones have their own battery saver. In the page this opens, set Battery to Unrestricted / Don't optimize.",
            "Open the app's settings") { openAppInfo() }
        step("5. Your server", Settings(this).serverSet,
            "The seedbox login (host, username, password). It's kept only on this phone.",
            "Server settings") { startActivity(Intent(this, SettingsActivity::class.java)) }
        if (!Settings(this).serverSet) page.addView(flatButton("Got an invite? Join with it") {
            Invite.join(this, null, PICK_INVITE) { build() }
        }.apply { layoutParams = Ui.wrap() }.margins(t = -4, b = 12))

        page.addView(button("Done") {
            getSharedPreferences("settings", 0).edit().putBoolean("setupDone", true).apply()
            Sync.schedule(this)
            finish()
        }.margins(t = 16))
    }

    private fun step(title: String, ok: Boolean?, about: String, action: String, onClick: () -> Unit) {
        val c = card()
        val mark = when (ok) { true -> "✓  "; false -> "○  "; null -> "" }
        c.addView(text(mark + title, 18f, if (ok == true) Ui.ACCENT else Ui.TEXT, true))
        c.addView(text(about, 14f, Ui.DIM).margins(t = 4, b = 8))
        if (ok != true) c.addView(flatButton(action, onClick).apply { layoutParams = Ui.wrap() })
        else c.addView(text("Done", 14f, Ui.ACCENT))
        page.addView(c.margins(b = 12))
    }

    @SuppressLint("BatteryLife")
    private fun askBattery() {
        Problems.step("Setup › battery")
        val ask = Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
        runCatching { startActivity(ask) }.onFailure {
            runCatching { startActivity(Intent(AndroidSettings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }.onFailure { openAppInfo() }
        }
    }

    private fun askFiles() {
        Problems.step("Setup › files")
        if (Build.VERSION.SDK_INT < 30) return
        runCatching { startActivity(Intent(AndroidSettings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))) }
            .onFailure { runCatching { startActivity(Intent(AndroidSettings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) } }
    }

    private fun openAppInfo() {
        runCatching { startActivity(Intent(AndroidSettings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
    }

    @Deprecated("") override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        @Suppress("DEPRECATION") super.onActivityResult(req, res, data)
        if (req == PICK_INVITE && res == RESULT_OK) data?.data?.let { Invite.picked(this, it, PICK_INVITE) { build() } }
    }

    companion object {
        fun notificationsOn(c: Context) = Build.VERSION.SDK_INT < 33 ||
            c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        fun batteryFree(c: Context) = c.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(c.packageName)
        private const val PICK_INVITE = 52
        fun needed(c: Context) = !c.getSharedPreferences("settings", 0).getBoolean("setupDone", false) ||
            !notificationsOn(c) || !batteryFree(c)
    }
}
