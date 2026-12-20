package com.sippel.invoice

import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.SAXParserFactory

/**
 * Reads the cells of every tab in an Excel .xlsx file (text, as Excel would show it), and CSV.
 * No formulas are worked out: a formula cell gives its last saved value.
 */
object Xlsx {

    /** Tab name → rows of cells. */
    fun read(input: InputStream): LinkedHashMap<String, List<List<String>>> {
        val files = HashMap<String, ByteArray>()
        ZipInputStream(input).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                val name = e.name.trimStart('/')
                if (name.endsWith(".xml") || name.endsWith(".rels")) files[name] = zip.readBytes()
            }
        }
        require(files.containsKey("xl/workbook.xml")) { "That file isn't an Excel .xlsx workbook." }
        val shared = files["xl/sharedStrings.xml"]?.let(::sharedStrings).orEmpty()

        // Tab names in order, and which file holds each.
        val sheets = mutableListOf<Pair<String, String>>()
        parse(files.getValue("xl/workbook.xml"), object : DefaultHandler() {
            override fun startElement(uri: String?, local: String?, q: String, a: Attributes) {
                if (bare(q) == "sheet") sheets += (a.getValue("name") ?: "Sheet") to
                    (attr(a, "r:id") ?: "")
            }
        })
        val targets = HashMap<String, String>()
        files["xl/_rels/workbook.xml.rels"]?.let { rels ->
            parse(rels, object : DefaultHandler() {
                override fun startElement(uri: String?, local: String?, q: String, a: Attributes) {
                    if (bare(q) == "Relationship") {
                        val t = a.getValue("Target") ?: return
                        targets[a.getValue("Id") ?: return] = if (t.startsWith("/")) t.trimStart('/') else "xl/$t"
                    }
                }
            })
        }
        val out = LinkedHashMap<String, List<List<String>>>()
        sheets.forEachIndexed { i, (name, rid) ->
            val path = targets[rid] ?: "xl/worksheets/sheet${i + 1}.xml"
            files[path]?.let { out[name] = cells(it, shared) }
        }
        return out
    }

    private fun sharedStrings(xml: ByteArray): List<String> {
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        var inSi = false
        var inT = false
        parse(xml, object : DefaultHandler() {
            override fun startElement(uri: String?, local: String?, q: String, a: Attributes) {
                when (bare(q)) {
                    "si" -> { inSi = true; sb.setLength(0) }
                    "t" -> inT = inSi
                    "rPh" -> inSi = false.also { inT = false } // phonetic hints aren't part of the text
                }
            }
            override fun endElement(uri: String?, local: String?, q: String) {
                when (bare(q)) {
                    "t" -> inT = false
                    "rPh" -> inSi = true
                    "si" -> { out += sb.toString(); inSi = false }
                }
            }
            override fun characters(ch: CharArray, start: Int, length: Int) { if (inT) sb.append(ch, start, length) }
        })
        return out
    }

    private fun cells(xml: ByteArray, shared: List<String>): List<List<String>> {
        val rows = sortedMapOf<Int, MutableMap<Int, String>>()
        var row = 0
        var col = 0
        var type = ""
        val v = StringBuilder()
        var inV = false
        parse(xml, object : DefaultHandler() {
            override fun startElement(uri: String?, local: String?, q: String, a: Attributes) {
                when (bare(q)) {
                    "row" -> row = a.getValue("r")?.toIntOrNull() ?: (row + 1)
                    "c" -> {
                        val ref = a.getValue("r")
                        col = if (ref != null) column(ref) else col + 1
                        type = a.getValue("t") ?: ""
                        v.setLength(0)
                    }
                    "v", "t" -> inV = true
                }
            }
            override fun endElement(uri: String?, local: String?, q: String) {
                when (bare(q)) {
                    "v", "t" -> inV = false
                    "c" -> {
                        val raw = v.toString()
                        val text = when (type) {
                            "s" -> raw.trim().toIntOrNull()?.let { shared.getOrNull(it) } ?: ""
                            "b" -> if (raw == "1") "TRUE" else "FALSE"
                            "inlineStr", "str", "e" -> raw
                            else -> number(raw)
                        }
                        if (text.isNotBlank()) rows.getOrPut(row) { sortedMapOf() }[col] = text.trim()
                    }
                }
            }
            override fun characters(ch: CharArray, start: Int, length: Int) { if (inV) v.append(ch, start, length) }
        })
        return rows.values.map { cells ->
            val last = cells.keys.maxOrNull() ?: 0
            (1..last).map { cells[it] ?: "" }
        }
    }

    /** "60102.0" → "60102", "8.4755501E9" → "8475550100"; other numbers as they are. */
    private fun number(raw: String): String {
        val d = raw.trim().toBigDecimalOrNull() ?: return raw
        return d.stripTrailingZeros().toPlainString()
    }

    /** "C12" → 3 */
    private fun column(ref: String): Int {
        var n = 0
        for (ch in ref) { if (ch.isLetter()) n = n * 26 + (ch.uppercaseChar() - 'A' + 1) else break }
        return n
    }

    private fun bare(q: String) = q.substringAfter(':')
    /** "r:id" whatever the namespace prefix is. */
    private fun attr(a: Attributes, name: String): String? {
        a.getValue(name)?.let { return it }
        val local = name.substringAfter(':')
        for (i in 0 until a.length) if (a.getQName(i).substringAfter(':') == local && a.getQName(i).contains(':')) return a.getValue(i)
        return null
    }

    private fun parse(xml: ByteArray, handler: DefaultHandler) {
        val f = SAXParserFactory.newInstance()
        f.isNamespaceAware = false
        f.newSAXParser().parse(ByteArrayInputStream(xml), handler)
    }

    /** Customers from a picked file (.xlsx with any number of tabs, or .csv), and what was read. */
    fun customersFromFile(input: InputStream, fileName: String): Pair<List<Customer>, String> {
        val bytes = input.readBytes()
        val isZip = bytes.size > 2 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()
        val tabs: Map<String, List<List<String>>> = if (isZip) read(ByteArrayInputStream(bytes))
        else mapOf(fileName.substringBeforeLast('.') to csv(String(bytes, Charsets.UTF_8)))
        val found = tabs.mapValues { customers(it.value) }
        return found.values.flatten() to found.entries.joinToString { "${it.key} (${it.value.size})" }
    }

    /** A CSV file as rows (quotes and commas inside quotes handled). */
    fun csv(text: String): List<List<String>> {
        val rows = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val cell = StringBuilder()
        var quoted = false
        var i = 0
        val t = text.removePrefix("\uFEFF")
        while (i < t.length) {
            val ch = t[i]
            when {
                quoted && ch == '"' && i + 1 < t.length && t[i + 1] == '"' -> { cell.append('"'); i++ }
                ch == '"' -> quoted = !quoted
                !quoted && ch == ',' -> { row += cell.toString(); cell.setLength(0) }
                !quoted && (ch == '\n' || ch == '\r') -> {
                    if (ch == '\r' && i + 1 < t.length && t[i + 1] == '\n') i++
                    row += cell.toString(); cell.setLength(0); rows += row; row = mutableListOf()
                }
                else -> cell.append(ch)
            }
            i++
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) { row += cell.toString(); rows += row }
        return rows
    }

    /**
     * Customers from one tab: the header row is the first of the top 10 rows with a Name,
     * Customer or Client heading; each row below it is read by its headings.
     */
    fun customers(rows: List<List<String>>): List<Customer> {
        // A header row has a few headings (so a title like "Customer list 2023" above it isn't taken).
        val head = rows.take(10).indexOfFirst { r -> r.count { it.isNotBlank() } >= 2 && r.any { Regex("name|customer|client", RegexOption.IGNORE_CASE).containsMatchIn(it) } }
        if (head < 0) return emptyList()
        val names = rows[head]
        return rows.drop(head + 1).mapNotNull { r ->
            Customer.fromRow(names.indices.filter { names[it].isNotBlank() }.associate { names[it] to r.getOrElse(it) { "" } })
        }
    }
}
