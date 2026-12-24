package io.github.zcteo.lynkwake

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.PixelFormat
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager

/**
 * 1x1 透明悬浮窗保活：
 * - 无障碍服务已连接时，优先用 TYPE_ACCESSIBILITY_OVERLAY（不触发“正在其他应用的上层显示内容”系统提示）；
 * - 无障碍未开启时，回退到 TYPE_APPLICATION_OVERLAY（需用户授予「显示在其他应用上层」权限）。
 * 仅在后台检测运行期间挂载，不拦截触摸/焦点，不显示可见界面。
 */
object KeepAliveOverlay {
    private var view: View? = null
    private var owner: Context? = null
    private var windowType: Int = 0

    fun isAttached(): Boolean = view != null

    @Synchronized
    fun describe(context: Context): String = context.getString(when (windowType) {
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY -> R.string.overlay_accessibility
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY -> R.string.overlay_application
        else -> R.string.overlay_none
    })

    fun canDraw(context: Context): Boolean = Settings.canDrawOverlays(context)

    @Synchronized
    fun attachApplication(context: Context): Boolean {
        val appContext = context.applicationContext
        if (!canDraw(appContext)) return false
        return attach(appContext, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
    }

    @Synchronized
    fun attachAccessibility(service: AccessibilityService): Boolean =
        attach(service, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)

    @Synchronized
    fun sync(context: Context) {
        val service = KeepAliveA11yService.instance
        if (service != null) {
            attachAccessibility(service)
        } else if (canDraw(context)) {
            attachApplication(context)
        }
    }

    @Synchronized
    fun detachAccessibility() {
        if (windowType == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY) {
            detach()
        }
    }

    @Synchronized
    fun detach() {
        val overlayView = view ?: return
        val manager = owner?.getSystemService(WindowManager::class.java)
        view = null
        owner = null
        windowType = 0
        try {
            manager?.removeView(overlayView)
        } catch (_: Exception) {
        }
    }

    @Synchronized
    private fun attach(context: Context, type: Int): Boolean {
        if (view != null) {
            if (windowType == type) return true
            detach()
        }
        val manager = context.getSystemService(WindowManager::class.java) ?: return false
        val params = WindowManager.LayoutParams(
            1,
            1,
            type,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.START or Gravity.TOP
            alpha = 0f
            packageName = context.packageName
        }
        val overlayView = View(context)
        return try {
            manager.addView(overlayView, params)
            view = overlayView
            owner = context
            windowType = type
            true
        } catch (_: Exception) {
            // 权限被拒、窗口令牌异常等情况下忽略，不影响后台检测
            false
        }
    }
}
