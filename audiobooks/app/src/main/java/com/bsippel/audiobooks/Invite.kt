package com.bsippel.audiobooks

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.text.InputType
import android.widget.EditText
import com.bsippel.audiobooks.Ui.column
import com.bsippel.audiobooks.Ui.margins
import com.bsippel.audiobooks.Ui.text
import org.json.JSONObject
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * An invite: the seedbox login (and where rTorrent is) in a file locked with a passphrase, so it can sit at a public
 * link (a Synology share) and a friend's app sets itself up from it. Never holds the Claude API key: without one,
 * the friend's app looks books up on Google Books.
 *
 * Locked with AES-256-GCM, key from the passphrase with PBKDF2-SHA256 (200,000 rounds, random salt). Without the
 * passphrase the file is useless; with it, it's the seedbox password, so share the passphrase separately (say it,
 * or text it) and pick one that's hard to guess.
 */
object Invite {
    const val MAGIC = "audiobooks-invite"
    private const val ROUNDS = 200_000
    /** Letters and digits that can't be mistaken for each other when read out. */
    private const val ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789"

    class WrongPassphrase : Exception("That passphrase doesn't open this invite (or the file was changed).")
    class NotAnInvite(msg: String) : Exception(msg)

    /** A random passphrase like "k7pm-x3qa-9fhd-w2tn" (about 80 bits). */
    fun newPassphrase(): String {
        val r = SecureRandom()
        return (1..4).joinToString("-") { (1..4).map { ALPHABET[r.nextInt(ALPHABET.length)] }.joinToString("") }
    }

    /** What goes in an invite: the login and server details, never the API key. */
    fun contents(s: Settings): JSONObject = JSONObject()
        .put("host", s.host).put("port", s.port).put("user", s.user).put("password", s.password)
        .put("folder", s.folder).put("hostKey", s.hostKey).put("rtSocket", s.rtSocket).put("rtWatch", s.rtWatch)
        .put("rtUser", s.rtUser).put("rtPassword", s.rtPassword)
        .put("connections", s.connections)

    private fun key(pass: String, salt: ByteArray): SecretKeySpec {
        val f = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val k = f.generateSecret(PBEKeySpec(pass.trim().toCharArray(), salt, ROUNDS, 256)).encoded
        return SecretKeySpec(k, "AES")
    }

    fun lock(o: JSONObject, pass: String): String {
        val r = SecureRandom()
        val salt = ByteArray(16).also(r::nextBytes)
        val iv = ByteArray(12).also(r::nextBytes)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key(pass, salt), GCMParameterSpec(128, iv))
        c.updateAAD(MAGIC.toByteArray())
        val data = c.doFinal(o.toString().toByteArray(Charsets.UTF_8))
        val b = Base64.getEncoder()
        return JSONObject().put("type", MAGIC).put("v", 1).put("salt", b.encodeToString(salt))
            .put("iv", b.encodeToString(iv)).put("data", b.encodeToString(data)).toString(2)
    }

    fun unlock(text: String, pass: String): JSONObject {
        val start = text.indexOf('{')
        val o = runCatching { JSONObject(text.substring(start)) }.getOrNull()
        if (start < 0 || o == null || o.optString("type") != MAGIC)
            throw NotAnInvite(if (text.trimStart().startsWith("<")) "That link opened a web page, not the invite file. " +
                "In Synology, share the file itself and use its direct download link (or send the file and tap Open file)."
            else "That isn't an Audiobooks invite file.")
        val d = Base64.getDecoder()
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key(pass, d.decode(o.getString("salt"))), GCMParameterSpec(128, d.decode(o.getString("iv"))))
        c.updateAAD(MAGIC.toByteArray())
        val plain = try { c.doFinal(d.decode(o.getString("data"))) } catch (e: javax.crypto.AEADBadTagException) { throw WrongPassphrase() }
        return JSONObject(String(plain, Charsets.UTF_8))
    }

    /** Fills in Settings from an opened invite; the Claude key and the profile stay this phone's own. */
    fun apply(s: Settings, o: JSONObject, profile: String) {
        s.host = o.getString("host"); s.port = o.optInt("port", 22)
        s.user = o.getString("user"); s.password = o.getString("password")
        s.folder = o.optString("folder").ifBlank { Settings.DEFAULT_FOLDER }
        s.hostKey = o.optString("hostKey")
        s.rtSocket = o.optString("rtSocket"); s.rtWatch = o.optString("rtWatch")
        s.rtUser = o.optString("rtUser"); s.rtPassword = o.optString("rtPassword")
        s.connections = o.optInt("connections", 4)
        s.profile = profile
    }

    /**
     * Downloads the invite from a link. A Synology share page (…/sharing/ID) isn't the file itself, so that one is
     * tried as its direct download (…/fsdownload/ID/) too.
     */
    fun fetch(url: String, note: (String) -> Unit): String {
        var landed = url.trim()
        fun get(u: String): String {
            note("GET ${u.substringBefore('?')}")
            var c = java.net.URL(u).openConnection() as java.net.HttpURLConnection
            var hops = 0
            while (true) {
                c.connectTimeout = 15_000; c.readTimeout = 20_000; c.instanceFollowRedirects = false
                c.setRequestProperty("User-Agent", "Audiobooks")
                val code = c.responseCode
                if (code in 300..399 && hops++ < 6) {
                    val next = java.net.URL(c.url, c.getHeaderField("Location")).toString()
                    note("→ $code to ${next.substringBefore('?')}")
                    c.disconnect(); c = java.net.URL(next).openConnection() as java.net.HttpURLConnection; continue
                }
                if (code != 200) throw java.io.IOException("The link answered HTTP $code")
                landed = c.url.toString()
                return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }.also { note("got ${it.length} characters from ${c.url.host}") }
            }
        }
        val first = get(url.trim())
        if (first.contains(MAGIC)) return first
        val m = Regex("""^(https?://[^/]+)/sharing/([A-Za-z0-9]+)""").find(landed)
            ?: Regex("""(https?://[^/"']+)/sharing/([A-Za-z0-9]+)""").find(first)
        if (m != null) {
            val direct = "${m.groupValues[1]}/fsdownload/${m.groupValues[2]}/invite"
            runCatching { get(direct) }.getOrNull()?.takeIf { it.contains(MAGIC) }?.let { return it }
        }
        return first
    }

    // ---- Screens ----

    /** Settings › Make an invite: a passphrase, then save the locked file (e.g. straight into Synology Drive). */
    fun make(a: Activity, request: Int) {
        val s = Settings(a)
        if (!s.serverSet) { AlertDialog.Builder(a).setMessage("Set up the server first.").setPositiveButton("OK", null).show(); return }
        val box = a.column(20)
        box.addView(a.text("Passphrase", 13f, Ui.DIM))
        val pass = EditText(a).apply { setText(newPassphrase()); setTextColor(Ui.TEXT); isSingleLine = true }
        box.addView(pass)
        box.addView(a.text("Write it down and give it to your friend separately (say it or text it). The file has your " +
            "seedbox login but not your Claude key; their app uses Google Books for details.", 12f, Ui.DIM).margins(t = 8))
        AlertDialog.Builder(a).setTitle("Make an invite").setView(box)
            .setPositiveButton("Save the invite file") { _, _ ->
                val p = pass.text.toString().trim()
                if (p.length < 10) { AlertDialog.Builder(a).setMessage("Use at least 10 characters.").setPositiveButton("OK", null).show(); return@setPositiveButton }
                pending = lock(contents(s), p)
                pendingPass = p
                Problems.step("Make invite")
                @Suppress("DEPRECATION")
                a.startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("text/plain").putExtra(Intent.EXTRA_TITLE, "invite"), request)
            }
            .setNegativeButton("Cancel", null).show()
    }

    private var pending: String? = null
    private var pendingPass: String? = null

    /** The file was chosen: write the invite into it. */
    fun saved(a: Activity, uri: android.net.Uri) {
        val text = pending ?: return
        try {
            a.contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text.toByteArray()) }
            AlertDialog.Builder(a).setTitle("Invite saved")
                .setMessage("Put it on your NAS and share it with a link. Your friend taps Join with an invite in Setup and " +
                    "enters the link, this passphrase, and their own name:\n\n${pendingPass}")
                .setPositiveButton("OK", null)
                .setNeutralButton("Copy passphrase") { _, _ ->
                    a.getSystemService(android.content.ClipboardManager::class.java)
                        .setPrimaryClip(android.content.ClipData.newPlainText("passphrase", pendingPass))
                }.show()
        } catch (e: Exception) {
            Problems.show(a, "Couldn't save the invite", "Settings › Make an invite", e)
        } finally { pending = null }
    }

    /** Setup / Settings › Join with an invite: link (or a file), passphrase, and this person's own name. */
    fun join(a: Activity, file: String? = null, pickRequest: Int, done: () -> Unit) {
        val box = a.column(20)
        val link = EditText(a).apply { hint = "https://…  (link to the invite)"; setTextColor(Ui.TEXT); setHintTextColor(Ui.DIM); isSingleLine = true }
        if (file == null) {
            box.addView(a.text("Invite link", 13f, Ui.DIM)); box.addView(link)
        } else box.addView(a.text("Invite file opened.", 13f, Ui.ACCENT))
        box.addView(a.text("Passphrase", 13f, Ui.DIM).margins(t = 8))
        val pass = EditText(a).apply {
            setTextColor(Ui.TEXT); isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        }
        box.addView(pass)
        box.addView(a.text("Your name", 13f, Ui.DIM).margins(t = 8))
        val name = EditText(a).apply { hint = "e.g. Mike"; setText(Settings(a).profile); setTextColor(Ui.TEXT); setHintTextColor(Ui.DIM); isSingleLine = true }
        box.addView(name)
        box.addView(a.text("Your books go in your own folder on the seedbox, so you only see yours.", 12f, Ui.DIM).margins(t = 8))
        val b = AlertDialog.Builder(a).setTitle("Join with an invite").setView(box)
            .setPositiveButton("Join") { _, _ ->
                val who = Settings.cleanProfile(name.text.toString())
                if (who.isBlank()) { AlertDialog.Builder(a).setMessage("Enter your name (it names your folder).").setPositiveButton("OK", null).show(); return@setPositiveButton }
                run(a, file, link.text.toString(), pass.text.toString(), who, done)
            }
            .setNegativeButton("Cancel", null)
        if (file == null) b.setNeutralButton("Open file instead") { _, _ ->
            @Suppress("DEPRECATION")
            a.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), pickRequest)
        }
        b.show()
    }

    /** An invite file was picked: read it and ask for the passphrase. */
    fun picked(a: Activity, uri: android.net.Uri, pickRequest: Int, done: () -> Unit) {
        val text = runCatching { a.contentResolver.openInputStream(uri)!!.use { it.readBytes().toString(Charsets.UTF_8) } }
            .getOrElse { Problems.show(a, "Couldn't open that file", "Join with an invite › open file", it); return }
        join(a, text, pickRequest, done)
    }

    private fun run(a: Activity, file: String?, url: String, pass: String, who: String, done: () -> Unit) {
        Problems.step("Join with an invite")
        val wait = android.app.ProgressDialog.show(a, null, "Opening the invite…", true)
        val log = StringBuilder()
        Thread {
            try {
                val text = file ?: fetch(url) { log.appendLine(it) }
                val o = unlock(text, pass)
                log.appendLine("opened: ${o.optString("user")}@${o.optString("host")}, password ${o.optString("password").length} characters")
                val s = Settings(a)
                apply(s, o, who)
                a.runOnUiThread {
                    wait.dismiss()
                    Sync.schedule(a); Sync.now(a)
                    AlertDialog.Builder(a).setTitle("You're set up")
                        .setMessage("Connected to ${s.host} as ${s.profile}. Your books go in ${s.booksFolder}.")
                        .setPositiveButton("OK") { _, _ -> done() }.show()
                }
            } catch (e: Throwable) {
                a.runOnUiThread {
                    wait.dismiss()
                    val msg = when (e) { is WrongPassphrase, is NotAnInvite -> e.message; else -> null }
                    Problems.show(a, "Couldn't open the invite", "Join with an invite", e, message = msg, extra = log.toString())
                }
            }
        }.start()
    }
}
