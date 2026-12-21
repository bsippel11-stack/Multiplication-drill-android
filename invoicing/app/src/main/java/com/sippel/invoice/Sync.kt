package com.sippel.invoice

import android.content.Context
import android.util.Base64
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Copies invoices, trips, gas and repairs to the Google Sheet through the sheet's script link
 * (see sheet-script.gs). Each row carries its ID, so sending twice never makes duplicates.
 */
object Sync {

    class Result(val sent: Int, val error: String? = null)

    /** Uploads as soon as there's internet, even if the app is closed by then. */
    fun schedule(c: Context) {
        val req = OneTimeWorkRequestBuilder<Upload>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        runCatching { WorkManager.getInstance(c).enqueueUniqueWork("upload", ExistingWorkPolicy.REPLACE, req) }
    }

    /** Takes deleted rows out of the sheet once they're past the hour Undo keeps them for. */
    fun scheduleDeletes(c: Context) {
        val req = OneTimeWorkRequestBuilder<Upload>()
            .setInitialDelay(Trashed.HOLD_MS / 60_000 + 2, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        runCatching { WorkManager.getInstance(c).enqueueUniqueWork("deletes", ExistingWorkPolicy.REPLACE, req) }
    }

    class Upload(c: Context, p: WorkerParameters) : Worker(c, p) {
        override fun doWork(): androidx.work.ListenableWorker.Result {
            val r = run(applicationContext)
            return when {
                r.error == null -> androidx.work.ListenableWorker.Result.success()
                r.error == NOT_SET_UP || r.error == OLD_SCRIPT -> androidx.work.ListenableWorker.Result.success()
                runAttemptCount < 8 -> androidx.work.ListenableWorker.Result.retry()
                else -> androidx.work.ListenableWorker.Result.failure()
            }
        }
    }

    const val NOT_SET_UP = "The Google Sheet isn't set up yet (Settings)."
    const val OLD_SCRIPT = "Update the sheet script (Settings) so job photos go to Google Drive."

    @Synchronized fun run(c: Context): Result {
        val settings = Settings(c)
        val store = Store.get(c)
        // Past a week in Recently deleted: their PDF and receipt photo go too.
        store.emptyTrash().forEach { pdfFile(c, it.id).delete(); Receipts.file(c, it.id).delete(); JobPhotos.deleteJob(c, it.id) }
        if (settings.sheetUrl.isBlank()) return Result(0, NOT_SET_UP)
        // A newer script came with this app: send it to the sheet first (once).
        SheetScript.autoUpdate(c)
        val pending = store.pending()
        val deletes = store.deleted()
        if (pending.isEmpty() && deletes.isEmpty() && JobPhotos.pending(c, store).isEmpty()) return Result(0)
        // A few at a time, so a slow connection still gets somewhere.
        var sent = 0
        for (batch in pending.chunked(10).ifEmpty { listOf(emptyList()) }) {
            val counted = store.logs().filter { it[Spend.COUNTED_IN].isNotEmpty() }.groupBy { it[Spend.COUNTED_IN] }
            val body = payload(batch, if (sent == 0) deletes else emptyList(), receipt = { Receipts.file(c, it) },
                receiptRefs = { id -> counted[id].orEmpty().joinToString(", ", transform = ::ref) }) { pdfFile(c, it) }
            val reply = try {
                Net.post(settings.sheetUrl, body.toString().toByteArray(), "application/json", 90_000)
            } catch (e: IOException) {
                return Result(sent, e.message)
            }
            val answer = parse(reply) ?: return Result(sent, explain(reply))
            if (!answer.optBoolean("ok")) return Result(sent, "The sheet said: " + answer.optString("error", "error"))
            val links = answer.optJSONObject("links") ?: JSONObject()
            store.markUploaded(batch.associate { it.id to it.updated }, links.keys().asSequence().associateWith { links.getString(it) })
            if (sent == 0) store.clearDeleted(deletes)
            sent += batch.size
        }
        // Job photos, one at a time (they're big). Moving ones already in Drive needs script version 3.
        var canMove: Boolean? = null
        for (p in JobPhotos.pending(c, store)) {
            val job = store.job(p.jobId) ?: continue
            if (p.link.isNotEmpty()) {
                if (canMove == null) canMove = runCatching { SheetScript.status(settings.sheetUrl).version >= 3 }.getOrDefault(false)
                if (canMove != true) continue
            }
            val reply = try {
                Net.post(settings.sheetUrl, JobPhotos.body(c, p, job).toString().toByteArray(), "application/json", 90_000)
            } catch (e: IOException) { return Result(sent, e.message) }
            val answer = parse(reply) ?: return Result(sent, explain(reply))
            if (!answer.optBoolean("ok")) return Result(sent, "The sheet said: " + answer.optString("error", "error"))
            val link = answer.optJSONObject("links")?.optString(p.id).orEmpty()
            // An older script ignores photos: don't send them again and again.
            if (link.isEmpty()) return Result(sent, OLD_SCRIPT)
            JobPhotos.update(c, p.id) { it.copy(link = link, place = JobPhotos.place(job)) }
            sent++
        }
        settings.lastSync = "${dateOf(System.currentTimeMillis())} ${timeOf(System.currentTimeMillis())}"
        return Result(sent)
    }

    /** Reads the "Old customers" tab through the sheet script. Returns how many, or an error. */
    fun importCustomers(c: Context): Pair<Int, String?> {
        val url = Settings(c).sheetUrl
        val source = Settings(c).oldSheetUrl
        if (url.isBlank()) return 0 to NOT_SET_UP
        val reply = try {
            Net.get(url + (if ('?' in url) "&" else "?") + "action=customers" +
                (if (source.isNotBlank()) "&source=" + java.net.URLEncoder.encode(source, "UTF-8") else ""), 120_000)
        } catch (e: IOException) { return 0 to e.message }
        val o = parse(reply) ?: return 0 to explain(reply)
        if (!o.optBoolean("ok")) return 0 to o.optString("error", "The sheet couldn't read the old customers.")
        val rows = o.optJSONArray("rows") ?: JSONArray()
        val list = (0 until rows.length()).mapNotNull { i ->
            val r = rows.optJSONObject(i) ?: return@mapNotNull null
            Customer.fromRow(r.keys().asSequence().associateWith { r.optString(it) })
        }
        val tabs = o.optJSONArray("tabs")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
        if (list.isEmpty()) return 0 to "No customer names found" +
            (if (tabs.isEmpty()) ". No tab has a Name or Customer heading in its first 10 rows." else " in: ${tabs.joinToString()}")
        lastImport = "Read ${list.size} rows from ${tabs.joinToString().ifEmpty { "the sheet" }}"
        return Store.get(c).setCustomers(list) to null
    }

    /** What the last import read, for showing in Settings. */
    @Volatile var lastImport = ""

    fun pdfFile(c: Context, jobId: String) = File(File(c.filesDir, "pdf"), "$jobId.pdf")

    private fun parse(r: Reply): JSONObject? = runCatching { JSONObject(r.text()) }.getOrNull()

    private fun explain(r: Reply): String = explainReply(r)

    /** A reply from the sheet link that isn't the script's JSON: what Google said, and what to do. */
    fun explainReply(r: Reply): String {
        val said = r.gist()
        return when {
            r.text().contains("accounts.google.com", true) || said.contains("Sign in", true) ->
                "Google asked to sign in. In the script, deploy with \"Who has access: Anyone\"."
            r.code == 404 -> "The sheet link wasn't found. Check it in Settings."
            needsAccess(said) -> "Google hasn't allowed the sheet script to use this yet (Google said: $said).\n$ACCESS_STEPS"
            else -> "The sheet sent back a page instead of the script's answer (HTTP ${r.code}). Google said: ${said.ifEmpty { "(nothing)" }}"
        }
    }

    fun needsAccess(s: String) = Regex("(?i)permission|authori[sz]").containsMatchIn(s)

    const val ACCESS_STEPS = "To allow it (once; on a computer, or in Chrome on the phone with ⋮ › Desktop site): open the sheet › " +
        "Extensions › Apps Script. In the function list at the top pick allowAccess, tap ▷ Run, then Review " +
        "permissions › your account › Advanced › Go to project › Allow. Nothing needs deploying again. " +
        "(No allowAccess in the list? Paste the newest script first: Settings › Copy the sheet script, then Save.)"

    /** What's sent: one entry per row, as column name → value. */
    fun payload(records: List<Record>, deletes: List<Pair<String, String>>, receipt: (String) -> File? = { null },
                receiptRefs: (String) -> String = { "" }, pdf: (String) -> File?): JSONObject {
        val rows = JSONArray()
        for (r in records) {
            val o = JSONObject().put("id", r.id)
            when (r) {
                is Job -> {
                    val inv = r.invoice
                    o.put("tab", "Invoices").put("values", JSONObject()
                        .put("Date", dateOf(r.pdfAt))
                        // The ' keeps the sheet from turning it into a number.
                        .put("Number", "'" + r.shownNumber())
                        .put("Visit", if (r.visitAt > 0) "${dateOf(r.visitAt)} ${timeOf(r.visitAt)}" else "")
                        .put("Type", inv.kind)
                        .put("Customer", inv.name.trim())
                        .put("Phone", inv.phone.trim())
                        .put("Street", inv.street.trim())
                        .put("City", inv.city.trim())
                        .put("State", inv.state.trim())
                        .put("Zip", inv.zip.trim())
                        .put("Work", inv.combinedLines().joinToString("\n") { (what, amount) ->
                            what + (amount?.let { "  " + Invoice.dollars(it) } ?: "")
                        })
                        .put("Total", inv.totalValue().toDouble())
                        .put("Payment", if (inv.kind == Invoice.KINDS[0]) "" else inv.payment)
                        .put("Paid in full", if (inv.paid && inv.kind != Invoice.KINDS[0]) "Yes" else "")
                        .put("Expenses", number(inv.expenses))
                        // Which scanned receipts are in those expenses (the rest are parts-search estimates).
                        .put("Receipts in expenses", receiptRefs(r.id))
                        .put("Estimates in expenses", r.partCosts.filter { it.receipt.isEmpty() }.let { e ->
                            if (e.isEmpty()) "" else Spend.sum(e).let { s -> number(Invoice.plain(s)) } })
                        .put("Miles", number(inv.mileage))
                        .put("Notes", inv.notes.trim()))
                    val f = pdf(r.id)
                    if (f != null && f.exists()) {
                        o.put("pdfName", r.pdfName).put("pdf", encode(f.readBytes()))
                        if (r.driveLink.isNotEmpty()) o.put("oldLink", r.driveLink)
                    }
                }
                is Trip -> o.put("tab", "Trips").put("values", JSONObject()
                    .put("Date", dateOf(r.start))
                    .put("Left", timeOf(r.start))
                    .put("Back", timeOf(r.end))
                    .put("Miles", r.miles.let { Math.round(it * 10) / 10.0 })
                    .put("For", r.label)
                    .put("Address", r.address)
                    .put("Notes", r.notes))
                is LogEntry -> if (r.kind == LogKind.GAS.name || r.kind == LogKind.RECEIPT.name) {
                    val v = spendValues(r)
                    o.put("tab", SPEND_TAB).put("values", v)
                    if (r.kind == LogKind.RECEIPT.name) {
                        // The photo goes to Google Drive › Sippel Receipts once, named so the sheet's row finds it.
                        val link = r[Receipts.LINK]
                        val f = receipt(r.id)
                        o.put("imageName", v.getString("Photo file"))
                        if (link.isNotEmpty()) o.put("renameLink", link).also { v.put("Photo", link) }
                        else if (f != null && f.exists()) o.put("image", encode(f.readBytes()))
                    }
                } else {
                    val kind = LogKind.valueOf(r.kind)
                    val v = JSONObject().put("Date", r.date)
                    for (f in kind.fields) v.put(f.label.removeSuffix(" $").trim(), if (f.number) number(r[f.key]) else r[f.key].trim())
                    o.put("tab", kind.tab).put("values", v)
                }
            }
            rows.put(o)
        }
        return JSONObject().put("rows", rows)
            .put("delete", JSONArray(deletes.map { JSONObject().put("tab", it.first).put("id", it.second) }))
    }

    /** A gas or receipt row of the "Gas & Receipts" tab. */
    fun spendValues(r: LogEntry): JSONObject {
        val gas = r.kind == LogKind.GAS.name
        val ref = ref(r)
        val v = JSONObject()
            .put("Date", r.date)
            .put("Category", if (gas) "Gas" else category(r))
            .put("Store", (if (gas) r["station"] else r["store"]).trim())
            .put("Total", number(r["total"]))
            .put("Gallons", number(r["gallons"]))
            .put("Price per gallon", number(r["price"]))
            .put("Odometer", number(r["odometer"]))
            .put("For job", if (gas) "" else r["job"].trim())
            .put("Items", if (gas) "" else r["items"].trim())
            .put("Notes", r["notes"].trim())
            .put("Ref", ref)
            // So the receipt and the job's Expenses aren't both added up.
            .put("In job expenses", if (r[Spend.COUNTED_IN].isNotEmpty()) "Yes" else "")
        v.put("Photo file", if (gas || r[Receipts.PHOTO].isEmpty() && r[Receipts.LINK].isEmpty()) "" else photoName(r))
        return v
    }

    /** A receipt's category: what Claude read (or was picked), else Parts when it's tagged to a job. */
    fun category(r: LogEntry): String = r["category"].trim().ifEmpty { if (r[Receipts.JOB_ID].isNotEmpty()) "Parts" else "Receipt" }

    /** Short reference on the row and in the photo's name: R-1a2b3c (receipt) or G-1a2b3c (gas). */
    fun ref(r: LogEntry) = (if (r.kind == LogKind.GAS.name) "G-" else "R-") + r.id.filter { it.isLetterOrDigit() }.take(6)

    /** "2026-12-21 Home Depot \$45.67 R-1a2b3c.jpg": sorts by date in Drive, and the Ref finds the row. */
    fun photoName(r: LogEntry): String {
        val total = Invoice.money(r["total"])?.let { " " + Invoice.dollars(it) }.orEmpty()
        val store = r["store"].trim().replace(Regex("[\\\\/:*?\"<>|]"), "-").ifEmpty { "Receipt" }
        return "${r.date} $store$total ${ref(r)}.jpg".replace(Regex("\\s+"), " ")
    }

    /** Numbers go up as numbers so the sheet can add them; anything else as typed. */
    private fun number(s: String): Any {
        val t = s.trim().replace("$", "").replace(",", "")
        return t.toDoubleOrNull() ?: s.trim()
    }

    /** Base64 here is Android's; tests swap in Java's through this. */
    internal var encode: (ByteArray) -> String = { Base64.encodeToString(it, Base64.NO_WRAP) }
}
