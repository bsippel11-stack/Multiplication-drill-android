package com.bsippel.thermo

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * The diagnostics log: every sign-in and connection step, kept on the phone (last ~1000 lines,
 * survives restarts) and shown under ⋮ → Diagnostics, where it can be shared.
 * Passwords and tokens are never written; emails, ids and codes are masked.
 */
object Diag {
    private const val MAX = 1000
    private val lines = ArrayDeque<String>()
    private var file: File? = null
    private val time = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)

    fun init(context: Context) = synchronized(this) {
        if (file != null) return
        file = File(context.filesDir, "diagnostics.log").also { f ->
            if (f.exists()) f.readLines().takeLast(MAX).forEach { lines.addLast(it) }
        }
        log("app", "--- started: Android ${android.os.Build.VERSION.RELEASE}, ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}, app ${BuildConfig.VERSION_NAME}")
    }

    fun log(tag: String, msg: String) {
        val line = "${time.format(Date())} [$tag] ${redact(msg)}"
        android.util.Log.i("GrillTemps", line)
        synchronized(this) {
            lines.addLast(line)
            while (lines.size > MAX) lines.removeFirst()
            runCatching { file?.appendText(line + "\n") }
            // Keep the file from growing for ever.
            if (lines.size == MAX) runCatching { file?.writeText(lines.joinToString("\n", postfix = "\n")) }
        }
    }

    fun error(tag: String, what: String, t: Throwable) {
        val where = t.stackTrace.firstOrNull { it.className.startsWith("com.bsippel") } ?: t.stackTrace.firstOrNull()
        val cause = generateSequence(t.cause) { it.cause }.take(3).joinToString(" <- ") { "${it.javaClass.simpleName}: ${it.message}" }
        log(tag, "$what FAILED: ${t.javaClass.name}: ${t.message}" +
            (where?.let { " @ ${it.fileName}:${it.lineNumber}" } ?: "") +
            (if (cause.isNotEmpty()) " | cause: $cause" else ""))
    }

    fun text(): String = synchronized(this) { lines.joinToString("\n") }

    fun clear() = synchronized(this) {
        lines.clear()
        runCatching { file?.writeText("") }
    }

    private val email = Regex("([A-Za-z0-9._%+-])[A-Za-z0-9._%+-]*@([A-Za-z0-9.-]+)")
    private val longHex = Regex("\\b[0-9a-fA-F]{20,}\\b")
    private val code = Regex("([?&](code|token|access_token|refresh_token)=)[^&\\s\"]+")

    /** Masks emails, long ids/tokens and OAuth codes. */
    fun redact(s: String): String = s
        .replace(email) { "${it.groupValues[1]}***@${it.groupValues[2]}" }
        .replace(code) { "${it.groupValues[1]}<hidden>" }
        .replace(longHex) { it.value.take(4) + "…" + it.value.takeLast(3) }
}
