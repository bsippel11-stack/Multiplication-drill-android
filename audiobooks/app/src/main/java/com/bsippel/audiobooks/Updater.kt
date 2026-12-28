package com.bsippel.audiobooks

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
 * In-app updates from the project's public GitHub releases. Each release carries one APK asset named
 * "Audiobooks-<versionCode>.apk"; the app compares that number with its own and offers a one-tap download + install.
 * Every build is signed with the repo's committed key, so an update installs over the old one and keeps its data.
 */
object Updater {
    private const val OWNER = "bsippel11-stack"
    private const val REPO = "Multiplication-drill-android"
    private const val LATEST = "https://api.github.com/repos/$OWNER/$REPO/releases/latest"
    private val ASSET = Regex("""Audiobooks-(\d+)\.apk""")

    data class Release(val code: Int, val name: String, val url: String, val notes: String)

    /** The versionCode in an asset filename like "Audiobooks-32.apk", or null if it isn't one. */
    fun codeOf(assetName: String): Int? = ASSET.find(assetName)?.groupValues?.get(1)?.toInt()

    private fun conn(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15000; readTimeout = 60000; instanceFollowRedirects = true
        setRequestProperty("User-Agent", "Audiobooks-Updater")
    }

    /** The newest published release, or null if the call fails or it has no Audiobooks APK asset. */
    fun latest(): Release? {
        val c = conn(LATEST).apply { setRequestProperty("Accept", "application/vnd.github+json") }
        try {
            if (c.responseCode != 200) return null
            val o = JSONObject(c.inputStream.bufferedReader().readText())
            val assets = o.optJSONArray("assets") ?: return null
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                val code = codeOf(a.optString("name")) ?: continue
                val tag = o.optString("tag_name").ifBlank { o.optString("name") }.removePrefix("v")
                return Release(code, tag, a.optString("browser_download_url"), o.optString("body"))
            }
            return null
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

    /** Checks GitHub and, if there's a newer version, offers to install it. [quiet] stays silent when up to date or offline. */
    fun check(a: Activity, quiet: Boolean) {
        Problems.step("Check for updates")
        thread {
            val rel = runCatching { latest() }.getOrNull()
            a.runOnUiThread {
                if (a.isFinishing) return@runOnUiThread
                when {
                    rel == null -> if (!quiet) Toast.makeText(a, "Couldn't check for updates right now.", Toast.LENGTH_SHORT).show()
                    rel.code <= installed(a) -> if (!quiet) Toast.makeText(a, "You're on the latest version (${a.let { installed(it) }}).", Toast.LENGTH_SHORT).show()
                    else -> AlertDialog.Builder(a).setTitle("Update available: ${rel.name}")
                        .setMessage((rel.notes.ifBlank { "A newer version is ready to install." }).trim().take(500) + "\n\nDownload and install now?")
                        .setPositiveButton("Download & install") { _, _ -> start(a, rel) }
                        .setNegativeButton("Later", null).show()
                }
            }
        }
    }

    private fun start(a: Activity, rel: Release) {
        if (!canInstall(a)) {
            AlertDialog.Builder(a).setTitle("Allow installs")
                .setMessage("To update itself, Audiobooks needs permission to install apps. I'll open that setting — turn it on, then tap Download & install again.")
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
        val r = Problems.report("Update", e, likely = Sync.why(e))
        Problems.save(a, r)
        AlertDialog.Builder(a).setTitle("Update failed")
            .setMessage(Problems.scrub(e.message ?: e.javaClass.simpleName))
            .setPositiveButton("OK", null).setNeutralButton("Copy details") { _, _ -> Problems.copy(a, r) }.show()
    }

    /** A quiet background check at most once a day, for an Activity's onCreate. */
    fun autoCheck(a: Activity) {
        val p = a.getSharedPreferences("settings", 0)
        val now = System.currentTimeMillis()
        if (now - p.getLong("updateCheck", 0) < 20L * 60 * 60 * 1000) return
        p.edit().putLong("updateCheck", now).apply()
        check(a, quiet = true)
    }
}
