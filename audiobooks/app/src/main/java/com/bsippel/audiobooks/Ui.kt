package com.bsippel.audiobooks

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.LruCache
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File

/** Small helpers for screens built in code, in the player's dark look. */
object Ui {
    const val BG = 0xFF101114.toInt()
    const val CARD = 0xFF1C1D22.toInt()
    const val TEXT = 0xFFF2F2F2.toInt()
    const val DIM = 0xFFA0A3AB.toInt()
    const val ACCENT = 0xFFF5A623.toInt()
    const val RED = 0xFFE5534B.toInt()

    fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    fun Context.text(s: CharSequence, size: Float = 16f, color: Int = TEXT, bold: Boolean = false) = TextView(this).apply {
        text = s; setTextColor(color); setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    fun Context.button(s: String, color: Int = ACCENT, textColor: Int = Color.BLACK, onClick: () -> Unit) = Button(this).apply {
        text = s; isAllCaps = false; setTextColor(textColor); setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        background = round(color, dp(24).toFloat())
        setPadding(dp(18), dp(10), dp(18), dp(10))
        setOnClickListener { onClick() }
    }

    fun Context.flatButton(s: String, onClick: () -> Unit) = button(s, CARD, TEXT, onClick)

    fun round(color: Int, radius: Float) = GradientDrawable().apply { setColor(color); cornerRadius = radius }

    fun Context.column(pad: Int = 16) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; setPadding(dp(pad), dp(pad), dp(pad), dp(pad))
    }

    fun Context.row() = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

    fun Context.card() = column(14).apply { background = round(CARD, dp(14).toFloat()) }

    fun wrap() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    fun full(h: Int = ViewGroup.LayoutParams.WRAP_CONTENT) = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h)
    fun weight(w: Float = 1f) = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, w)

    fun View.margins(l: Int = 0, t: Int = 0, r: Int = 0, b: Int = 0): View {
        val p = (layoutParams as? ViewGroup.MarginLayoutParams) ?: LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        val d = context.resources.displayMetrics.density
        p.setMargins((l * d).toInt(), (t * d).toInt(), (r * d).toInt(), (b * d).toInt())
        layoutParams = p
        return this
    }

    private val covers = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    /** The book's cover, scaled down to about [px] wide; null if it has none. */
    fun cover(path: String, px: Int): Bitmap? {
        if (path.isBlank()) return null
        val key = "$path@$px@${File(path).lastModified()}"
        covers.get(key)?.let { return it }
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, o)
        if (o.outWidth <= 0) return null
        var sample = 1
        while (o.outWidth / (sample * 2) >= px) sample *= 2
        val b = BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        covers.put(key, b)
        return b
    }

    /** A cover picture, or a plain tile with the title's first letter when there isn't one. */
    fun Context.coverView(b: Book, sizeDp: Int): View {
        val px = dp(sizeDp)
        val bmp = cover(b.cover, px)
        return if (bmp != null) ImageView(this).apply {
            setImageBitmap(bmp); scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true; background = round(CARD, dp(8).toFloat())
            layoutParams = LinearLayout.LayoutParams(px, px)
        } else text(b.title.take(1).uppercase(), sizeDp / 2.5f, DIM, true).apply {
            gravity = Gravity.CENTER; background = round(0xFF2A2C33.toInt(), dp(8).toFloat())
            layoutParams = LinearLayout.LayoutParams(px, px)
        }
    }

    /** 1 h 05 m, 12 m, 0:45 */
    fun length(ms: Long): String {
        val m = ms / 60_000
        return if (m >= 60) "${m / 60} h ${"%02d".format(m % 60)} m" else if (m > 0) "$m m" else "${ms / 1000} s"
    }

    /** 1:02:03 or 2:03 */
    fun clock(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }

    /** Dark background, and keeps every screen clear of the status bar, the navigation buttons, the camera cut-out
     *  and the keyboard (Android 15+ draws apps behind them otherwise). */
    fun Activity.dark() {
        window.decorView.setBackgroundColor(BG)
        findViewById<View>(android.R.id.content).setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout())
            val ime = insets.getInsets(android.view.WindowInsets.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            android.view.WindowInsets.CONSUMED
        }
    }
}
