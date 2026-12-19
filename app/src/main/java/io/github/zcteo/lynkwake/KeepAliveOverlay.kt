package io.github.zcteo.lynkwake

import android.content.Context
import android.graphics.PixelFormat
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager

/**
 * 1x1 透明悬浮窗保活：需要用户授予「显示在其他应用上层」权限。
 * 仅在后台检测运行期间挂载，服务销毁时移除；不拦截触摸/焦点，不显示可见界面。
 */
object KeepAliveOverlay {
    private var view: View? = null

    fun isAttached(): Boolean = view != null

    fun canDraw(context: Context): Boolean = Settings.canDrawOverlays(context)

    fun attach(context: Context) {
        if (view != null) return
        if (!canDraw(context)) return
        val appContext = context.applicationContext
        val manager = appContext.getSystemService(WindowManager::class.java) ?: return
        val params = WindowManager.LayoutParams(
            1,
            1,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.START or Gravity.TOP
            alpha = 0f
            packageName = appContext.packageName
        }
        val overlayView = View(appContext)
        try {
            manager.addView(overlayView, params)
            view = overlayView
        } catch (_: Exception) {
            // 权限被拒、窗口令牌异常等情况下忽略，不影响后台检测
        }
    }

    fun detach(context: Context) {
        val overlayView = view ?: return
        view = null
        try {
            context.applicationContext
                .getSystemService(WindowManager::class.java)
                ?.removeView(overlayView)
        } catch (_: Exception) {
        }
    }
}
