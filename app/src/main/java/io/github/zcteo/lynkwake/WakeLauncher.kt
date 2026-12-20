package io.github.zcteo.lynkwake

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper

object WakeLauncher {
    const val ACTION_WAKE = "com.geely.geometry.miuiservice.action"
    const val PACKAGE_LYNK = "com.lynkco.customer"
    private const val CONFIRM_TIMEOUT_MS = 5_000L

    fun wake(
        context: Context,
        source: String,
        onResult: ((Boolean, String) -> Unit)? = null
    ) {
        val intent = Intent(ACTION_WAKE).setPackage(PACKAGE_LYNK)
        try {
            context.startForegroundService(intent)
        } catch (e: Exception) {
            try {
                context.startService(intent)
            } catch (fallback: Exception) {
                finishResult(context, source, false, onResult)
                return
            }
        }
        probeService(context, intent, source, onResult)
    }

    private fun finishResult(
        context: Context,
        source: String,
        success: Boolean,
        onResult: ((Boolean, String) -> Unit)?
    ) {
        val message = if (success) "唤醒成功" else "唤醒失败"
        val now = System.currentTimeMillis()
        val result = "$source：${if (success) "成功" else "失败"}"
        WakeState.lastWakeAt = now
        WakeState.lastWakeSuccess = success
        WakeState.lastWakeResult = result
        WakeState.addWakeLog(context, now, source, success, result)
        onResult?.invoke(success, message)
    }

    /**
     * Confirms the official service really got created by binding to it.
     * A successful bind callback means Android created the service process even if
     * the official app was cold-started; timeout usually means the ROM blocked the launch.
     */
    private fun probeService(
        context: Context,
        intent: Intent,
        source: String,
        onResult: ((Boolean, String) -> Unit)?
    ) {
        val handler = Handler(Looper.getMainLooper())
        var finished = false
        lateinit var connection: ServiceConnection

        fun finish(success: Boolean) {
            if (finished) return
            finished = true
            handler.removeCallbacksAndMessages(null)
            try {
                context.unbindService(connection)
            } catch (_: Exception) {
            }
            finishResult(context, source, success, onResult)
        }

        connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                finish(true)
            }

            override fun onNullBinding(name: ComponentName?) {
                finish(true)
            }

            override fun onBindingDied(name: ComponentName?) {
                finish(false)
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                finish(false)
            }
        }

        val bound = try {
            context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
        } catch (e: Exception) {
            false
        }
        if (!bound) {
            finish(false)
            return
        }
        handler.postDelayed({ finish(false) }, CONFIRM_TIMEOUT_MS)
    }
}
