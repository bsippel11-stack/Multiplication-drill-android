package com.bsippel.privatedns

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/** Optional Quick Settings tile: tap switches Private DNS (after setup) or opens its settings. */
class DnsTileService : TileService() {

    override fun onStartListening() {
        val tile = qsTile ?: return
        val state = PrivateDns.state(this)
        tile.state = when (state) {
            PrivateDns.State.ON -> Tile.STATE_ACTIVE
            PrivateDns.State.OFF -> Tile.STATE_INACTIVE
            PrivateDns.State.UNKNOWN -> Tile.STATE_INACTIVE
        }
        tile.icon = Icon.createWithResource(this,
            if (state == PrivateDns.State.OFF) R.drawable.ic_shield_off else R.drawable.ic_shield)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) tile.subtitle = PrivateDns.statusLabel(this)
        tile.updateTile()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        if (PrivateDns.toggle(this)) {
            onStartListening()
            return
        }
        val intent = Intent(this, OpenSettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }
}
