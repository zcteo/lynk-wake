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
        trigger: WakeState.WakeTrigger,
        diagnostics: String = "",
        onResult: ((Boolean, String) -> Unit)? = null
    ) {
        val appContext = context.applicationContext
        val screenOn = appContext.getSystemService(PowerManager::class.java)?.isInteractive == true
        val environment = environmentText(appContext, diagnostics, screenOn)
        val intent = Intent(ACTION_WAKE).setPackage(PACKAGE_LYNK)
        var startError: String? = null
        try {
            appContext.startForegroundService(intent)
        } catch (e: Exception) {
            startError = exceptionText(appContext, "startForegroundService", e)
            try {
                appContext.startService(intent)
            } catch (fallback: Exception) {
                val reason = listOfNotNull(
                    startError,
                    exceptionText(appContext, "startService", fallback)
                ).joinToString("；")
                finishResult(
                    appContext,
                    trigger,
                    success = false,
                    detail = appendEnvironment(reason, environment),
                    screenOn = screenOn,
                    onResult = onResult
                )
                return
            }
        }
        probeService(appContext, intent, trigger, startError, environment, screenOn, onResult)
    }

    private fun finishResult(
        context: Context,
        trigger: WakeState.WakeTrigger,
        success: Boolean,
        detail: String,
        screenOn: Boolean,
        onResult: ((Boolean, String) -> Unit)?
    ) {
        val message = context.getString(if (success) R.string.wake_success else R.string.wake_failure)
        val now = System.currentTimeMillis()
        WakeState.lastWakeAt = now
        WakeState.lastWakeSuccess = success
        WakeState.addWakeLog(
            context,
            now,
            WakeState.WakeKind.WAKE,
            trigger,
            success,
            detail,
            screenOn
        )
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
        trigger: WakeState.WakeTrigger,
        startError: String?,
        environment: String,
        screenOn: Boolean,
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
                finishResult(context, trigger, true, "", screenOn, onResult)
            } else {
                val reason = listOfNotNull(startError, probeError)
                    .joinToString("；")
                    .ifBlank { context.getString(R.string.wake_unknown_error) }
                finishResult(
                    context,
                    trigger,
                    success = false,
                    detail = appendEnvironment(reason, environment),
                    screenOn = screenOn,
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
                finish(false, context.getString(R.string.wake_binding_died))
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                finish(false, context.getString(R.string.wake_service_disconnected))
            }
        }

        val bound = try {
            context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
        } catch (e: Exception) {
            finish(false, exceptionText(context, "bindService", e))
            return
        }
        if (!bound) {
            finish(false, context.getString(R.string.wake_bind_rejected))
            return
        }
        handler.postDelayed({ finish(false, context.getString(R.string.wake_probe_timeout)) }, CONFIRM_TIMEOUT_MS)
    }

    private fun environmentText(context: Context, diagnostics: String, screenOn: Boolean): String {
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        val screen = context.getString(if (screenOn) R.string.screen_on else R.string.screen_off)
        val keyguardState = when (keyguard?.isKeyguardLocked) {
            true -> context.getString(R.string.screen_locked)
            false -> context.getString(R.string.screen_unlocked)
            null -> context.getString(R.string.screen_lock_unknown)
        }
        val overlayPermission = if (Settings.canDrawOverlays(context)) context.getString(R.string.permission_granted) else context.getString(R.string.permission_denied)
        return listOf(
            diagnostics,
            context.getString(R.string.wake_screen_diagnostic, screen, keyguardState),
            context.getString(R.string.wake_overlay_diagnostic, KeepAliveOverlay.describe(context), overlayPermission)
        ).filter { it.isNotBlank() }.joinToString("；")
    }

    private fun appendEnvironment(reason: String, environment: String): String =
        listOf(reason, environment).filter { it.isNotBlank() }.joinToString("；")

    private fun exceptionText(context: Context, label: String, e: Exception): String {
        val raw = e.message
            ?.replace('\n', ' ')
            ?.replace('\r', ' ')
            ?.trim()
            .orEmpty()
        val message = if (raw.length > 140) raw.take(140) + "…" else raw
        val type = e.javaClass.simpleName
        return if (message.isBlank()) {
            context.getString(R.string.wake_exception_type, label, type)
        } else {
            context.getString(R.string.wake_exception_message, label, type, message)
        }
    }
}
