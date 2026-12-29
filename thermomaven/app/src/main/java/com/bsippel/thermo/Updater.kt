package com.bsippel.thermo

import android.app.Activity
import android.app.AlertDialog
import android.app.ProgressDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * In-app updates read from the project's public GitHub branch. A committed manifest (releases/latest.json) names the
 * current version and the APK path; the app compares the version with its own and offers a one-tap download + install.
 * Every build is signed with the repo's committed key, so an update installs over the old one and keeps its data.
 */
object Updater {
    private const val OWNER = "bsippel11-stack"
    private const val REPO = "Multiplication-drill-android"
    // The app's builds are published to this branch; the manifest names the current version and APK path.
    private const val BRANCH = "claude/friendly-bohr-4agh7z"
    private const val RAW = "https://raw.githubusercontent.com/$OWNER/$REPO/$BRANCH"
    private const val MANIFEST = "$RAW/thermomaven/releases/latest.json"

    data class Release(val code: Int, val name: String, val url: String, val notes: String)

    /** Reads a release manifest: { versionCode, versionName, apk, notes }. Null if it's missing a version or APK. */
    fun parse(json: String): Release? {
        val o = JSONObject(json)
        val code = o.optInt("versionCode", 0)
        val apk = o.optString("apk")
        if (code <= 0 || apk.isBlank()) return null
        val url = if (apk.startsWith("http")) apk else "$RAW/$apk"
        return Release(code, o.optString("versionName").ifBlank { code.toString() }, url, o.optString("notes"))
    }

    private fun appName(c: Context) = runCatching { c.applicationInfo.loadLabel(c.packageManager).toString() }.getOrDefault("the app")

    private fun conn(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15000; readTimeout = 60000; instanceFollowRedirects = true
        setRequestProperty("User-Agent", "ThermoMaven-Updater")
    }

    /** The current published release from the manifest, or null if the check fails. */
    fun latest(): Release? {
        val c = conn(MANIFEST).apply { setRequestProperty("Accept", "application/json") }
        try {
            if (c.responseCode != 200) return null
            return parse(c.inputStream.bufferedReader().readText())
        } finally { c.disconnect() }
    }

    fun installed(c: Context): Int = c.packageManager.getPackageInfo(c.packageName, 0).let {
        if (android.os.Build.VERSION.SDK_INT >= 28) it.longVersionCode.toInt() else @Suppress("DEPRECATION") it.versionCode
    }

    fun download(c: Context, url: String, progress: (Int) -> Unit): File {
        val out = File(c.cacheDir, "update.apk").also { it.delete() }
        val conn = conn(url)
        try {
            if (conn.responseCode / 100 != 2) throw java.io.IOException("Server returned ${conn.responseCode} for the download")
            val total = conn.contentLengthLong
            conn.inputStream.use { ins ->
                out.outputStream().use { o ->
                    val buf = ByteArray(64 * 1024); var got = 0L; var r: Int
                    while (ins.read(buf).also { r = it } >= 0) {
                        o.write(buf, 0, r); got += r
                        if (total > 0) progress((got * 100 / total).toInt())
                    }
                }
            }
        } finally { conn.disconnect() }
        return out
    }

    private fun canInstall(c: Context) =
        android.os.Build.VERSION.SDK_INT < 26 || c.packageManager.canRequestPackageInstalls()

    fun install(c: Context, apk: File) {
        val uri: Uri = androidx.core.content.FileProvider.getUriForFile(c, "${c.packageName}.updates", apk)
        c.startActivity(Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        })
    }

    /** Checks the branch and, if there's a newer version, offers to install it. [quiet] stays silent when up to date or offline. */
    fun check(a: Activity, quiet: Boolean) {
        Problems.step("Check for updates")
        thread {
            val rel = runCatching { latest() }.getOrNull()
            a.runOnUiThread {
                if (a.isFinishing) return@runOnUiThread
                when {
                    rel == null -> if (!quiet) Toast.makeText(a, "Couldn't check for updates right now.", Toast.LENGTH_SHORT).show()
                    rel.code <= installed(a) -> if (!quiet) Toast.makeText(a, "You're on the latest version (${installed(a)}).", Toast.LENGTH_SHORT).show()
                    else -> offer(a, rel)
                }
            }
        }
    }

    /** Shows the "update available" dialog, then downloads and installs on confirm. */
    fun offer(a: Activity, rel: Release) {
        AlertDialog.Builder(a).setTitle("Update available: ${rel.name}")
            .setMessage((rel.notes.ifBlank { "A newer version is ready to install." }).trim().take(500) + "\n\nDownload and install now?")
            .setPositiveButton("Download & install") { _, _ -> start(a, rel) }
            .setNegativeButton("Later", null).show()
    }

    private fun start(a: Activity, rel: Release) {
        if (!canInstall(a)) {
            AlertDialog.Builder(a).setTitle("Allow installs")
                .setMessage("To update itself, ${appName(a)} needs permission to install apps. I'll open that setting — turn it on, then tap Download & install again.")
                .setPositiveButton("Open setting") { _, _ ->
                    runCatching { a.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}"))) }
                }.setNegativeButton("Cancel", null).show()
            return
        }
        val wait = ProgressDialog(a).apply {
            setTitle("Downloading ${rel.name}"); setProgressStyle(ProgressDialog.STYLE_HORIZONTAL)
            max = 100; setCancelable(false); show()
        }
        thread {
            val got = runCatching { download(a, rel.url) { p -> a.runOnUiThread { wait.progress = p } } }
            a.runOnUiThread {
                runCatching { wait.dismiss() }
                got.onSuccess { runCatching { install(a, it) }.onFailure { e -> fail(a, e) } }.onFailure { fail(a, it) }
            }
        }
    }

    private fun fail(a: Activity, e: Throwable) {
        val r = Problems.report("Update", e, likely = Problems.why(e))
        Problems.save(a, r)
        AlertDialog.Builder(a).setTitle("Update failed")
            .setMessage(e.message ?: e.javaClass.simpleName)
            .setPositiveButton("OK", null).setNeutralButton("Copy details") { _, _ -> Problems.copy(a, r) }.show()
    }

    /** A quiet background check at most once a day (for an Activity's onCreate); offers any newer version. */
    fun autoCheck(a: Activity) {
        val p = a.getSharedPreferences("updater", 0)
        val now = System.currentTimeMillis()
        if (now - p.getLong("updateCheck", 0) < 20L * 60 * 60 * 1000) return
        p.edit().putLong("updateCheck", now).apply()
        check(a, quiet = true)
    }
}
