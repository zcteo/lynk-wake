package io.github.zcteo.lynkwake

import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings

object WakeLauncher {
    const val ACTION_WAKE = "com.geely.geometry.miuiservice.action"
    const val PACKAGE_LYNK = "com.lynkco.customer"
    private const val CONFIRM_TIMEOUT_MS = 5_000L

    /**
     * 一次独立的唤醒调用：只发起一次 startForegroundService + bindService 探测。
     * 成功只记成功；失败记录原因和当时的屏幕/锁屏、后台服务状态、悬浮窗类型等上下文。
     */
    fun wake(
        context: Context,
        source: String,
        diagnostics: String = "",
        onResult: ((Boolean, String) -> Unit)? = null
    ) {
        val appContext = context.applicationContext
        val environment = environmentText(appContext, diagnostics)
        val intent = Intent(ACTION_WAKE).setPackage(PACKAGE_LYNK)
        var startError: String? = null
        try {
            appContext.startForegroundService(intent)
        } catch (e: Exception) {
            startError = exceptionText("startForegroundService", e)
            try {
                appContext.startService(intent)
            } catch (fallback: Exception) {
                val reason = listOfNotNull(
                    startError,
                    exceptionText("startService", fallback)
                ).joinToString("；")
                finishResult(
                    appContext,
                    source,
                    success = false,
                    detail = appendEnvironment(reason, environment),
                    onResult = onResult
                )
                return
            }
        }
        probeService(appContext, intent, source, startError, environment, onResult)
    }

    private fun finishResult(
        context: Context,
        source: String,
        success: Boolean,
        detail: String,
        onResult: ((Boolean, String) -> Unit)?
    ) {
        val message = if (success) "唤醒成功" else "唤醒失败"
        val now = System.currentTimeMillis()
        val result = "$source：${if (success) "成功" else "失败"}"
        WakeState.lastWakeAt = now
        WakeState.lastWakeSuccess = success
        WakeState.lastWakeResult = result
        WakeState.addWakeLog(context, now, source, success, result, detail)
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
        startError: String?,
        environment: String,
        onResult: ((Boolean, String) -> Unit)?
    ) {
        val handler = Handler(Looper.getMainLooper())
        var finished = false
        lateinit var connection: ServiceConnection

        fun finish(success: Boolean, probeError: String) {
            if (finished) return
            finished = true
            handler.removeCallbacksAndMessages(null)
            try {
                context.unbindService(connection)
            } catch (_: Exception) {
            }
            if (success) {
                finishResult(context, source, true, "", onResult)
            } else {
                val reason = listOfNotNull(startError, probeError)
                    .joinToString("；")
                    .ifBlank { "未知原因" }
                finishResult(
                    context,
                    source,
                    success = false,
                    detail = appendEnvironment(reason, environment),
                    onResult = onResult
                )
            }
        }

        connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                finish(true, "")
            }

            override fun onNullBinding(name: ComponentName?) {
                finish(true, "")
            }

            override fun onBindingDied(name: ComponentName?) {
                finish(false, "绑定中断（onBindingDied）")
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                finish(false, "服务断开（onServiceDisconnected）")
            }
        }

        val bound = try {
            context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
        } catch (e: Exception) {
            finish(false, exceptionText("bindService", e))
            return
        }
        if (!bound) {
            finish(false, "bindService 返回 false")
            return
        }
        handler.postDelayed({ finish(false, "5 秒内未连接到领克服务") }, CONFIRM_TIMEOUT_MS)
    }

    private fun environmentText(context: Context, diagnostics: String): String {
        val power = context.getSystemService(PowerManager::class.java)
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        val screen = if (power?.isInteractive == true) "亮屏" else "息屏"
        val keyguardState = when (keyguard?.isKeyguardLocked) {
            true -> "已锁屏"
            false -> "未锁屏"
            null -> "锁屏未知"
        }
        val overlayPermission = if (Settings.canDrawOverlays(context)) "已授权" else "未授权"
        return listOf(
            diagnostics,
            "尝试时屏幕：$screen/$keyguardState",
            "尝试时悬浮窗：${KeepAliveOverlay.describe()}（普通悬浮窗权限：$overlayPermission）"
        ).filter { it.isNotBlank() }.joinToString("；")
    }

    private fun appendEnvironment(reason: String, environment: String): String =
        listOf(reason, environment).filter { it.isNotBlank() }.joinToString("；")

    private fun exceptionText(label: String, e: Exception): String {
        val raw = e.message
            ?.replace('\n', ' ')
            ?.replace('\r', ' ')
            ?.trim()
            .orEmpty()
        val message = if (raw.length > 140) raw.take(140) + "…" else raw
        val type = e.javaClass.simpleName
        return if (message.isBlank()) {
            "$label 抛出 $type"
        } else {
            "$label 抛出 $type: $message"
        }
    }
}
