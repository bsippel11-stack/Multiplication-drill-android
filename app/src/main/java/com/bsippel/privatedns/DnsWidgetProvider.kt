package com.bsippel.privatedns

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import android.widget.Toast

class DnsWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        render(context, manager, ids)
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_TOGGLE) {
            if (!PrivateDns.toggle(context)) {
                Toast.makeText(context, R.string.toast_need_permission, Toast.LENGTH_LONG).show()
            }
            return
        }
        super.onReceive(context, intent)
    }

    companion object {
        const val ACTION_TOGGLE = "com.bsippel.privatedns.TOGGLE"

        fun render(context: Context, manager: AppWidgetManager, ids: IntArray) {
            if (ids.isEmpty()) return
            val granted = PrivateDns.hasPermission(context)
            val on = PrivateDns.isOn(context)

            val views = RemoteViews(context.packageName, R.layout.widget_dns).apply {
                setTextViewText(R.id.widget_status,
                    if (granted) PrivateDns.statusLabel(context)
                    else context.getString(R.string.status_setup_needed))
                setInt(R.id.widget_root, "setBackgroundResource",
                    if (on) R.drawable.widget_bg_on else R.drawable.widget_bg_off)
                setImageViewResource(R.id.widget_icon,
                    if (on) R.drawable.ic_shield else R.drawable.ic_shield_off)
                setOnClickPendingIntent(R.id.widget_root, clickIntent(context, granted))
            }
            manager.updateAppWidget(ids, views)
        }

        private fun clickIntent(context: Context, granted: Boolean): PendingIntent {
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            return if (granted) {
                val intent = Intent(context, DnsWidgetProvider::class.java).setAction(ACTION_TOGGLE)
                PendingIntent.getBroadcast(context, 0, intent, flags)
            } else {
                // Without the permission, tapping opens the setup screen instead.
                PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), flags)
            }
        }
    }
}
