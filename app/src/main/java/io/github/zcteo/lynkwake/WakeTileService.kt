package io.github.zcteo.lynkwake

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import java.util.UUID

class WakeTileService : TileService() {

    override fun onTileAdded() {
        super.onTileAdded()
        Prefs.setTileAdded(this, true)
    }

    override fun onTileRemoved() {
        super.onTileRemoved()
        Prefs.setTileAdded(this, false)
    }

    override fun onStartListening() {
        super.onStartListening()
        Prefs.setTileAdded(this, true)
        updateTile()
    }

    override fun onClick() {
        super.onClick()
        if (WakeState.running) {
            Prefs.setMonitoring(this, false)
            KeepAliveOverlay.detach()
            stopService(Intent(this, WakeService::class.java))
            WakeState.running = false
            WakeState.scanning = false
            WakeState.pausedByUnlock = false
            WakeState.lockState = LynkCardMonitor.LockState.UNKNOWN
            WakeState.status = "已停止"
        } else {
            // 用户点击时打开页面，由前台 Activity 启动检测，兼容普通 Service 的后台启动限制。
            openApp()
            return
        }
        updateTile()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java).apply {
            action = MainActivity.ACTION_START_MONITORING
            putExtra(MainActivity.EXTRA_START_REQUEST_ID, UUID.randomUUID().toString())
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
