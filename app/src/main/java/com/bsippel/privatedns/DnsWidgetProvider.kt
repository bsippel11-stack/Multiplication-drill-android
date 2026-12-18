package com.bsippel.privatedns

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews

class DnsWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        render(context, manager, ids)
        DnsWatchJob.schedule(context) // also re-arms the watcher after a reboot
    }

    override fun onDisabled(context: Context) = DnsWatchJob.cancel(context)

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_TOGGLE) {
            if (!PrivateDns.toggle(context)) PrivateDns.refreshUi(context) // e.g. permission was removed
            return
        }
        super.onReceive(context, intent)
    }

    companion object {
        private const val ACTION_TOGGLE = "com.bsippel.privatedns.TOGGLE"

        fun render(context: Context, manager: AppWidgetManager, ids: IntArray) {
            if (ids.isEmpty()) return
            val state = PrivateDns.state(context)
            // Set up: tap switches it right here. Otherwise: tap opens the setting.
            val tap = if (PrivateDns.canWrite(context) && PrivateDns.hostname(context).isNotEmpty()) {
                PendingIntent.getBroadcast(context, 0,
                    Intent(context, DnsWidgetProvider::class.java).setAction(ACTION_TOGGLE),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            } else {
                PendingIntent.getActivity(context, 0, Intent(context, OpenSettingsActivity::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            }

            val views = RemoteViews(context.packageName, R.layout.widget_dns).apply {
                setTextViewText(R.id.widget_status, PrivateDns.shortLabel(context))
                setInt(R.id.widget_root, "setBackgroundResource",
                    if (state == PrivateDns.State.OFF) R.drawable.widget_bg_off else R.drawable.widget_bg_on)
                setImageViewResource(R.id.widget_icon,
                    if (state == PrivateDns.State.OFF) R.drawable.ic_shield_off else R.drawable.ic_shield)
                setOnClickPendingIntent(R.id.widget_root, tap)
            }
            manager.updateAppWidget(ids, views)
        }
    }
}
