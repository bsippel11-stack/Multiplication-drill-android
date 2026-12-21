package com.sippel.invoice

import android.content.Context
import org.json.JSONObject
import java.io.IOException

/**
 * Keeps the Google Sheet's script up to date from the phone. From script version 2 on, the script takes
 * new code from the app (action "update", guarded by the phone's key) and runs it, so new features
 * need no computer. Older scripts need one last paste and Deploy › New version.
 */
object SheetScript {

    /** What the sheet's script said about itself. */
    data class Status(val version: Int, val updatable: Boolean, val error: String = "", val sheet: String = "") {
        fun text(bundled: Int): String = when {
            !updatable -> "Sheet script: an old one that can't update itself. Paste the new one once on a computer (steps below)."
            error.isNotEmpty() -> "Sheet script: the last update had a problem ($error). Tap Update to send it again."
            version >= bundled -> "✓ Sheet script is up to date (version $version)."
            else -> "Sheet script: version $version, the app has version $bundled."
        }
    }

    private val VERSION = Regex("""var\s+SCRIPT_VERSION\s*=\s*(\d+)""")

    fun versionOf(code: String): Int = VERSION.find(code)?.groupValues?.get(1)?.toInt() ?: 0

    fun bundled(c: Context): String = c.assets.open("sheet-script.gs").bufferedReader().use { it.readText() }

    fun parseStatus(text: String): Status? {
        val o = runCatching { JSONObject(text) }.getOrNull() ?: return null
        if (!o.optBoolean("ok")) return null
        return Status(o.optInt("version", 1), o.optBoolean("updatable"), o.optString("codeError"), o.optString("sheet"))
    }

    fun body(key: String, code: String): JSONObject =
        JSONObject().put("action", "update").put("key", key).put("version", versionOf(code)).put("code", code)

    /** Asks the script its version. */
    fun status(url: String): Status {
        Problems.step("Sheet script: asking its version")
        val reply = Net.get(url, 30_000)
        return parseStatus(reply.text()) ?: throw IOException(
            if (reply.text().contains("accounts.google.com", true)) "Google asked to sign in. Deploy with \"Who has access: Anyone\"."
            else "The sheet link didn't answer like the script (HTTP ${reply.code}).")
    }

    /** Sends the app's script to the sheet and checks it took. Returns the new status. */
    fun update(c: Context): Status {
        val url = Settings(c).sheetUrl
        if (url.isBlank()) throw IOException(Sync.NOT_SET_UP)
        val code = bundled(c)
        val before = status(url)
        if (!before.updatable) throw IOException("This sheet has an old script that can't take updates. Paste the new one once on a computer: " +
            "Settings › Copy the sheet script, then Deploy › Manage deployments › ✏ › New version.")
        Problems.step("Sheet script: sending version ${versionOf(code)} (${code.length} chars)")
        val reply = Net.post(url, body(Deliveries.key(c), code).toString().toByteArray(), "application/json", 90_000)
        val o = runCatching { JSONObject(reply.text()) }.getOrNull()
            ?: throw IOException("The sheet sent back something unexpected (HTTP ${reply.code}).")
        if (!o.optBoolean("ok")) throw IOException("The sheet said: " + o.optString("error", "error"))
        val after = status(url)
        if (after.error.isNotEmpty()) throw IOException("The new script didn't start: ${after.error}")
        if (after.version < versionOf(code)) throw IOException("The sheet still runs version ${after.version}.")
        c.getSharedPreferences("sheetscript", Context.MODE_PRIVATE).edit().putInt("sent", after.version).apply()
        return after
    }

    /** Sends a newer script by itself, once per app version (called from the background upload). */
    fun autoUpdate(c: Context) {
        val prefs = c.getSharedPreferences("sheetscript", Context.MODE_PRIVATE)
        val code = runCatching { bundled(c) }.getOrNull() ?: return
        val v = versionOf(code)
        if (prefs.getInt("tried", 0) >= v || Settings(c).sheetUrl.isBlank()) return
        prefs.edit().putInt("tried", v).apply()
        runCatching {
            val s = status(Settings(c).sheetUrl)
            if (s.updatable && (s.version < v || s.error.isNotEmpty())) update(c)
        }.onFailure { Problems.step("Sheet script auto-update: ${it.message}") }
    }
}
