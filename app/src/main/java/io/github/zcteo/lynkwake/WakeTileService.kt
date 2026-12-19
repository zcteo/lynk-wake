package io.github.zcteo.lynkwake

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

class WakeTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        updateTile()
    }

    override fun onClick() {
        super.onClick()
        if (WakeState.running) {
            Prefs.setMonitoring(this, false)
            KeepAliveOverlay.detach(this)
            stopService(Intent(this, WakeService::class.java))
            WakeState.running = false
            WakeState.scanning = false
            WakeState.status = "已停止"
        } else {
            if (!hasBlePermissions() ||
                (Prefs.name(this).isEmpty() && Prefs.address(this).isEmpty())
            ) {
                openApp()
                return
            }
            Prefs.setMonitoring(this, true)
            try {
                startService(Intent(this, WakeService::class.java))
                WakeState.status = "正在启动"
            } catch (e: Exception) {
                Prefs.setMonitoring(this, false)
            }
        }
        updateTile()
    }

    private fun hasBlePermissions(): Boolean =
        checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pending = PendingIntent.getActivity(
                    this,
                    0,
                    intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                startActivityAndCollapse(pending)
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
        } catch (_: Exception) {
            try {
                startActivity(intent)
            } catch (_: Exception) {
            }
        }
    }

    private fun updateTile() {
        val tile = qsTile ?: return
        tile.state = if (WakeState.running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.updateTile()
    }
}
