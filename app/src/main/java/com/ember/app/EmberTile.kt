package com.ember.app

import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * The switch in Quick Settings: one tap and this phone is findable, with nothing open.
 *
 * It is deliberately a switch and not a shortcut — the point is to receive a tap while you are somewhere else.
 * Tapping it again stops listening. How long a tap lasts is a setting: ten minutes, until it is turned off, or
 * one transfer.
 *
 * Long-pressing a tile belongs to the system, which shows the panel with a gear beside it; the gear opens Ember
 * (the activity declares `QS_TILE_PREFERENCES`), which is the closest the platform lets an app get to a
 * long-press of its own tile.
 */
class EmberTile : TileService() {

    override fun onStartListening() {
        paint()
        // A window can run out while the panel is open: bring the listener back into line with it.
        if (Arm.armed(this)) ListenService.begin(this) else ListenService.end(this)
    }

    override fun onClick() {
        val on = Arm.toggle(this)
        if (on) ListenService.begin(this) else ListenService.end(this)
        paint()
    }

    override fun onTileRemoved() {
        Arm.off(this)
        ListenService.end(this)
    }

    private fun paint() {
        val tile = qsTile ?: return
        val on = Arm.armed(this)
        tile.state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.icon = Icon.createWithResource(this, R.drawable.ic_tile)
        tile.label = "ember"
        if (Build.VERSION.SDK_INT >= 29) {
            tile.subtitle = if (on) "listening · " + Arm.label(this) else "not listening"
        }
        tile.updateTile()
    }
}
