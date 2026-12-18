package com.example.myvpn

import android.content.Intent
import android.net.VpnService
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.ContextCompat
import java.io.File

class VpnTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        updateTile()
    }

    override fun onClick() {
        super.onClick()
        if (VpnState.connected) {
            val stop = Intent(this, MyVpnService::class.java).apply { action = MyVpnService.ACTION_STOP }
            startService(stop)
            XrayManager.stop()
        } else {
            val ready = VpnService.prepare(this) == null && File(filesDir, "xray_config.json").exists()
            if (ready) {
                val start = Intent(this, MyVpnService::class.java).apply { action = MyVpnService.ACTION_START }
                ContextCompat.startForegroundService(this, start)
            } else {
                val open = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                @Suppress("DEPRECATION")
                startActivityAndCollapse(open)
            }
        }
        updateTile()
    }

    private fun updateTile() {
        val tile = qsTile ?: return
        tile.state = if (VpnState.connected) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "MyVPN"
        tile.updateTile()
    }
}
