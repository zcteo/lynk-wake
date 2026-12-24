package io.github.zcteo.lynkwake

import android.annotation.SuppressLint
import android.app.Activity
import android.appwidget.AppWidgetHost
import android.appwidget.AppWidgetHostView
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.RemoteViews
import android.widget.TextView
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 读取并展示领克官方桌面中型卡片（只读，不点击、不修改卡片）。
 *
 * 状态判定依据与 pocket-car-control 一致：
 * - 优先用官方锁图标的 96x96 归一化像素与领克 App 内置图标比对；
 * - 其次用按钮/图标的 contentDescription 文本（「车门已解锁」等）；
 * - 两者冲突或都无法识别时返回 UNKNOWN，不做猜测。
 *
 * 通过 AppWidgetHost 托管已授权的领克卡片：既供后台 Service 读取锁态，
 * 也把同一个卡片视图交给界面只读展示。
 */
@SuppressLint("StaticFieldLeak")
object LynkCardMonitor {
    const val PACKAGE_LYNKCO = "com.lynkco.customer"
    const val PROVIDER_LYNKCO = "com.lynkco.vehicle.widget.ListWidgetProvider"
    const val HOST_ID = 0x4c57

    private const val TAG = "LynkCard"
    private val PROVIDER = ComponentName(PACKAGE_LYNKCO, PROVIDER_LYNKCO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<(LockState) -> Unit>()
    private val lock = Any()

    private var host: AppWidgetHost? = null
    private var hostedView: AppWidgetHostView? = null
    private var hostedWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    private var appContext: Context? = null
    private var lockIcons: List<LockIcon>? = null
    private var uiAttached = false

    enum class LockState { UNKNOWN, LOCKED, UNLOCKED }

    data class BindRequest(val widgetId: Int, val needsSystemConfirm: Boolean)

    @Volatile
    var currentState: LockState = LockState.UNKNOWN
        private set

    fun providerInfo(context: Context): AppWidgetProviderInfo? {
        val manager = AppWidgetManager.getInstance(context)
        return try {
            manager.getInstalledProvidersForPackage(PACKAGE_LYNKCO, Process.myUserHandle())
                .firstOrNull { it.provider == PROVIDER }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 分配并绑定领克卡片。返回 null 表示未找到领克官方卡片。
     * needsSystemConfirm = true 时已启动系统授权页，需要在 onActivityResult 里调用 [completeBind]。
     */
    fun requestBind(activity: Activity, requestCode: Int): BindRequest? {
        val info = providerInfo(activity) ?: return null
        val host = AppWidgetHost(activity.applicationContext, HOST_ID)
        val id = host.allocateAppWidgetId()
        val options = widgetOptions(activity)
        val manager = AppWidgetManager.getInstance(activity)
        val allowed = try {
            manager.bindAppWidgetIdIfAllowed(id, info.provider, options)
        } catch (_: Exception) {
            false
        }
        if (allowed) {
            return BindRequest(id, false)
        }
        val intent = Intent(AppWidgetManager.ACTION_APPWIDGET_BIND)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider)
            .putExtra(AppWidgetManager.EXTRA_APPWIDGET_OPTIONS, options)
        return try {
            activity.startActivityForResult(intent, requestCode)
            BindRequest(id, true)
        } catch (_: Exception) {
            deleteWidget(activity, id)
            null
        }
    }

    /** 系统绑定授权返回后调用；成功时记录 appWidgetId。 */
    fun completeBind(context: Context, widgetId: Int, resultCode: Int): Boolean {
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return false
        val manager = AppWidgetManager.getInstance(context)
        val info = try {
            manager.getAppWidgetInfo(widgetId)
        } catch (_: Exception) {
            null
        }
        val ok = resultCode == Activity.RESULT_OK && info != null && info.provider == PROVIDER
        if (ok) {
            acceptBound(context, widgetId)
            return true
        }
        deleteWidget(context, widgetId)
        return false
    }

    /** 记录新绑定的卡片，并清理被替换的旧卡片。 */
    fun acceptBound(context: Context, widgetId: Int) {
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return
        val old = Prefs.widgetId(context)
        // 系统授权回调和界面完成绑定可能先后确认同一个 ID，不重复销毁已创建的视图。
        if (old == widgetId) return
        if (old != AppWidgetManager.INVALID_APPWIDGET_ID) {
            deleteWidget(context, old)
        }
        Prefs.setWidgetId(context, widgetId)
        releaseHost()
    }

    fun remove(context: Context) {
        val id = Prefs.widgetId(context)
        if (id != AppWidgetManager.INVALID_APPWIDGET_ID) {
            deleteWidget(context, id)
        }
        Prefs.setWidgetId(context, AppWidgetManager.INVALID_APPWIDGET_ID)
        releaseHost()
        dispatchState(LockState.UNKNOWN)
    }

    /** 后台 Service 订阅锁态；自动确保卡片已开始监听。 */
    fun subscribe(context: Context, listener: (LockState) -> Unit) {
        if (!listeners.contains(listener)) listeners.add(listener)
        ensureHost(context)
        listener(currentState)
    }

    fun unsubscribe(listener: (LockState) -> Unit) {
        listeners.remove(listener)
        if (listeners.isEmpty() && !uiAttached) releaseHost()
    }

    /** 界面获取只读卡片视图；同一实例可跨页面重新挂载。 */
    fun hostView(context: Context): AppWidgetHostView? {
        uiAttached = true
        ensureHost(context)
        return hostedView
    }

    /** 界面不再展示卡片（切换页面或销毁）时调用，避免视图持有旧界面。 */
    fun detachUi() {
        uiAttached = false
        if (listeners.isEmpty()) releaseHost()
    }

    /** 确保已绑定卡片开始监听；重复调用无副作用。 */
    fun ensureHost(context: Context) {
        val app = context.applicationContext
        val id = Prefs.widgetId(app)
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID) {
            releaseHost()
            return
        }
        synchronized(lock) {
            if (host != null && hostedWidgetId == id) return
        }
        val info = try {
            AppWidgetManager.getInstance(app).getAppWidgetInfo(id)
        } catch (_: Exception) {
            null
        }
        if (info == null || info.provider != PROVIDER) {
            releaseHost()
            return
        }
        val appHost = object : AppWidgetHost(app, HOST_ID) {
            override fun onCreateView(
                context: Context,
                appWidgetId: Int,
                appWidgetInfo: AppWidgetProviderInfo?
            ): AppWidgetHostView = HostedView(context)

            override fun onAppWidgetRemoved(removedId: Int) {
                if (removedId != Prefs.widgetId(app)) return
                Prefs.setWidgetId(app, AppWidgetManager.INVALID_APPWIDGET_ID)
                releaseHost()
                dispatchState(LockState.UNKNOWN)
            }
        }
        synchronized(lock) {
            if (host != null) return
            host = appHost
            hostedWidgetId = id
            appContext = app
            lockIcons = null
        }
        try {
            val created = appHost.createView(app, id, info)
            if (created == null) {
                releaseHost()
                return
            }
            synchronized(lock) { hostedView = created }
            // 先 createView 再 startListening，系统才会把当前缓存的 RemoteViews 推给新视图。
            appHost.startListening()
        } catch (_: Exception) {
            releaseHost()
            return
        }
    }

    /** 释放卡片监听；下一次 ensureHost 会重新创建。 */
    fun releaseHost() {
        val oldHost: AppWidgetHost?
        synchronized(lock) {
            oldHost = host
            host = null
            hostedView = null
            hostedWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
            appContext = null
            lockIcons = null
        }
        currentState = LockState.UNKNOWN
        try {
            oldHost?.stopListening()
        } catch (_: Exception) {
        }
    }

    private fun deleteWidget(context: Context, widgetId: Int) {
        try {
            AppWidgetHost(context.applicationContext, HOST_ID).deleteAppWidgetId(widgetId)
        } catch (_: Exception) {
        }
    }

    private fun widgetOptions(context: Context): Bundle {
        val width = context.resources.configuration.screenWidthDp.coerceAtLeast(1) - 40
        val height = (context.resources.getDimension(R.dimen.card_preview_height) /
            context.resources.displayMetrics.density + 0.5f).toInt()
        return Bundle().apply {
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, width.coerceAtLeast(1))
            putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, width.coerceAtLeast(1))
            putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, height)
            putInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, height)
            putInt(
                AppWidgetManager.OPTION_APPWIDGET_HOST_CATEGORY,
                AppWidgetProviderInfo.WIDGET_CATEGORY_HOME_SCREEN
            )
        }
    }

    private class HostedView(context: Context) : AppWidgetHostView(context) {
        override fun updateAppWidget(remoteViews: RemoteViews?) {
            super.updateAppWidget(remoteViews)
            mainHandler.post { parseCurrent() }
        }

        // 只读展示：不把触摸事件交给官方卡片的按钮。
        override fun dispatchTouchEvent(ev: MotionEvent): Boolean = false
    }

    private fun parseCurrent() {
        val view = synchronized(lock) { hostedView } ?: return
        val context = synchronized(lock) { appContext } ?: view.context.applicationContext
        val state = try {
            parseLockState(view, context)
        } catch (_: Exception) {
            LockState.UNKNOWN
        }
        dispatchState(state)
    }

    private fun dispatchState(state: LockState) {
        val changed = currentState != state
        currentState = state
        if (changed) Log.i(TAG, "card lock state -> $state")
        for (listener in listeners) {
            try {
                listener(state)
            } catch (_: Exception) {
            }
        }
    }

    private fun parseLockState(root: View, context: Context): LockState {
        if (isVisibleNamed(root, "verify")) return LockState.UNKNOWN
        val refs = synchronized(lock) { lockIcons } ?: loadLockIcons(context).also {
            synchronized(lock) { lockIcons = it }
        }
        var found: LockState? = null
        var recognized = 0
        var conflict = false
        for (slot in SLOTS) {
            val container = findNamed(root, slot.container) ?: continue
            if (!isVisible(container, root)) continue
            if (slotLoading(container, slot.loading)) continue
            val iconState = lockIconState(container, refs)
            val textState = descriptionTexts(container).firstNotNullOfOrNull { explicitLocked(it) }
                ?.let { if (it) LockState.LOCKED else LockState.UNLOCKED }
            if (iconState == LockState.UNKNOWN && textState == null) continue
            if (iconState != LockState.UNKNOWN && textState != null && iconState != textState) {
                conflict = true
                continue
            }
            val state = if (iconState != LockState.UNKNOWN) iconState else textState!!
            recognized++
            if (found != null && found != state) conflict = true
            found = state
        }
        // 必须有且只有一个可识别的车锁槽位；未配置模板会在多个槽位重复显示锁图标。
        return if (conflict || recognized != 1 || found == null) LockState.UNKNOWN else found
    }

    private fun lockIconState(container: View, refs: List<LockIcon>): LockState {
        if (refs.isEmpty()) return LockState.UNKNOWN
        val views = mutableListOf<View>()
        allViews(container, views)
        val matched = LinkedHashSet<LockState>()
        for (view in views) {
            if (view !is ImageView || !isVisible(view, container)) continue
            val pixels = iconPixels(view) ?: continue
            val state = matchLock(pixels, refs)
            if (state != LockState.UNKNOWN) matched.add(state)
        }
        return if (matched.size == 1) matched.first() else LockState.UNKNOWN
    }

    private fun slotLoading(container: View, loadingName: String): Boolean {
        if (loadingName.isEmpty()) return false
        val views = mutableListOf<View>()
        allViews(container, views)
        return views.any { resourceName(it, container.context) == loadingName && it.visibility == View.VISIBLE }
    }

    private fun descriptionTexts(container: View): List<String> {
        val views = mutableListOf<View>()
        allViews(container, views)
        val out = ArrayList<String>()
        for (view in views) {
            if (!isVisible(view, container)) continue
            view.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(out::add)
            if (view is TextView) {
                view.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let(out::add)
            }
        }
        return out
    }

    private fun isVisibleNamed(root: View, name: String): Boolean {
        val target = findNamed(root, name) ?: return false
        return isVisible(target, root)
    }

    private fun findNamed(root: View, name: String): View? {
        if (resourceName(root, root.context) == name) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findNamed(root.getChildAt(i), name)
                if (found != null) return found
            }
        }
        return null
    }

    private fun allViews(view: View, out: MutableList<View>) {
        out.add(view)
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) allViews(view.getChildAt(i), out)
        }
    }

    private fun isVisible(view: View, root: View): Boolean {
        var current: View? = view
        while (current != null) {
            if (current.visibility != View.VISIBLE) return false
            if (current === root) return true
            current = current.parent as? View
        }
        return true
    }

    private fun resourceName(view: View, context: Context): String {
        val id = view.id
        if (id == View.NO_ID) return ""
        return try {
            view.resources.getResourceEntryName(id)
        } catch (_: Exception) {
            try {
                context.packageManager.getResourcesForApplication(PACKAGE_LYNKCO)
                    .getResourceEntryName(id)
            } catch (_: Exception) {
                ""
            }
        }
    }

    private data class Slot(val container: String, val loading: String)

    private val SLOTS = listOf(
        Slot("fr_unlock", "pb_unlock"),
        Slot("fr_window", "pb_window"),
        Slot("fr_kjck", "pb_kjck"),
        Slot("fr_ccqk", "pb_ccqk_on")
    )

    private data class LockIcon(val pixels: IntArray, val state: LockState)

    private const val SIDE = 96

    private val LOCK_ICONS = listOf(
        Triple(
            "LOCKED", "mipmap",
            listOf("ic_ck_js_off", "ic_ck_js_off2", "ic_ck_js_offs", "ic_ck_js_off3", "ic_kjck_js_off")
        ),
        Triple(
            "UNLOCKED", "mipmap",
            listOf("ic_ck_js_on", "ic_ck_js_on2", "ic_ck_js_ons", "ic_ck_js_on3", "ic_kjck_js_on")
        ),
        Triple("LOCKED", "drawable", listOf("icon_usp_car_control_lock_close")),
        Triple("UNLOCKED", "drawable", listOf("icon_usp_car_control_lock_open"))
    )

    @SuppressLint("DiscouragedApi")
    private fun loadLockIcons(context: Context): List<LockIcon> {
        val resources = try {
            context.packageManager.getResourcesForApplication(PACKAGE_LYNKCO)
        } catch (_: Exception) {
            return emptyList()
        }
        val result = ArrayList<LockIcon>()
        val unscaled = BitmapFactory.Options().apply { inScaled = false }
        for ((stateName, type, names) in LOCK_ICONS) {
            val state = if (stateName == "LOCKED") LockState.LOCKED else LockState.UNLOCKED
            for (name in names) {
                val id = try {
                    resources.getIdentifier(name, type, PACKAGE_LYNKCO)
                } catch (_: Exception) {
                    0
                }
                if (id == 0) continue
                for (options in listOf(unscaled, null)) {
                    try {
                        val bitmap = BitmapFactory.decodeResource(resources, id, options) ?: continue
                        val pixels = normalizedPixels(bitmap)
                        if (pixels != null) result.add(LockIcon(pixels, state))
                        bitmap.recycle()
                    } catch (_: Exception) {
                    }
                }
            }
        }
        return result
    }

    private fun iconPixels(image: ImageView): IntArray? {
        val bitmap = currentBitmap(image.drawable) ?: return null
        return normalizedPixels(bitmap)
    }

    private fun currentBitmap(drawable: Drawable?): Bitmap? {
        var current = drawable
        while (current != null) {
            if (current is BitmapDrawable) return current.bitmap
            val next = try {
                current.current
            } catch (_: Exception) {
                null
            }
            if (next === current) return null
            current = next
        }
        return null
    }

    private fun normalizedPixels(bitmap: Bitmap): IntArray? {
        if (bitmap.isRecycled || !bitmap.hasAlpha()) return null
        if (bitmap.config == Bitmap.Config.HARDWARE) return null
        val scaled = try {
            Bitmap.createScaledBitmap(bitmap, SIDE, SIDE, true)
        } catch (_: Exception) {
            return null
        }
        return try {
            val pixels = IntArray(SIDE * SIDE)
            scaled.getPixels(pixels, 0, SIDE, 0, 0, SIDE, SIDE)
            pixels
        } catch (_: Exception) {
            null
        } finally {
            if (scaled !== bitmap) scaled.recycle()
        }
    }

    private fun matchLock(pixels: IntArray, refs: List<LockIcon>): LockState {
        var matched: LockState? = null
        for (ref in refs) {
            if (!pixels.contentEquals(ref.pixels)) continue
            if (matched != null && matched != ref.state) return LockState.UNKNOWN
            matched = ref.state
        }
        return matched ?: LockState.UNKNOWN
    }

    private fun explicitLocked(text: String): Boolean? {
        val value = text.trim()
        if (value.isEmpty()) return null
        if (value.contains("未锁") || value.contains("未上锁") || value.contains("已解锁")) return false
        if (value.contains("已上锁") || value.contains("已闭锁") || value.contains("已锁")) return true
        return null
    }
}
