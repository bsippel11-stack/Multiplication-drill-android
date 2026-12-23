package com.bsippel.audiobooks

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Problem reports: every error the app shows, and any crash, is written up as
 * WHERE (the screen/step and the line of code), WHAT (the error), WHY (a plain-English
 * likely cause) and the steps that led there, so it can be copied and pasted to Claude.
 * The last few are kept (Settings › Problem reports).
 */
object Problems {
    private const val PREFS = "problems"
    private const val KEEP = 5
    private const val APP_PACKAGE = "com.bsippel.audiobooks"

    private val steps = ArrayDeque<String>()
    private val clock = SimpleDateFormat("HH:mm:ss", Locale.US)

    /** Notes a step (a screen opened, a button tapped) for the next report. */
    @Synchronized fun step(what: String) {
        steps.addLast("${clock.format(Date())} $what")
        while (steps.size > 25) steps.removeFirst()
    }

    @Synchronized private fun recentSteps() = steps.toList()

    /** Catches crashes: saves the report before Android closes the app; it's shown on the next start. */
    fun install(c: Context) {
        val app = c.applicationContext
        scrub = { Settings(app).hide(it) }
        val before = Thread.getDefaultUncaughtExceptionHandler()
        if (before is Catcher) return
        Thread.setDefaultUncaughtExceptionHandler(Catcher(app, before))
    }

    private class Catcher(val app: Context, val before: Thread.UncaughtExceptionHandler?) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(t: Thread, e: Throwable) {
            runCatching {
                val r = report("The app closed unexpectedly (thread ${t.name})", e)
                save(app, r, crash = true)
            }
            before?.uncaughtException(t, e)
        }
    }

    /** Builds the report text. Pure (no Android Context) so it can be tested and used anywhere. */
    /** Blanks out what a report must not show (a login set up from an invite). */
    @Volatile var scrub: (String) -> String = { it }

    fun report(where: String, e: Throwable?, what: String? = null, extra: String = "", likely: String? = null): String = scrub(buildString {
        appendLine("PROBLEM REPORT · Audiobooks ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        appendLine("when: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date())}")
        appendLine("phone: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
        appendLine()
        appendLine("WHERE: $where")
        e?.let { codeLine(it)?.let { line -> appendLine("  code: $line") } }
        appendLine("WHAT: " + (what ?: e?.let { "${it.javaClass.name}: ${it.message}" } ?: "(no error details)"))
        var cause = e?.cause
        var depth = 0
        while (cause != null && depth < 5) {
            appendLine("  caused by: ${cause.javaClass.name}: ${cause.message}")
            cause = cause.cause; depth++
        }
        appendLine("WHY (likely): " + (likely ?: why(e)))
        val s = recentSteps()
        if (s.isNotEmpty()) {
            appendLine()
            appendLine("STEPS (oldest first):")
            s.forEach { appendLine("  $it") }
        }
        if (extra.isNotBlank()) {
            appendLine()
            appendLine("DETAILS:")
            appendLine(extra.trimEnd())
        }
        if (e != null) {
            appendLine()
            appendLine("STACK:")
            e.stackTrace.take(20).forEach { appendLine("  at $it") }
            generateSequence(e.cause) { it.cause }.take(3).forEach { c ->
                appendLine("  caused by ${c.javaClass.name}")
                c.stackTrace.take(8).forEach { appendLine("    at $it") }
            }
        }
    })

    /** The first line of the app's own code in the error (where it went wrong in our code). */
    fun codeLine(e: Throwable): String? = generateSequence(e) { it.cause }
        .flatMap { it.stackTrace.asSequence() }
        .firstOrNull { it.className.startsWith(APP_PACKAGE) }
        ?.let { "${it.className.substringAfterLast('.')}.${it.methodName} (${it.fileName}:${it.lineNumber})" }

    /** A plain-English guess at the cause, from the error and what caused it. */
    fun why(e: Throwable?): String {
        if (e == null) return "Not an error from the code; see WHAT and DETAILS."
        val chain = generateSequence(e) { it.cause }.take(8).toList()
        fun has(vararg names: String) = chain.any { t -> names.any { t.javaClass.name.endsWith(it) } }
        val text = chain.joinToString(" ") { "${it.javaClass.name} ${it.message}" }
        return when {
            has("KotlinReflectionInternalError", "ClassNotFoundException", "NoClassDefFoundError",
                "NoSuchMethodError", "NoSuchFieldError", "AbstractMethodError") ->
                "The app build left out code a library needs at run time (usually the shrinker, R8, removed it). " +
                    "A fix in the app's build rules (proguard-rules.pro), not something on the phone."
            has("UnknownHostException") -> "No internet, or the website's name couldn't be looked up."
            has("SocketTimeoutException", "InterruptedIOException") -> "The connection was too slow or the server didn't answer in time."
            has("ConnectException", "NoRouteToHostException") -> "Couldn't reach the server: no internet, or it's down."
            has("SSLHandshakeException", "SSLException", "CertPathValidatorException") ->
                "A secure connection failed: the phone's date/time is off, or the network (Wi-Fi login page) is blocking it."
            "401" in text || "authentication_error" in text -> "The key or login was refused (wrong, expired or turned off)."
            "credit balance" in text -> "The account is out of credit."
            "429" in text || "rate_limit" in text -> "Too many requests at once; wait a minute."
            has("SecurityException") -> "Android blocked it: a permission is off for this app (Settings › Apps › Audiobooks › Permissions)."
            has("ActivityNotFoundException") -> "No app on the phone can open this (e.g. no PDF viewer or texting app)."
            has("FileNotFoundException") -> "A file the app expected is missing or Android wouldn't let it be opened."
            has("JSONException", "JsonParseException", "MismatchedInputException", "JsonMappingException") ->
                "Data came back in a shape the app didn't expect (a website or service changed, or a saved file is damaged)."
            has("NumberFormatException") -> "A number had something that isn't a number in it."
            has("OutOfMemoryError") -> "The phone ran out of memory (very large file or picture)."
            has("IOException") -> "Reading or sending data failed (storage full, file locked, or the connection dropped)."
            has("IllegalStateException", "IllegalArgumentException", "NullPointerException", "IndexOutOfBoundsException") ->
                "A mistake in the app's code (it got into a state it didn't expect). Send this report."
            else -> "Not a known cause; the WHAT line and STACK show exactly what failed."
        }
    }

    fun save(c: Context, report: String, crash: Boolean = false) {
        val p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val list = (listOf(report) + all(c)).take(KEEP)
        p.edit().putString("list", list.joinToString(SEPARATOR)).putBoolean("crashed", crash || p.getBoolean("crashed", false)).commit()
    }

    private const val SEPARATOR = "\n\u0000\n"

    fun all(c: Context): List<String> = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("list", "").orEmpty()
        .split(SEPARATOR).filter { it.isNotBlank() }

    fun clear(c: Context) { c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply() }

    /** The crash saved last time the app closed, once (then it's marked seen). */
    fun takeCrash(c: Context): String? {
        val p = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!p.getBoolean("crashed", false)) return null
        p.edit().putBoolean("crashed", false).apply()
        return all(c).firstOrNull()
    }

    fun copy(c: Context, report: String) {
        c.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Problem report", report))
        Toast.makeText(c, "Copied. Paste it to Claude.", Toast.LENGTH_LONG).show()
    }

    /** Records the problem and shows it: the short message plus Copy details. */
    fun show(a: Activity, title: String, where: String, e: Throwable?, message: String? = null, extra: String = "") {
        val r = report(where, e, extra = extra)
        save(a, r)
        if (a.isFinishing || a.isDestroyed) return
        AlertDialog.Builder(a).setTitle(title)
            .setMessage(scrub((message ?: e?.message ?: "Something went wrong.") + "\n\nLikely why: " + why(e)))
            .setPositiveButton("OK", null)
            .setNeutralButton("Copy details") { _, _ -> copy(a, r) }
            .show()
    }
}
