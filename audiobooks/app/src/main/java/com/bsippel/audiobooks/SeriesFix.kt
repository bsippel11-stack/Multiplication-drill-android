package com.bsippel.audiobooks

import android.app.Activity
import android.app.AlertDialog
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.Spinner
import com.bsippel.audiobooks.Ui.choices
import com.bsippel.audiobooks.Ui.column
import com.bsippel.audiobooks.Ui.dp
import com.bsippel.audiobooks.Ui.margins
import com.bsippel.audiobooks.Ui.text

/** "Correct series": pick one of the library's series, type a new one, or take the book out of any series. */
object SeriesFix {
    const val NEW = "Type a new series name…"
    const val NONE = "Not in a series"

    /** The dropdown's choices: type-new, none, then every series on the library's shelves. */
    fun options(books: List<Book>) = listOf(NEW, NONE) + Shelves.group(books).map { it.name }.filter { it != "Books" }

    /** The choice for [b] as the library shows it now. */
    fun current(books: List<Book>, b: Book): String =
        if (b.series.isBlank()) NONE else Shelves.group(books).firstOrNull { s -> s.name != "Books" && s.books.any { it.id == b.id } }?.name ?: NEW

    fun save(c: android.content.Context, id: String, series: String, number: String) {
        Problems.step("Correct series: \"$series\" #$number")
        Store.update(c, id) { it?.copy(series = series.trim(), seriesNumber = number.trim(), seriesFixed = true) }
    }

    fun ask(a: Activity, b: Book, done: () -> Unit = {}) {
        Problems.step("Correct series for ${b.title}")
        val books = Store.all(a)
        val opts = options(books)
        val page = a.column(20)
        page.addView(a.text(b.title, 15f, Ui.DIM).apply { maxLines = 2 })
        page.addView(a.text("Series", 13f, Ui.DIM).margins(t = 12))
        val spin = Spinner(a)
        a.choices(spin, opts)
        page.addView(spin)
        val name = EditText(a).apply {
            hint = "Series name"; setText(b.series); setTextColor(Ui.TEXT); setHintTextColor(Ui.DIM)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS; isSingleLine = true
        }
        page.addView(name)
        page.addView(a.text("Book number in the series", 13f, Ui.DIM).margins(t = 12))
        val num = EditText(a).apply {
            setText(b.seriesNumber); setTextColor(Ui.TEXT); setHintTextColor(Ui.DIM); hint = "e.g. 4"
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL; isSingleLine = true
        }
        page.addView(num)
        spin.setSelection(opts.indexOf(current(books, b)).coerceAtLeast(0))
        fun showFields() {
            val pick = opts[spin.selectedItemPosition]
            name.visibility = if (pick == NEW) View.VISIBLE else View.GONE
            num.isEnabled = pick != NONE
        }
        spin.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, i: Int, id: Long) = showFields()
            override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
        }
        showFields()
        AlertDialog.Builder(a).setTitle("Correct series").setView(android.widget.ScrollView(a).apply { addView(page) })
            .setPositiveButton("Save") { _, _ ->
                when (val pick = opts[spin.selectedItemPosition]) {
                    NONE -> save(a, b.id, "", "")
                    NEW -> save(a, b.id, name.text.toString(), num.text.toString())
                    else -> save(a, b.id, pick, num.text.toString())
                }
                done()
            }
            .setNegativeButton("Cancel", null).show()
    }
}
