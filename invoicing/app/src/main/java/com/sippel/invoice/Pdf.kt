package com.sippel.invoice

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Draws the invoice or quote the way the website's PDFs look (Letter size, measured from
 * 01.07.26_Tim_Sughroue_Invoice.pdf): logo, "Invoice for:" block, striped lines of work,
 * Notes and Total, "Make Checks Payable To".
 */
object Pdf {
    const val WIDTH = 612
    const val HEIGHT = 792

    private const val LEFT = 56.7f
    private const val RIGHT = 538.6f
    private const val TEXT_X = 59.5f
    private const val AMOUNT_X = 456.4f
    private const val AMOUNT_BOX = 453.5f
    private const val ROW = 28.35f
    private const val GRAY = 0xFFEEEEEE.toInt()

    /** "01.07.26_Tim_Sughroue_Invoice_01072026-01.pdf" */
    fun fileName(inv: Invoice, at: Long, number: String): String {
        val date = SimpleDateFormat("MM.dd.yy", Locale.US).format(Date(at))
        val who = inv.name.trim().replace(Regex("[^A-Za-z0-9 .'-]"), "").trim()
            .split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString("_").ifEmpty { "Customer" }
        return "${date}_${who}_${inv.kind}" + (if (number.isNotEmpty()) "_$number" else "") + ".pdf"
    }

    fun write(out: OutputStream, inv: Invoice, number: String, at: Long, payableTo: String, payableAddress: String, logo: Bitmap?) {
        val doc = PdfDocument()
        try {
            val page = doc.startPage(PdfDocument.PageInfo.Builder(WIDTH, HEIGHT, 1).create())
            draw(page.canvas, inv, number, at, payableTo, payableAddress, logo)
            doc.finishPage(page)
            doc.writeTo(out)
        } finally {
            doc.close()
        }
    }

    /** Draws one page in PDF points (1/72 inch). Also used to preview and test. */
    fun draw(c: Canvas, inv: Invoice, number: String, at: Long, payableTo: String, payableAddress: String, logo: Bitmap?) {
        c.drawColor(Color.WHITE)
        val roman = paint(12f, false)
        val bold = paint(12f, true)
        val small = paint(10f, false)
        val smallBold = paint(10f, true)

        if (logo != null) {
            c.drawBitmap(logo, null, RectF(189.92f, 28.35f, 414.92f, 208.35f), Paint(Paint.FILTER_BITMAP_FLAG))
        }

        // "Invoice for:" with right-aligned labels.
        c.drawText("${inv.kind} for:", 79.2f, 212.0f, bold)
        // Number and date on the right, level with the customer block.
        val infoLabel = 452f
        if (number.isNotEmpty()) {
            val l = "${inv.kind} #:"
            c.drawText(l, infoLabel - bold.measureText(l), 212.0f, bold)
            c.drawText(number, infoLabel + 6f, 212.0f, bold)
        }
        c.drawText("Date:", infoLabel - roman.measureText("Date:"), 231.8f, roman)
        c.drawText(SimpleDateFormat("MM/dd/yyyy", Locale.US).format(Date(at)), infoLabel + 6f, 231.8f, roman)
        val labelRight = 142.2f
        val rows = listOf(
            "Name:" to inv.name.trim(),
            "Street Address:" to inv.street.trim(),
            "City, State, Zip:" to inv.cityLine(),
        )
        rows.forEachIndexed { i, (label, value) ->
            val y = 231.8f + i * 19.85f
            c.drawText(label, labelRight - roman.measureText(label), y, roman)
            // The first two rows share the line with the number and date.
            c.drawText(fit(value, (if (i < 1) 380f else RIGHT) - 150.2f, roman), 150.2f, y, roman)
        }
        line(c, 283.5f)

        c.drawText("Description:", TEXT_X, 315.4f, bold)
        val items = inv.combinedLines()
        val count = maxOf(Invoice.MIN_ITEMS, items.size)
        val top = 326.0f
        for (i in 0 until count) {
            val y = top + i * ROW
            if (i % 2 == 0) fill(c, LEFT, y, RIGHT, y + ROW, GRAY)
            val item = items.getOrNull(i) ?: continue
            val amount = item.second?.let(Invoice::dollars) ?: ""
            c.drawText(fit(item.first, AMOUNT_X - TEXT_X - 8f, roman), TEXT_X, y + 17.8f, roman)
            c.drawText(fit(amount, RIGHT - AMOUNT_X, roman), AMOUNT_X, y + 17.8f, roman)
        }
        val end = top + count * ROW
        line(c, end - 2.9f)

        // Notes on the left, total on the right.
        c.drawText("Notes", TEXT_X, end + 17.1f, small)
        fill(c, AMOUNT_BOX, end, RIGHT, end + ROW, GRAY)
        c.drawText("Total:", AMOUNT_BOX - 3.5f - bold.measureText("Total:"), end + 17.7f, bold)
        c.drawText(Invoice.dollars(inv.totalValue()), AMOUNT_X, end + 17.7f, bold)
        if (inv.paid && inv.kind != Invoice.KINDS[0]) {
            val stamp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = 20f
                color = Color.rgb(46, 125, 50)
                typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            }
            val w = stamp.measureText("PAID IN FULL")
            val x = RIGHT - w - 6f
            val box = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f; color = stamp.color }
            c.drawRoundRect(RectF(x - 8f, end + 38f, RIGHT, end + 66f), 4f, 4f, box)
            c.drawText("PAID IN FULL", x, end + 59f, stamp)
        }
        var y = end + 33f
        for (l in wrap(inv.notes.trim(), 315f, small).take(14)) {
            c.drawText(l, TEXT_X, y, small)
            y += 12.5f
        }

        val footer = maxOf(622.3f, y + 20f)
        c.drawText("Make Checks Payable To:", TEXT_X, footer, small)
        c.drawText(payableTo, TEXT_X, footer + 19.9f, smallBold)
        c.drawText(payableAddress, TEXT_X, footer + 39.7f, small)
    }

    private fun paint(size: Float, bold: Boolean) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size
        color = Color.BLACK
        typeface = Typeface.create(Typeface.SERIF, if (bold) Typeface.BOLD else Typeface.NORMAL)
    }

    private fun line(c: Canvas, y: Float) {
        c.drawLine(LEFT, y, RIGHT, y, Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeWidth = 0.57f; color = Color.BLACK })
    }

    private fun fill(c: Canvas, l: Float, t: Float, r: Float, b: Float, color: Int) {
        c.drawRect(l, t, r, b, Paint().apply { this.color = color; style = Paint.Style.FILL })
    }

    /** Cuts text with "…" so it stays inside [width]. */
    private fun fit(s: String, width: Float, p: Paint): String {
        if (p.measureText(s) <= width) return s
        var n = s.length
        while (n > 0 && p.measureText(s.substring(0, n) + "…") > width) n--
        return s.substring(0, n).trimEnd() + "…"
    }

    /** Word-wraps text (keeping the line breaks that were typed) into lines that fit [width]. */
    fun wrap(s: String, width: Float, p: Paint): List<String> {
        if (s.isBlank()) return emptyList()
        val out = mutableListOf<String>()
        for (para in s.lines()) {
            var line = ""
            for (word in para.split(' ').filter { it.isNotEmpty() }) {
                val next = if (line.isEmpty()) word else "$line $word"
                if (p.measureText(next) <= width || line.isEmpty()) line = next
                else { out += line; line = word }
            }
            out += fit(line, width, p)
        }
        return out
    }
}
