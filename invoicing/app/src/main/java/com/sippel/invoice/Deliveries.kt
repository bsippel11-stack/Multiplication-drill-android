package com.sippel.invoice

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.OutputConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Parts on order: reads shipping/delivery emails (through the sheet script, which reads Gmail),
 * has Claude match them to the orders on open jobs, updates the expected dates, and keeps the
 * news that needs a text to the customer: arrived early (offer an earlier visit) or delayed
 * (say why, offer new times).
 */
object Deliveries {

    data class Email(val id: String, val date: String, val from: String, val subject: String, val body: String)

    /** What Claude made of one email for one order. [expected]: yyyy-MM-dd or empty. */
    data class Update(val orderId: String, val status: String, val expected: String, val reason: String, val emailId: String)

    enum class Kind { EARLY, DELAYED }

    /** News that should go to the customer. Dates are yyyy-MM-dd. */
    data class News(val id: String, val kind: Kind, val jobId: String, val orderId: String, val product: String,
                    val was: String, val now: String, val reason: String) {
        fun toJson() = JSONObject().put("id", id).put("kind", kind.name).put("job", jobId).put("order", orderId)
            .put("product", product).put("was", was).put("now", now).put("reason", reason)

        companion object {
            fun fromJson(o: JSONObject) = runCatching {
                News(o.getString("id"), Kind.valueOf(o.getString("kind")), o.getString("job"), o.getString("order"),
                    o.optString("product"), o.optString("was"), o.optString("now"), o.optString("reason"))
            }.getOrNull()
        }
    }

    private const val PREFS = "deliveries"
    private const val CHANNEL = "deliveries"

    /** Step log of the last check, for problem reports. */
    @Volatile var lastReport: String = ""

    // ---- Stored news and seen emails ----

    fun news(c: Context): List<News> {
        val a = runCatching { JSONArray(prefs(c).getString("news", "[]")) }.getOrDefault(JSONArray())
        return (0 until a.length()).mapNotNull { News.fromJson(a.getJSONObject(it)) }
    }

    fun dismiss(c: Context, id: String) = writeNews(c, news(c).filter { it.id != id })

    private fun writeNews(c: Context, list: List<News>) {
        val a = JSONArray(); list.takeLast(30).forEach { a.put(it.toJson()) }
        prefs(c).edit().putString("news", a.toString()).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun seen(c: Context): Set<String> = prefs(c).getString("seen", "")!!.split(',').filter { it.isNotEmpty() }.toSet()

    private fun markSeen(c: Context, ids: Collection<String>) {
        val all = (prefs(c).getString("seen", "")!!.split(',').filter { it.isNotEmpty() } + ids).distinct().takeLast(400)
        prefs(c).edit().putString("seen", all.joinToString(",")).apply()
    }

    /** The phone's own key for the sheet script (mail reading and script updates; the first one it sees is kept). */
    fun key(c: Context): String = prefs(c).getString("key", null)
        ?: UUID.randomUUID().toString().replace("-", "").also { prefs(c).edit().putString("key", it).apply() }

    var Context.lastCheck: String
        get() = prefs(this).getString("lastCheck", "") ?: ""
        set(v) = prefs(this).edit().putString("lastCheck", v).apply()

    // ---- Open orders ----

    /** Orders not delivered yet, on jobs that aren't paid and done. */
    fun open(store: Store): List<Pair<Job, Order>> = store.jobs()
        .flatMap { j -> j.orders.filter { it.status != Order.DELIVERED }.map { j to it } }

    // ---- The check ----

    class Result(val checked: Int, val updated: Int, val news: List<News>, val error: String? = null)

    /** Runs on a background thread. */
    @Synchronized fun check(c: Context, baseUrl: String? = null, today: LocalDate = LocalDate.now()): Result {
        val t0 = System.currentTimeMillis()
        val log = StringBuilder()
        fun note(s: String) { log.append("[").append((System.currentTimeMillis() - t0) / 100 / 10.0).append("s] ").append(s).append('\n') }
        try {
            val settings = Settings(c)
            val store = Store.get(c)
            note("delivery check · app ${BuildConfig.VERSION_NAME} · today $today")
            val open = open(store)
            note("${open.size} part(s) on order")
            if (open.isEmpty()) return Result(0, 0, emptyList())
            if (settings.sheetUrl.isBlank()) return Result(0, 0, emptyList(), Sync.NOT_SET_UP)
            if (settings.claudeKey.isBlank()) return Result(0, 0, emptyList(), "Put your Claude key in Settings first.")
            val mail = try { fetch(settings.sheetUrl, key(c)) } catch (e: IOException) {
                note("mail: ${e.message}"); return Result(0, 0, emptyList(), e.message)
            }
            val fresh = mail.filter { it.id !in seen(c) }
            note("mail: ${mail.size} shipping emails, ${fresh.size} new")
            if (fresh.isEmpty()) { c.lastCheck = "${dateOf(System.currentTimeMillis())} ${timeOf(System.currentTimeMillis())}"; return Result(0, 0, emptyList()) }
            val updates = match(settings.claudeKey, settings.claudeModel, open.map { it.second }, fresh, today, baseUrl, ::note)
            note("claude: ${updates.size} update(s): " + updates.joinToString { "${it.orderId}→${it.status} ${it.expected}" })
            val news = apply(store, updates, today)
            markSeen(c, fresh.map { it.id })
            if (news.isNotEmpty()) writeNews(c, news(c) + news)
            c.lastCheck = "${dateOf(System.currentTimeMillis())} ${timeOf(System.currentTimeMillis())}"
            return Result(fresh.size, updates.size, news)
        } catch (e: Throwable) {
            note("error: ${e.javaClass.name}: ${e.message}")
            throw e
        } finally {
            lastReport = log.toString()
        }
    }

    fun fetch(sheetUrl: String, key: String): List<Email> {
        val reply = Net.get(sheetUrl + (if ('?' in sheetUrl) "&" else "?") + "action=mail&days=14&key=$key", 90_000)
        val o = runCatching { JSONObject(reply.text()) }.getOrNull()
            ?: throw IOException(if (reply.text().contains("accounts.google.com", true))
                "Google asked to sign in. Redeploy the sheet script (Settings › Google Sheet)." else "The sheet script didn't answer (HTTP ${reply.code}).")
        if (!o.optBoolean("ok")) throw IOException("The sheet said: " + o.optString("error", "error"))
        // An older script answers {ok, sheet} to any GET.
        val a = o.optJSONArray("mail") ?: throw IOException("Update the sheet script (Settings › Google Sheet): it can't read email yet.")
        return (0 until a.length()).map { a.getJSONObject(it) }.map {
            Email(it.optString("id"), it.optString("date"), it.optString("from"), it.optString("subject"), it.optString("body"))
        }
    }

    private val SYSTEM = """
You keep track of parts a plumber ordered online. You get the open orders and new shipping or delivery
emails. Find the emails that are about one of the orders (same product, store or order) and say what they
mean. Ignore emails about anything else. Answer with only this JSON, nothing else:
{"updates":[{"order":"order id","email":"email id","status":"shipped|delayed|delivered|on order",
 "expected":"the new expected delivery date YYYY-MM-DD, or empty if the email gives none",
 "reason":"for a delay, the reason the email gives in a few words (e.g. weather in Memphis); else empty"}]}
Use the latest email when several are about one order. "Out for delivery" is shipped with today's date.
If nothing matches, answer {"updates":[]}.
""".trimIndent()

    fun match(apiKey: String, model: String, orders: List<Order>, mail: List<Email>, today: LocalDate,
              baseUrl: String? = null, note: (String) -> Unit = {}): List<Update> {
        val o = JSONArray()
        orders.forEach { o.put(JSONObject().put("id", it.id).put("product", it.product).put("store", it.store)
            .put("url", it.url).put("expected", it.expected).put("status", it.status)) }
        val m = JSONArray()
        mail.take(40).forEach { m.put(JSONObject().put("id", it.id).put("date", it.date).put("from", it.from)
            .put("subject", it.subject).put("body", it.body.take(2000))) }
        val client = AnthropicOkHttpClient.builder().apiKey(apiKey).timeout(java.time.Duration.ofSeconds(90))
            .apply { if (baseUrl != null) baseUrl(baseUrl) }.build()
        try {
            val params = MessageCreateParams.builder()
                .model(model)
                .maxTokens(3000L)
                .system(SYSTEM)
                .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.LOW).build())
                .addUserMessage("Today is $today.\nOrders: $o\nEmails: $m")
                .build()
            note("sending ${orders.size} orders, ${mail.size} emails to Claude…")
            val r = client.messages().create(params)
            note("answer: stop_reason=${r.stopReason().map { it.toString() }.orElse("none")} usage=${r.usage().toString().take(200)}")
            val text = r.content().mapNotNull { b -> b.text().orElse(null)?.text() }.joinToString("\n")
            note("text: ${text.take(1500)}")
            return parse(text, orders.map { it.id }.toSet())
        } finally {
            runCatching { client.close() }
        }
    }

    fun parse(text: String, orderIds: Set<String>): List<Update> {
        val start = text.indexOf('{'); val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return emptyList()
        val a = runCatching { JSONObject(text.substring(start, end + 1)).optJSONArray("updates") }.getOrNull() ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull {
            val id = it.optString("order")
            if (id !in orderIds) return@mapNotNull null
            val status = when (it.optString("status").lowercase(Locale.US).trim()) {
                "delivered" -> Order.DELIVERED
                "delayed" -> Order.DELAYED
                "shipped", "out for delivery" -> Order.SHIPPED
                else -> Order.WAITING
            }
            val expected = it.optString("expected").trim().takeIf { d -> Regex("\\d{4}-\\d{2}-\\d{2}").matches(d) }.orEmpty()
            Update(id, status, expected, it.optString("reason").trim(), it.optString("email"))
        }
    }

    /** Saves the updates on the jobs, and returns the news worth texting the customer about. */
    fun apply(store: Store, updates: List<Update>, today: LocalDate): List<News> {
        val news = mutableListOf<News>()
        // The last update per order wins.
        for (u in updates.associateBy { it.orderId }.values) {
            val job = store.jobs().firstOrNull { j -> j.orders.any { it.id == u.orderId } } ?: continue
            val old = job.orders.first { it.id == u.orderId }
            val newDate = if (u.status == Order.DELIVERED) today.toString() else u.expected.ifEmpty { old.expected }
            val later = old.expected.isNotEmpty() && newDate > old.expected
            val status = if (u.status != Order.DELIVERED && later) Order.DELAYED else u.status
            val text = when (status) {
                Order.DELIVERED -> "Delivered ${niceDay(today.toString())}"
                Order.DELAYED -> "Delayed" + (if (u.reason.isNotBlank()) ": ${u.reason}" else "") + " · now ${niceDay(newDate)}"
                Order.SHIPPED -> "Shipped · arrives ${niceDay(newDate)}"
                else -> old.news
            }
            val updated = old.copy(status = status, expected = newDate, news = text)
            store.put(job.copy(orders = job.orders.map { if (it.id == old.id) updated else it }, updated = System.currentTimeMillis()))
            val early = status == Order.DELIVERED && old.expected.isNotEmpty() && today.toString() < old.expected
            if (early) news += News(newId(), Kind.EARLY, job.id, old.id, old.product, old.expected, today.toString(), "")
            else if (status == Order.DELAYED && (later || old.status != Order.DELAYED))
                news += News(newId(), Kind.DELAYED, job.id, old.id, old.product, old.expected, newDate, u.reason)
        }
        return news
    }

    // ---- Texts to the customer ----

    private val DAY = DateTimeFormatter.ofPattern("EEE MMM d", Locale.US)

    fun niceDay(day: String): String = runCatching { LocalDate.parse(day).format(DAY) }.getOrDefault(day)

    /** The text offering visit times. [intro]: the news first, if any. */
    fun offerText(firstName: String, intro: String, times: List<Long>): String {
        val f = java.text.SimpleDateFormat("EEE MMM d 'at' h:mm a", Locale.US)
        return buildString {
            append("Hi").append(if (firstName.isNotBlank()) " $firstName" else "").append(", this is Sippel Plumbing. ")
            if (intro.isNotBlank()) append(intro.trim()).append(' ')
            if (times.size == 1) append("I could come ${f.format(java.util.Date(times[0]))}. Does that work for you?")
            else {
                append("I could come any of these times:\n")
                times.sorted().forEachIndexed { i, t -> append("${i + 1}. ${f.format(java.util.Date(t))}\n") }
                append("Which works best for you? Just reply with the number.")
            }
        }
    }

    fun earlyIntro(n: News) = "Good news: the ${n.product.take(60)} for your job arrived early, so I can come sooner than planned."

    fun delayIntro(n: News) = "Sorry, the ${n.product.take(60)} for your job is delayed" +
        (if (n.reason.isNotBlank()) " (${n.reason.trim().trimEnd('.')})" else "") +
        ". It's now due ${niceDay(n.now)}, so we'll need a new day."

    // ---- Every few hours in the background ----

    fun schedule(c: Context) {
        val req = PeriodicWorkRequestBuilder<Check>(4, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        runCatching { WorkManager.getInstance(c).enqueueUniquePeriodicWork("deliveries", ExistingPeriodicWorkPolicy.KEEP, req) }
    }

    class Check(c: Context, p: WorkerParameters) : Worker(c, p) {
        override fun doWork(): androidx.work.ListenableWorker.Result {
            val r = runCatching { check(applicationContext) }.getOrNull() ?: return androidx.work.ListenableWorker.Result.success()
            if (r.news.isNotEmpty()) notify(applicationContext, r.news)
            return androidx.work.ListenableWorker.Result.success()
        }
    }

    fun notify(c: Context, news: List<News>) {
        val nm = c.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Parts deliveries", NotificationManager.IMPORTANCE_DEFAULT))
        val first = news.first()
        val title = if (news.size > 1) "📦 ${news.size} delivery updates" else when (first.kind) {
            Kind.EARLY -> "📦 Arrived early: ${first.product}"
            Kind.DELAYED -> "⏳ Delayed: ${first.product}"
        }
        val text = when (first.kind) {
            Kind.EARLY -> "Text the customer to offer an earlier visit?"
            Kind.DELAYED -> (first.reason.ifBlank { "Delayed" }) + " · now ${niceDay(first.now)}. Text the customer new times?"
        }
        val open = PendingIntent.getActivity(c, 7, Intent(c, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(c, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title).setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open).setAutoCancel(true).build()
        runCatching { nm.notify(4242, n) }
    }
}
