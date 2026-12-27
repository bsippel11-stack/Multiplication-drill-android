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
 * An invite: the seedbox login (and where rTorrent is) in a file locked with a passphrase. You send the file (and the
 * app) however you like; a friend's app opens it and sets itself up. Never holds the Claude API key: without one,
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
        .put("connections", s.connections).put("includeMain", s.includeMain)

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
            throw NotAnInvite("That isn't an Audiobooks invite file.")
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
        s.includeMain = o.optBoolean("includeMain")
        s.profile = profile
        s.managed = true
    }

    // ---- Screens ----

    /** Settings › Make an invite: a passphrase, then save the locked file (e.g. straight into Synology Drive). */
    fun make(a: Activity, request: Int) {
        val s = Settings(a)
        if (!s.serverSet || s.managed) { AlertDialog.Builder(a).setMessage(if (s.managed) "This phone was set up from an invite, so it can't make one."
            else "Set up the server first.").setPositiveButton("OK", null).show(); return }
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
                .setMessage("Send your friend this file and the app. In Setup they tap Join with an invite, pick the file, and " +
                    "enter this passphrase and their own name:\n\n${pendingPass}")
                .setPositiveButton("OK", null)
                .setNeutralButton("Copy passphrase") { _, _ ->
                    a.getSystemService(android.content.ClipboardManager::class.java)
                        .setPrimaryClip(android.content.ClipData.newPlainText("passphrase", pendingPass))
                }.show()
        } catch (e: Exception) {
            Problems.show(a, "Couldn't save the invite", "Settings › Make an invite", e)
        } finally { pending = null }
    }

    /** Setup / Settings › Join with an invite: pick the invite file, then the passphrase and this person's name. */
    fun join(a: Activity, pickRequest: Int) {
        Problems.step("Join with an invite: pick file")
        @Suppress("DEPRECATION")
        a.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), pickRequest)
    }

    /** The invite file was picked: ask for the passphrase and name, then set up. */
    fun picked(a: Activity, uri: android.net.Uri, done: () -> Unit) {
        val text = runCatching { a.contentResolver.openInputStream(uri)!!.use { it.readBytes().toString(Charsets.UTF_8) } }
            .getOrElse { Problems.show(a, "Couldn't open that file", "Join with an invite › open file", it); return }
        if (!text.contains(MAGIC)) {
            AlertDialog.Builder(a).setMessage("That isn't an Audiobooks invite file.").setPositiveButton("OK", null).show(); return
        }
        val box = a.column(20)
        box.addView(a.text("Passphrase", 13f, Ui.DIM))
        val pass = EditText(a).apply {
            setTextColor(Ui.TEXT); isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        }
        box.addView(pass)
        box.addView(a.text("Your name", 13f, Ui.DIM).margins(t = 8))
        val name = EditText(a).apply { hint = "e.g. Mike"; setText(Settings(a).profile); setTextColor(Ui.TEXT); setHintTextColor(Ui.DIM); isSingleLine = true }
        box.addView(name)
        box.addView(a.text("Your books go in your own folder on the seedbox, so you only see yours.", 12f, Ui.DIM).margins(t = 8))
        AlertDialog.Builder(a).setTitle("Join with an invite").setView(box)
            .setPositiveButton("Join") { _, _ ->
                val who = Settings.cleanProfile(name.text.toString())
                if (who.isBlank()) { AlertDialog.Builder(a).setMessage("Enter your name (it names your folder).").setPositiveButton("OK", null).show(); return@setPositiveButton }
                run(a, text, pass.text.toString(), who, done)
            }
            .setNegativeButton("Cancel", null).show()
    }

    private fun run(a: Activity, text: String, pass: String, who: String, done: () -> Unit) {
        Problems.step("Join with an invite")
        val wait = android.app.ProgressDialog.show(a, null, "Opening the invite…", true)
        val log = StringBuilder()
        Thread {
            try {
                val o = unlock(text, pass)
                log.appendLine("opened: ${o.optString("user")}@${o.optString("host")}, password ${o.optString("password").length} characters")
                val s = Settings(a)
                apply(s, o, who)
                a.runOnUiThread {
                    wait.dismiss()
                    Sync.schedule(a); Sync.now(a)
                    AlertDialog.Builder(a).setTitle("You're set up")
                        .setMessage("Connected to the seedbox as ${s.profile}. Your books go in your own folder.")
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
