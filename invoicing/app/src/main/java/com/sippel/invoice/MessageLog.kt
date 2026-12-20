package com.sippel.invoice

import android.app.Notification
import android.app.Person
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.provider.Settings as AndroidSettings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A text someone sent, as it showed up in a notification. */
data class Msg(
    val time: Long,
    /** Contact name, or their number when they aren't a contact. */
    val sender: String,
    /** "tel:+18475550100", or a contact link; may be empty. */
    val uri: String,
    val text: String,
) {
    fun toJson(): JSONObject = JSONObject().put("t", time).put("s", sender).put("u", uri).put("x", text)

    companion object {
        fun fromJson(o: JSONObject) = Msg(o.optLong("t"), o.optString("s"), o.optString("u"), o.optString("x"))
    }
}

/**
 * Keeps the last few weeks of incoming texts seen in notifications (only on this phone), so a
 * tapped address can be matched to who sent it. Chat (RCS) texts can't be read any other way.
 */
class MessageLog private constructor(private val file: File) {
    private var items = mutableListOf<Msg>()

    init {
        runCatching {
            val a = JSONArray(file.readText())
            items = (0 until a.length()).map { Msg.fromJson(a.getJSONObject(it)) }.toMutableList()
        }
    }

    @Synchronized fun all(): List<Msg> = items.sortedByDescending { it.time }

    @Synchronized fun add(msgs: List<Msg>) {
        var changed = false
        for (m in msgs) {
            if (m.text.isBlank()) continue
            if (items.any { it.text == m.text && it.sender == m.sender }) continue
            items += m
            changed = true
        }
        if (!changed) return
        val cutoff = System.currentTimeMillis() - KEEP_DAYS * 86_400_000L
        items = items.filter { it.time >= cutoff }.sortedByDescending { it.time }.take(MAX).toMutableList()
        file.writeText(JSONArray(items.map { it.toJson() }).toString())
    }

    companion object {
        private const val KEEP_DAYS = 30
        private const val MAX = 500
        @Volatile private var instance: MessageLog? = null
        fun get(c: Context): MessageLog = instance ?: synchronized(this) {
            instance ?: MessageLog(File(c.applicationContext.filesDir, "messages.json")).also { instance = it }
        }

        fun enabled(c: Context): Boolean {
            val flat = AndroidSettings.Secure.getString(c.contentResolver, "enabled_notification_listeners") ?: return false
            val me = ComponentName(c, MessageWatcher::class.java)
            return flat.split(':').any { ComponentName.unflattenFromString(it) == me }
        }

        /** The texts in a notification, from other people (not ones you sent). */
        fun extract(n: Notification, now: Long = System.currentTimeMillis()): List<Msg> {
            val ex = n.extras ?: return emptyList()
            val title = ex.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
                ?: ex.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
            @Suppress("DEPRECATION")
            val bundles = ex.getParcelableArray(Notification.EXTRA_MESSAGES)
            if (bundles != null && bundles.isNotEmpty()) {
                return bundles.mapNotNull { it as? Bundle }.mapNotNull { b ->
                    val text = b.getCharSequence("text")?.toString() ?: return@mapNotNull null
                    @Suppress("DEPRECATION")
                    val person = if (Build.VERSION.SDK_INT >= 28) b.getParcelable<Person>("sender_person") else null
                    val name = person?.name?.toString() ?: b.getCharSequence("sender")?.toString()
                    // No sender means you sent it.
                    if (name == null && person == null) return@mapNotNull null
                    Msg(b.getLong("time", now).takeIf { it > 0 } ?: now, name ?: title, person?.uri.orEmpty(), text)
                }
            }
            val text = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: ex.getCharSequence(Notification.EXTRA_TEXT))?.toString()
            if (text.isNullOrBlank() || title.isBlank()) return emptyList()
            return listOf(Msg(now, title, "", text))
        }
    }
}

/** Notices incoming texts (with your permission) and remembers them in [MessageLog]. */
class MessageWatcher : NotificationListenerService() {
    override fun onListenerConnected() {
        runCatching { activeNotifications?.forEach(::onNotificationPosted) }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName == packageName) return
        val n = sbn.notification ?: return
        val isText = n.category == Notification.CATEGORY_MESSAGE ||
            n.extras?.containsKey(Notification.EXTRA_MESSAGES) == true ||
            sbn.packageName in TEXT_APPS
        if (!isText) return
        runCatching { MessageLog.get(this).add(MessageLog.extract(n, sbn.postTime)) }
    }

    companion object {
        val TEXT_APPS = setOf("com.google.android.apps.messaging", "com.samsung.android.messaging",
            "com.android.mms", "com.android.messaging", "com.verizon.messaging.vzmsgs", "com.motorola.messages",
            "com.textra", "com.p1.chompsms")
    }
}
