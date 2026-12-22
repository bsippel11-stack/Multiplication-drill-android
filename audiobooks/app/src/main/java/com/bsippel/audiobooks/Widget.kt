package com.bsippel.audiobooks

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews

/**
 * Home-screen widget: cover, author, title, back 15 s, play/pause, ahead 15 s.
 * Every tap opens the app (the player screen), which then does what was tapped.
 */
class Widget : AppWidgetProvider() {
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) { last = ""; update(c) }

    companion object {
        @Volatile private var last = ""

        private fun open(c: Context, what: String?, code: Int, book: String): PendingIntent {
            val i = Intent(c, PlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(PlayerActivity.BOOK, book.ifBlank { null })
            if (what != null) i.putExtra(PlayerActivity.DO, what)
            if (book.isBlank()) i.setClass(c, MainActivity::class.java)
            return PendingIntent.getActivity(c, code, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }

        /** Redraws the widget (only when something it shows changed). */
        fun update(c: Context) {
            val m = AppWidgetManager.getInstance(c) ?: return
            val ids = runCatching { m.getAppWidgetIds(ComponentName(c, Widget::class.java)) }.getOrNull() ?: return
            if (ids.isEmpty()) return
            val svc = PlayerService.live
            val book = svc?.book ?: Settings(c).current.takeIf { it.isNotBlank() }?.let { Store.get(c, it) }
            val playing = svc?.player?.playWhenReady == true && svc.book != null
            val key = "${book?.id}|${book?.title}|${book?.cover}|$playing"
            if (key == last) return
            last = key
            val v = RemoteViews(c.packageName, R.layout.widget)
            v.setTextViewText(R.id.widget_title, book?.title ?: "Audiobooks")
            v.setTextViewText(R.id.widget_author, book?.author ?: "")
            val bmp = book?.let { Ui.cover(it.cover, 240) }
            if (bmp != null) v.setImageViewBitmap(R.id.widget_cover, bmp) else v.setImageViewResource(R.id.widget_cover, R.drawable.widget_cover_blank)
            v.setImageViewResource(R.id.widget_play, if (playing) androidx.media3.session.R.drawable.media3_icon_pause
                else androidx.media3.session.R.drawable.media3_icon_play)
            val id = book?.id.orEmpty()
            v.setOnClickPendingIntent(R.id.widget_root, open(c, null, 10, id))
            v.setOnClickPendingIntent(R.id.widget_cover, open(c, null, 11, id))
            v.setOnClickPendingIntent(R.id.widget_play, open(c, PlayerActivity.TOGGLE, 12, id))
            v.setOnClickPendingIntent(R.id.widget_back, open(c, PlayerActivity.BACK, 13, id))
            v.setOnClickPendingIntent(R.id.widget_forward, open(c, PlayerActivity.FORWARD, 14, id))
            runCatching { m.updateAppWidget(ids, v) }
        }
    }
}
