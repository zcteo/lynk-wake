package io.github.zcteo.lynkwake

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        // 只有上次退出/被杀时记录为运行中，才在开机后自动恢复；无记录或已停止不启用
        if (!Prefs.monitoring(context)) return
        if (Prefs.name(context).isEmpty() && Prefs.address(context).isEmpty()) return
        if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN)
                != PackageManager.PERMISSION_GRANTED ||
            context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        KeyCompanionManager.ensureObserving(context)
        try {
            context.startService(Intent(context, WakeService::class.java))
        } catch (_: Exception) {
            // Android 8+ 后台执行限制可能拒绝从开机广播启动普通 Service，等用户打开应用再恢复
        }
    }
}
