package io.github.zcteo.lynkwake

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.view.accessibility.AccessibilityEvent

/**
 * 仅用于挂载 TYPE_ACCESSIBILITY_OVERLAY 的 1x1 保活悬浮窗，
 * 不读取屏幕内容，不处理无障碍事件。
 */
class KeepAliveA11yService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        if (Prefs.monitoring(this)) {
            KeepAliveOverlay.attachAccessibility(this)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // 不处理任何无障碍事件
    }

    override fun onInterrupt() {
    }

    override fun onUnbind(intent: Intent?): Boolean {
        cleanup()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }

    private fun cleanup() {
        if (instance === this) {
            instance = null
        }
        KeepAliveOverlay.detachAccessibility()
        // 无障碍断开后，如果后台检测仍在运行且授予了普通悬浮窗权限，回退到应用悬浮窗
        val appContext = applicationContext
        if (Prefs.monitoring(appContext) &&
            !KeepAliveOverlay.isAttached() &&
            KeepAliveOverlay.canDraw(appContext)
        ) {
            KeepAliveOverlay.attachApplication(appContext)
        }
    }

    companion object {
        @Volatile
        var instance: KeepAliveA11yService? = null
            private set
    }
}
