package io.github.zcteo.lynkwake

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityManager
import android.app.Dialog
import android.app.StatusBarManager
import android.appwidget.AppWidgetManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.ComponentName
import android.content.res.ColorStateList
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.accessibility.AccessibilityManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import io.github.zcteo.lynkwake.DashboardUi.DialogAction
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

class MainActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var ui: DashboardUi
    private lateinit var pageContent: LinearLayout
    private lateinit var addressView: TextView
    private lateinit var keySummaryView: TextView
    private lateinit var vehicleStatusView: TextView
    private lateinit var vehicleDetailView: TextView
    private lateinit var statusView: TextView
    private lateinit var signalLogView: TextView
    private lateinit var wakeLogView: TextView
    private lateinit var scanButton: TextView
    private var selectionScanEndsAt = 0L
    private lateinit var serviceSwitch: DashboardSwitch
    private lateinit var accessibilityButton: TextView
    private lateinit var overlayButton: TextView
    private lateinit var batteryButton: TextView
    private lateinit var autostartView: TextView
    private lateinit var recentsLockView: TextView
    private lateinit var tileView: TextView
    private lateinit var hideRecentsCheck: DashboardSwitch
    private lateinit var logList: LinearLayout
    private lateinit var hostDeviceView: TextView
    private lateinit var scanResultsContainer: LinearLayout
    private var scanResultsSignature: String? = null
    private var scanEmptyNotice = false
    private var shownCardView: View? = null
    private var pendingWidgetBindId: Int = AppWidgetManager.INVALID_APPWIDGET_ID
    private var displayedLogs: List<*>? = null
    private var currentPage = Page.HOME
    private val backCallback = if (Build.VERSION.SDK_INT >= 33) {
        OnBackInvokedCallback { showPage(Page.HOME) }
    } else null

    private enum class Page { HOME, KEY, VEHICLE, SIGNAL_LOGS, WAKE_LOGS, KEEP_ALIVE, HELP }
    private enum class BluetoothAction { START_MONITORING, DETECT_CONNECTED_CAR, SCAN_NEARBY, CHOOSE_HOST }
    private var pendingBluetoothAction: BluetoothAction? = null
    private var pendingBluetoothActionId: String? = null
    private var waitingForBluetoothSettings = false
    private var waitingForBluetoothEnable = false
    private var bluetoothPermissionCheckStarted = false
    private var requestingBluetoothPermissions = false
    private var bluetoothPermissionSettingsRequired = false
    private var bluetoothPermissionDialog: Dialog? = null

    private var updatingKeepAliveUi = false
    private var lastRestoreAt = 0L
    private var scanner: BluetoothLeScanner? = null
    private var scanCallback: ScanCallback? = null
    private var selectionScanning = false
    private val found = LinkedHashMap<String, ScanResult>()

    private val refreshRunnable = object : Runnable {
        override fun run() {
            refreshUi()
            ensureBluetoothPermissions()
            handler.postDelayed(this, 500L)
        }
    }

    private val selectionTimeout = Runnable {
        if (selectionScanning) {
            stopSelectionScan()
            scanEmptyNotice = groupedDevices().isEmpty()
            updateScanResultsView(force = true)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WakeState.load(this)
        ui = DashboardUi(this)
        val restoredActionId = savedInstanceState?.getString("bluetooth_action_id")
        if (restoredActionId != null && restoredActionId == Prefs.pendingBluetoothActionId(this)) {
            pendingBluetoothAction = savedInstanceState.getString("bluetooth_action")?.let { value ->
                BluetoothAction.entries.firstOrNull { it.name == value }
            }
            pendingBluetoothActionId = restoredActionId
        }
        waitingForBluetoothSettings = savedInstanceState?.getBoolean("bluetooth_settings") == true
        waitingForBluetoothEnable = savedInstanceState?.getBoolean("bluetooth_enable") == true
        bluetoothPermissionCheckStarted = savedInstanceState?.getBoolean("bluetooth_permission_checked") == true
        bluetoothPermissionSettingsRequired = savedInstanceState?.getBoolean("bluetooth_permission_settings") == true
        pendingWidgetBindId = savedInstanceState?.getInt(
            "pending_widget_bind_id", AppWidgetManager.INVALID_APPWIDGET_ID
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID
        window.setDecorFitsSystemWindows(false)
        val restoredPage = savedInstanceState?.getString("page")?.let { value ->
            Page.entries.firstOrNull { it.name == value }
        } ?: Page.HOME
        showPage(restoredPage)
        handleTileIntent()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleTileIntent()
    }

    private fun handleTileIntent() {
        if (intent.action != ACTION_START_MONITORING) return
        val requestId = intent.getStringExtra(EXTRA_START_REQUEST_ID)
        intent.action = null
        // 旧任务可能保留已处理的磁贴 Intent，只有本次新点击才能再次开启服务。
        if (requestId.isNullOrBlank() || requestId == Prefs.lastTileStartRequestId(this)) return
        Prefs.setLastTileStartRequestId(this, requestId)
        if (currentPage != Page.HOME) showPage(Page.HOME)
        if (!WakeState.running) requestStartMonitoring()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("page", currentPage.name)
        outState.putString("bluetooth_action", pendingBluetoothAction?.name)
        outState.putString("bluetooth_action_id", pendingBluetoothActionId)
        outState.putBoolean("bluetooth_settings", waitingForBluetoothSettings)
        outState.putBoolean("bluetooth_enable", waitingForBluetoothEnable)
        outState.putBoolean("bluetooth_permission_checked", bluetoothPermissionCheckStarted)
        outState.putBoolean("bluetooth_permission_settings", bluetoothPermissionSettingsRequired)
        outState.putInt("pending_widget_bind_id", pendingWidgetBindId)
        super.onSaveInstanceState(outState)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (currentPage != Page.HOME) showPage(Page.HOME) else super.onBackPressed()
    }

    private fun showPage(page: Page) {
        ui.dismissDialog()
        stopSelectionScan()
        detachHostedCard()
        currentPage = page
        if (Build.VERSION.SDK_INT >= 33 && backCallback != null) {
            onBackInvokedDispatcher.unregisterOnBackInvokedCallback(backCallback)
            if (page != Page.HOME) {
                onBackInvokedDispatcher.registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback
                )
            }
        }
        val root = ui.column().apply {
            setBackgroundColor(DashboardUi.BACKGROUND)
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        }
        val title = when (page) {
            Page.HOME -> "领克唤醒"
            Page.KEY -> "数字钥匙"
            Page.VEHICLE -> "车辆状态"
            Page.SIGNAL_LOGS -> "扫描记录"
            Page.WAKE_LOGS -> "唤醒记录"
            Page.KEEP_ALIVE -> "保活设置"
            Page.HELP -> "使用说明"
        }
        val toolbar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        if (page != Page.HOME) {
            val back = FrameLayout(this).apply {
                contentDescription = "返回首页"
                addView(ui.icon(DashboardIcon.BACK), FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER))
                ui.clickable(this, 24, DashboardUi.BACKGROUND) { showPage(Page.HOME) }
            }
            toolbar.addView(back, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(8) })
        }
        toolbar.addView(ui.text(title, if (page == Page.HOME) 28f else 22f))
        root.addView(toolbar, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(if (page == Page.HOME) 72 else 64)
        ))
        pageContent = ui.column().apply { setPadding(dp(16), dp(4), dp(16), dp(24)) }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            addView(pageContent)
        }
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        when (page) {
            Page.HOME -> buildHomePage()
            Page.KEY -> buildKeyPage()
            Page.VEHICLE -> buildVehiclePage()
            Page.SIGNAL_LOGS, Page.WAKE_LOGS -> buildLogPage()
            Page.KEEP_ALIVE -> buildKeepAlivePage()
            Page.HELP -> buildHelpPage()
        }
        refreshUi()
    }

    private fun buildHomePage() {
        serviceSwitch = DashboardSwitch(this).apply {
            contentDescription = "服务总开关"
            setOnClickListener { toggleMonitoring() }
        }
        val service = ui.entry("服务状态", "", DashboardIcon.SERVICE, serviceSwitch) { toggleMonitoring() }
        statusView = service.subtitle
        ui.add(pageContent, service.view)

        val key = ui.entry("数字钥匙", "", DashboardIcon.BLUETOOTH) { showPage(Page.KEY) }
        keySummaryView = key.subtitle
        ui.add(pageContent, key.view)

        val vehicle = ui.entry("车辆状态", "", DashboardIcon.CAR) { showPage(Page.VEHICLE) }
        vehicleStatusView = vehicle.subtitle
        ui.add(pageContent, vehicle.view)

        val records = LinearLayout(this)
        val signal = ui.recordCard("扫描记录", DashboardIcon.SCAN) { showPage(Page.SIGNAL_LOGS) }
        signalLogView = signal.subtitle
        val wake = ui.recordCard("唤醒记录", DashboardIcon.HISTORY) { showPage(Page.WAKE_LOGS) }
        wakeLogView = wake.subtitle
        records.addView(signal.view, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
            marginEnd = dp(5)
        })
        records.addView(wake.view, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
            marginStart = dp(5)
        })
        ui.add(pageContent, records)

        ui.add(pageContent, ui.entry("保活设置", "后台运行与权限", DashboardIcon.SHIELD) {
            showPage(Page.KEEP_ALIVE)
        }.view)
        ui.add(pageContent, ui.entry("使用说明", "使用指南与常见问题", DashboardIcon.HELP) {
            showPage(Page.HELP)
        }.view)
    }

    private fun buildKeyPage() {
        val selected = ui.entry("当前数字钥匙", "", DashboardIcon.CAR, showArrow = false)
        addressView = selected.subtitle
        ui.add(pageContent, selected.view)

        ui.add(pageContent, ui.entry("检测已连接数字钥匙", "从已连接的设备中选择", DashboardIcon.CAR) {
            detectConnectedCar()
        }.view)
        val scan = ui.entry("扫描附近数字钥匙", "扫描附近数字钥匙（10 秒）", DashboardIcon.SCAN) {
            if (selectionScanning) {
                stopSelectionScan()
                scanEmptyNotice = false
                updateScanResultsView(force = true)
            } else {
                startSelectionScan()
            }
        }
        scanButton = scan.subtitle
        ui.add(pageContent, scan.view)

        scanResultsContainer = ui.column()
        scanResultsSignature = null
        scanEmptyNotice = false
        pageContent.addView(scanResultsContainer, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
    }

    private fun buildVehiclePage() {
        val current = ui.entry("当前状态", "", DashboardIcon.SHIELD, showArrow = false)
        vehicleDetailView = current.subtitle
        ui.add(pageContent, current.view)

        val host = ui.entry("车机蓝牙", "", DashboardIcon.BLUETOOTH) { chooseHostBluetooth() }
        hostDeviceView = host.subtitle
        ui.add(pageContent, host.view)

        if (Prefs.widgetId(this) == AppWidgetManager.INVALID_APPWIDGET_ID) {
            ui.add(pageContent, ui.entry("绑定卡片", "从官方桌面卡片读取车锁状态", DashboardIcon.CAR) {
                bindLynkCard()
            }.view)
        } else {
            ui.add(pageContent, ui.entry("移除卡片", "不再读取卡片锁态", DashboardIcon.CAR) {
                confirmRemoveLynkCard()
            }.view)
        }

        val cardView = LynkCardMonitor.hostView(this)
        if (cardView != null) {
            (cardView.parent as? ViewGroup)?.removeView(cardView)
            val preview = FrameLayout(this)
            preview.addView(cardView, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            ))
            pageContent.addView(preview, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(LynkCardMonitor.HEIGHT_DP)
            ).apply { bottomMargin = dp(8) })
            shownCardView = cardView
        } else {
            shownCardView = null
        }

        ui.section(pageContent, "说明", "用于判断车锁状态：已解锁或主机蓝牙已连接时暂停唤醒。")
    }

    private fun buildLogPage() {
        if (currentPage == Page.WAKE_LOGS) {
            ui.add(pageContent, ui.entry("手动唤醒", "唤醒领克 App 的数字钥匙服务", DashboardIcon.SERVICE, showArrow = false) {
                WakeLauncher.wake(this, "手动") { _, message ->
                    toast(message)
                    refreshUi()
                }
            }.view)
        }
        logList = ui.column()
        ui.add(pageContent, logList)
        displayedLogs = null
    }

    private fun buildKeepAlivePage() {
        fun setting(title: String, summary: String, icon: DashboardIcon, action: () -> Unit): TextView {
            val row = ui.entry(title, summary, icon, action = action)
            ui.add(pageContent, row.view)
            return row.subtitle
        }
        accessibilityButton = setting("无障碍保活", "", DashboardIcon.SHIELD) { openAccessibilitySettings() }
        overlayButton = setting("悬浮窗保活", "", DashboardIcon.SHIELD) { handleOverlayKeepAlive() }
        batteryButton = setting("电池优化豁免", "", DashboardIcon.BATTERY) { handleBatteryOptimization() }
        autostartView = setting("允许自启动", "", DashboardIcon.SERVICE) { showAutostartGuide() }
        recentsLockView = setting("最近任务锁定", "", DashboardIcon.HISTORY) { showRecentsLockGuide() }
        tileView = setting("快捷开关唤起", "", DashboardIcon.SERVICE) { showTileGuide() }
        hideRecentsCheck = DashboardSwitch(this).apply {
            contentDescription = "在最近任务隐藏"
            setOnCheckedChangeListener { _, checked ->
                if (updatingKeepAliveUi) return@setOnCheckedChangeListener
                if (checked) {
                    showEnableHideRecentsDialog()
                } else {
                    Prefs.setExcludeFromRecents(this@MainActivity, false)
                    applyExcludeFromRecents()
                }
            }
        }
        ui.add(pageContent, ui.entry("在最近任务隐藏", "建议先锁定本应用", DashboardIcon.EYE, hideRecentsCheck) {
            hideRecentsCheck.performClick()
        }.view)
        ui.section(pageContent, "保活说明",
            "建议先完成「最近任务锁定」，再完成「允许自启动」和「电池优化豁免」。" +
                "OPPO / ColorOS 还需在系统应用详情的「耗电管理」中选择「完全允许后台行为」（部分版本为「允许后台活动」），" +
                "仅「电池优化豁免」仍可能暂停锁屏扫描。" +
                "息屏时临时使用静默前台服务保持扫描频率，亮屏后撤销，不保留亮屏常驻通知。" +
                "「无障碍保活」为可选项，仅使用透明悬浮窗，不读取屏幕内容；未开启时，「悬浮窗保活」可作为备用，系统可能显示悬浮窗提示。" +
                "「允许自启动」「最近任务锁定」需手动确认，修改系统设置后请回来更新确认状态。")
        updateKeepAliveUi()
    }

    private fun buildHelpPage() {
        ui.section(pageContent, "如何使用",
            "1. 在领克 App 中绑定数字钥匙，并开启接近解锁、远离上锁\n" +
                "2. 在「数字钥匙」中点击「检测已连接数字钥匙」或「扫描附近数字钥匙」选择本车\n" +
                "3. 打开首页「服务状态」开关，并按需完成「保活设置」")
        ui.section(pageContent, "如何识别数字钥匙",
            "数字钥匙蓝牙名称为 Lynk&CoVehicle 加数字，例如 Lynk&CoVehicle123；" +
                "经典蓝牙 LYNK&CO 是车机主机，不是数字钥匙。" +
                "数字钥匙请在「数字钥匙」中检测或扫描选择；车机主机请在「车辆状态 → 车机蓝牙」中选择。" +
                "推荐先在领克 App 连接本车钥匙，再点击「检测已连接数字钥匙」。")
        ui.section(pageContent, "工作原理",
            "发现已选数字钥匙的 BLE 广播后，唤醒领克 App，由官方 App 执行接近解锁和远离上锁。" +
                "本应用只扫描广播，不主动连接数字钥匙，不执行车控。唤醒后暂停扫描 2 分钟，以减少耗电和重复唤醒。")
        ui.section(pageContent, "车辆状态",
            "点击「绑定卡片」后，只读读取领克官方桌面中型卡片的车锁状态；已绑定时显示「移除卡片」，移除后不再读取卡片锁态（主机蓝牙未连接时恢复持续唤醒）。不点击、不修改领克卡片。\n\n" +
                "也可点击「车机蓝牙」，从已配对蓝牙里手动选择车机主机（如 LYNK&CO，不是数字钥匙 Lynk&CoVehicle）。手机连接到主机蓝牙时优先视为车辆已解锁并暂停唤醒，即使卡片仍显示已锁定；主机断开后恢复按卡片锁态判断。\n\n" +
                "「当前状态」与首页「车辆状态」显示：蓝牙已连接，已解锁（主机蓝牙已连接且卡片显示已解锁）/ 蓝牙已连接（主机蓝牙已连接，卡片未显示已解锁）/ 已解锁（卡片显示已解锁）/ 已锁定（卡片显示已锁定且主机蓝牙未连接）/ 未知（其余情况，如未选择主机蓝牙且未添加卡片）。\n\n" +
                "卡片显示已解锁时暂停唤醒领克 App，直到卡片显示已锁定，或数字钥匙蓝牙信号持续 1 分钟消失后恢复自动唤醒；未绑定卡片且未连接主机蓝牙、或读不到锁态时，保持原有唤醒逻辑。")
        ui.section(pageContent, "OPPO / ColorOS 关联启动",
            "如果唤醒被系统拦截，请在手机系统设置的「关联启动」页面打开「领克」。" +
                "该设置在手机系统中，设置对象为官方「领克」App。")
        ui.section(pageContent, "记录与手动唤醒",
            "扫描记录和唤醒记录各保留最近 100 条。进入「唤醒记录」可手动测试唤醒。" +
                "「唤醒成功」仅表示领克服务已被系统创建，不表示车辆已解锁。")
        ui.section(pageContent, "后台运行",
            "在「保活设置」中配置后台权限。后台检测开启后会记录状态，应用再次打开时尝试恢复。" +
                "可在「保活设置 → 快捷开关唤起」添加通知栏快捷开关，应用被系统回收后，点击可重新开启后台检测，再次点击关闭。" +
                "打开首页「服务状态」开关时，会提醒尚未完成或确认的保活项目；无障碍保活不计入提醒。开机恢复仍取决于系统自启动和后台限制。")
    }

    override fun onResume() {
        super.onResume()
        handler.removeCallbacks(refreshRunnable)
        handler.post(refreshRunnable)
        applyExcludeFromRecents()
        if (waitingForBluetoothSettings) {
            waitingForBluetoothSettings = false
            if (hasPermissions()) resumeBluetoothAction()
        }
        if (!ensureBluetoothPermissions()) return
        if (waitingForBluetoothEnable) {
            waitingForBluetoothEnable = false
            if (isBluetoothEnabled()) resumeBluetoothAction() else rememberBluetoothAction(null)
        }
        maybeRestoreMonitoring()
        if (WakeState.running || Prefs.monitoring(this)) {
            KeepAliveOverlay.sync(this)
        }
        updateKeepAliveUi()
    }

    override fun onPause() {
        handler.removeCallbacks(refreshRunnable)
        stopSelectionScan()
        super.onPause()
    }

    override fun onDestroy() {
        ui.dismissDialog()
        stopSelectionScan()
        detachHostedCard()
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun maybeRestoreMonitoring() {
        // 只有明确记录为“运行中”才自动恢复；无记录或已停止都不启用
        if (Prefs.monitoringState(this) != true || WakeState.running) return
        if (!hasPermissions() || noCarSelected()) return
        if (!isBluetoothEnabled()) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastRestoreAt < 1_000L) return
        lastRestoreAt = now
        try {
            startService(Intent(this, WakeService::class.java))
        } catch (e: Exception) {
            Prefs.setMonitoring(this, false)
        }
    }

    private fun toggleMonitoring() {
        if (WakeState.running || Prefs.monitoring(this)) {
            stopMonitoring()
            refreshUi()
            return
        }
        requestStartMonitoring()
    }

    private fun stopMonitoring() {
        Prefs.setMonitoring(this, false)
        KeepAliveOverlay.detach()
        stopService(Intent(this, WakeService::class.java))
        WakeState.running = false
        WakeState.scanning = false
        WakeState.pausedByUnlock = false
        WakeState.hostConnected = false
        WakeState.lockState = LynkCardMonitor.LockState.UNKNOWN
        WakeState.status = "已停止"
    }

    private fun requestStartMonitoring() {
        if (!hasPermissions()) {
            requestBluetoothPermissions(BluetoothAction.START_MONITORING)
            return
        }
        if (noCarSelected()) {
            toast("请先选择数字钥匙")
            return
        }
        if (!isBluetoothEnabled()) {
            showBluetoothEnableGuide(BluetoothAction.START_MONITORING)
            return
        }
        Prefs.setMonitoring(this, true)
        try {
            startService(Intent(this, WakeService::class.java))
            WakeState.status = "正在启动"
        } catch (e: Exception) {
            Prefs.setMonitoring(this, false)
            toast("启动失败：${e.message ?: e.javaClass.simpleName}")
            refreshUi()
            return
        }
        refreshUi()
        showKeepAliveReminder()
    }

    private fun showKeepAliveReminder() {
        val missing = buildList {
            if (!Settings.canDrawOverlays(this@MainActivity)) add("悬浮窗保活：未授权")
            if (!ignoresBatteryOptimizations()) add("电池优化：未豁免")
            if (!Prefs.autostartConfirmed(this@MainActivity)) add("允许自启动：待手动确认")
            if (!Prefs.recentsLockConfirmed(this@MainActivity)) add("最近任务锁定：待手动确认")
            if (Prefs.tileAdded(this@MainActivity) != true) {
                add(if (Prefs.tileAdded(this@MainActivity) == false) "快捷开关唤起：未添加" else "快捷开关唤起：待检查")
            }
            if (!Prefs.excludeFromRecents(this@MainActivity)) add("在最近任务隐藏：未开启")
        }
        if (missing.isEmpty()) return
        ui.showDialog(
            title = "完善保活设置",
            message = "后台检测已开启，以下项目尚未完成或确认：\n\n" +
                missing.joinToString("\n") { "• $it" } +
                "\n\n电池优化豁免不代表系统已完全允许后台运行，请在本应用的系统详情中另行检查。" +
                "自启动和最近任务锁定由你手动确认；修改系统设置后请同步更新。",
            positive = DialogAction("前往设置") { showPage(Page.KEEP_ALIVE) },
            negative = DialogAction("稍后设置")
        )
    }

    private fun ignoresBatteryOptimizations(): Boolean =
        getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(packageName) == true

    private fun applyExcludeFromRecents() {
        val exclude = Prefs.excludeFromRecents(this)
        val manager = getSystemService(ActivityManager::class.java) ?: return
        try {
            manager.appTasks.forEach { task ->
                try {
                    task.setExcludeFromRecents(exclude)
                } catch (_: Exception) {
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun updateKeepAliveUi() {
        if (currentPage != Page.KEEP_ALIVE) return
        accessibilityButton.text = if (isAccessibilityServiceEnabled()) "已开启 · 可选" else "未开启 · 可选"
        overlayButton.text = if (Settings.canDrawOverlays(this)) "已授权 · 备用" else "未授权 · 备用"
        batteryButton.text = if (ignoresBatteryOptimizations()) {
            "已豁免 · 后台运行需另行确认"
        } else {
            "未豁免 · 点击申请"
        }
        autostartView.text = if (Prefs.autostartConfirmed(this)) "已手动确认 · 点击修改" else "待手动确认"
        recentsLockView.text = if (Prefs.recentsLockConfirmed(this)) "已手动确认 · 点击修改" else "待手动确认"
        tileView.text = when (Prefs.tileAdded(this)) {
            true -> "已添加 · 查看使用方法"
            false -> "未添加 · 查看添加方法"
            null -> "待检查 · 查看添加方法"
        }
        updatingKeepAliveUi = true
        hideRecentsCheck.isChecked = Prefs.excludeFromRecents(this)
        updatingKeepAliveUi = false
    }

    private fun handleOverlayKeepAlive() {
        if (Settings.canDrawOverlays(this) && (WakeState.running || Prefs.monitoring(this))) {
            KeepAliveOverlay.sync(this)
        }
        try {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
        } catch (e: Exception) {
            if (Settings.canDrawOverlays(this)) {
                toast("无法打开悬浮窗设置")
            } else {
                openAppDetails()
            }
        }
    }

    private fun handleBatteryOptimization() {
        val powerManager = getSystemService(PowerManager::class.java)
        if (powerManager?.isIgnoringBatteryOptimizations(packageName) == true) {
            ui.showDialog(
                title = "仅豁免电池优化",
                message = "当前已忽略 Android 的电池优化，系统的后台运行限制仍需单独检查。\n\n" +
                    "OPPO / ColorOS：在本应用的系统「应用详情 → 耗电管理」中选择「完全允许后台行为」（部分版本为「允许后台活动」）。" +
                    "如果仍为「智能优化后台运行」，锁屏扫描仍可能被暂停。\n\n" +
                    "应用无法自动读取这项厂商设置，请以系统页面为准。",
                positive = DialogAction("打开应用详情") { openAppDetails() },
                negative = DialogAction("知道了")
            )
            return
        }
        try {
            startActivity(
                Intent(
                    Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName")
                )
            )
        } catch (e: Exception) {
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (e2: Exception) {
                toast("无法打开电池优化设置")
            }
        }
    }

    private fun isAccessibilityServiceEnabled(): Boolean {
        if (KeepAliveA11yService.instance != null) return true
        val manager = getSystemService(AccessibilityManager::class.java) ?: return false
        val expected = ComponentName(this, KeepAliveA11yService::class.java)
        return try {
            manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                .any { info ->
                    val serviceInfo = info.resolveInfo?.serviceInfo ?: return@any false
                    serviceInfo.packageName == expected.packageName &&
                        serviceInfo.name == expected.className
                }
        } catch (_: Exception) {
            false
        }
    }

    private fun openAccessibilitySettings() {
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } catch (e: Exception) {
            toast("无法打开无障碍设置")
        }
    }

    private fun openAppDetails(): Boolean {
        return try {
            startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:$packageName")
                )
            )
            true
        } catch (e: Exception) {
            toast("无法打开应用详情")
            false
        }
    }

    private fun showAutostartGuide() {
        ui.showDialog(
            title = "允许自启动",
            message = "打开本应用的系统应用详情，允许后台运行和自启动。\n\n" +
                "OPPO / ColorOS：进入「耗电管理」，选择「完全允许后台行为」（部分版本为「允许后台活动」）。" +
                "这与「忽略电池优化」是两项设置，只开启电池优化豁免仍可能暂停锁屏扫描。若系统另有自启动开关，也请允许。\n\n" +
                "不同系统的入口可能不同。应用无法自动读取这些设置，请全部完成后回来手动确认；如果之后关闭了设置，请改为「未设置」。",
            positive = DialogAction("去设置") { openAppDetails() },
            negative = DialogAction("已设置") {
                Prefs.setAutostartConfirmed(this, true)
                updateKeepAliveUi()
            },
            neutral = DialogAction("未设置") {
                Prefs.setAutostartConfirmed(this, false)
                updateKeepAliveUi()
            }
        )
    }

    private fun showRecentsLockGuide() {
        ui.showDialog(
            title = "最近任务锁定",
            message = "1. 打开最近任务界面（多任务键或从底部上滑悬停）\n" +
                "2. 找到「${getString(R.string.app_name)}」卡片\n" +
                "3. 长按卡片或点卡片菜单，选择「锁定」\n\n" +
                "建议先锁定卡片，再开启「在最近任务隐藏」。应用无法自动读取系统锁定状态，请按实际情况确认。",
            positive = DialogAction("已锁定") {
                Prefs.setRecentsLockConfirmed(this, true)
                updateKeepAliveUi()
            },
            negative = DialogAction("暂未锁定") {
                Prefs.setRecentsLockConfirmed(this, false)
                updateKeepAliveUi()
            }
        )
    }

    private fun showTileGuide() {
        val appName = getString(R.string.app_name)
        val content = ui.column()
        fun paragraph(value: String, top: Int = 0) {
            content.addView(ui.text(value, 14f, DashboardUi.MUTED).apply {
                setPadding(0, dp(top), 0, 0)
                setLineSpacing(dp(4).toFloat(), 1f)
            })
        }
        paragraph("将 $appName 快捷开关添加到通知栏后，应用被系统回收时，点击可重新开启后台检测；运行时再次点击关闭。")
        paragraph("设置方法", 20)
        paragraph("1. 下拉通知栏，进入快捷开关编辑界面", 12)
        val tileRow = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(16), 0, dp(4))
        }
        val preview = ui.column().apply { gravity = Gravity.CENTER_HORIZONTAL }
        preview.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_notification)
            imageTintList = ColorStateList.valueOf(DashboardUi.MUTED)
            importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(32), dp(32)))
        preview.addView(ui.text(appName, 12f, DashboardUi.MUTED).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(8), 0, 0)
        })
        tileRow.addView(preview, LinearLayout.LayoutParams(dp(72), ViewGroup.LayoutParams.WRAP_CONTENT))
        tileRow.addView(ui.text("2. 找到「$appName」，将其添加到快捷开关面板", 14f, DashboardUi.MUTED),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12) })
        content.addView(tileRow)
        paragraph("3. 将其放在下拉通知栏即可看到的位置", 12)
        ui.showDialog(
            title = "快捷开关唤起",
            content = content,
            positive = if (Build.VERSION.SDK_INT >= 33) DialogAction("添加快捷开关") { requestAddTile() }
                else DialogAction("知道了"),
            negative = if (Build.VERSION.SDK_INT >= 33) DialogAction("关闭") else null
        )
    }

    private fun requestAddTile() {
        if (Build.VERSION.SDK_INT < 33) return
        val manager = getSystemService(StatusBarManager::class.java) ?: return
        try {
            manager.requestAddTileService(
                ComponentName(this, WakeTileService::class.java),
                getString(R.string.app_name),
                Icon.createWithResource(this, R.drawable.ic_notification),
                mainExecutor
            ) { result ->
                when (result) {
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED,
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> {
                        Prefs.setTileAdded(this, true)
                        toast("快捷开关已添加")
                    }
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> {
                        Prefs.setTileAdded(this, false)
                        toast("未添加，可按说明手动添加")
                    }
                    else -> toast("暂时无法请求添加，请按说明手动添加")
                }
                updateKeepAliveUi()
            }
        } catch (_: Exception) {
            toast("暂时无法请求添加，请按说明手动添加")
        }
    }

    private fun showEnableHideRecentsDialog() {
        ui.showDialog(
            title = "在最近任务隐藏",
            message = "隐藏后卡片不会出现在最近任务里。部分系统隐藏后无法再锁定卡片，" +
                "建议先锁定本应用，再开启隐藏。\n\n确定开启吗？",
            positive = DialogAction("开启") {
                Prefs.setExcludeFromRecents(this, true)
                applyExcludeFromRecents()
                updateKeepAliveUi()
            },
            negative = DialogAction("取消"),
            onDismiss = { updateKeepAliveUi() }
        )
    }

    private fun noCarSelected(): Boolean =
        Prefs.name(this).isEmpty() && Prefs.address(this).isEmpty()

    @SuppressLint("MissingPermission")
    private fun detectConnectedCar() {
        if (!hasPermissions()) {
            requestBluetoothPermissions(BluetoothAction.DETECT_CONNECTED_CAR)
            return
        }
        if (!isBluetoothEnabled()) {
            showBluetoothEnableGuide(BluetoothAction.DETECT_CONNECTED_CAR)
            return
        }
        val manager = getSystemService(BluetoothManager::class.java)
        if (manager == null) {
            toast("蓝牙不可用")
            return
        }

        val devices = ArrayList<BluetoothDevice>()
        try {
            devices.addAll(manager.getConnectedDevices(BluetoothProfile.GATT))
        } catch (_: Exception) {
        }
        try {
            devices.addAll(manager.getConnectedDevices(BluetoothProfile.GATT_SERVER))
        } catch (_: Exception) {
        }

        val matches = LinkedHashMap<String, String>()
        for (device in devices) {
            if (device.type == BluetoothDevice.DEVICE_TYPE_CLASSIC) continue
            val name = try {
                device.name
            } catch (_: SecurityException) {
                null
            }
            val address = try {
                device.address
            } catch (_: SecurityException) {
                null
            }
            if (!name.isNullOrBlank() && address != null && VEHICLE_NAME.matches(name)) {
                matches.putIfAbsent(name, address)
            }
        }

        when (matches.size) {
            0 -> toast("未发现已连接的领克数字钥匙。请先打开领克 App 连接本车钥匙，再回来点击检测。")
            1 -> {
                val entry = matches.entries.first()
                Prefs.setName(this, entry.key)
                Prefs.setAddress(this, entry.value)
                toast("已选择 ${entry.key}")
                refreshUi()
            }
            else -> toast("检测到多个领克数字钥匙：${matches.keys.joinToString("、")}，请只连接本车钥匙后重试。")
        }
    }

    @SuppressLint("MissingPermission")
    private fun startSelectionScan() {
        if (!hasPermissions()) {
            requestBluetoothPermissions(BluetoothAction.SCAN_NEARBY)
            return
        }
        if (!isBluetoothEnabled()) {
            showBluetoothEnableGuide(BluetoothAction.SCAN_NEARBY)
            return
        }
        val adapter = adapter()
        if (adapter == null) {
            toast("蓝牙不可用")
            return
        }
        val leScanner = try {
            adapter.bluetoothLeScanner
        } catch (e: Exception) {
            null
        }
        if (leScanner == null) {
            toast("BLE 扫描不可用")
            return
        }

        stopSelectionScan()
        found.clear()
        scanEmptyNotice = false
        scanResultsSignature = null
        updateScanResultsView(force = true)

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                handler.post {
                    if (!selectionScanning) return@post
                    val address = try {
                        result.device.address
                    } catch (e: SecurityException) {
                        return@post
                    }
                    val name = deviceName(result) ?: return@post
                    if (!VEHICLE_NAME.matches(name)) return@post
                    found[address] = result
                }
            }

            override fun onScanFailed(errorCode: Int) {
                handler.post {
                    toast("扫描失败（$errorCode）")
                    stopSelectionScan()
                    scanEmptyNotice = false
                    updateScanResultsView(force = true)
                }
            }
        }

        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setReportDelay(0L)
            .build()
        try {
            leScanner.startScan(listOf<ScanFilter>(), settings, callback)
        } catch (e: Exception) {
            toast("启动扫描失败：${e.message ?: e.javaClass.simpleName}")
            return
        }
        scanner = leScanner
        scanCallback = callback
        selectionScanning = true
        selectionScanEndsAt = SystemClock.elapsedRealtime() + SELECTION_SCAN_MS
        updateScanButtonText()
        handler.removeCallbacks(selectionTimeout)
        handler.postDelayed(selectionTimeout, SELECTION_SCAN_MS)
    }

    private fun groupedDevices(): List<Pair<String, ScanResult>> {
        val byName = LinkedHashMap<String, ScanResult>()
        for (result in found.values) {
            val name = deviceName(result) ?: continue
            if (!VEHICLE_NAME.matches(name)) continue
            val existing = byName[name]
            if (existing == null || result.rssi > existing.rssi) byName[name] = result
        }
        return byName.entries
            .map { it.key to it.value }
            .sortedByDescending { it.second.rssi }
    }

    /** 在「扫描附近数字钥匙」下方直接展示名称与信号强度，不弹窗。 */
    private fun updateScanResultsView(force: Boolean = false) {
        if (!::scanResultsContainer.isInitialized) return
        val items = groupedDevices()
        val selectedName = Prefs.name(this)
        val showEmpty = items.isEmpty() && !selectionScanning && scanEmptyNotice
        val signature = buildString {
            append(showEmpty).append('|').append(selectedName)
            for ((name, result) in items) append('|').append(name).append(':').append(result.rssi)
        }
        if (!force && signature == scanResultsSignature) return
        scanResultsSignature = signature
        scanResultsContainer.removeAllViews()
        if (items.isEmpty()) {
            if (showEmpty) {
                val hint = ui.text("附近未发现领克数字钥匙", 14f, DashboardUi.MUTED).apply {
                    setPadding(dp(8), 0, dp(8), dp(8))
                }
                scanResultsContainer.addView(hint, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ))
            }
            return
        }
        for ((name, result) in items) {
            val address = try {
                result.device.address
            } catch (_: SecurityException) {
                continue
            }
            val selected = name.equals(selectedName, ignoreCase = true)
            val subtitle = "${result.rssi} dBm${if (selected) " · 已选择" else ""}"
            val row = ui.entry(name, subtitle, DashboardIcon.CAR) { selectDevice(name, address) }
            scanResultsContainer.addView(row.view, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) })
        }
    }

    private fun deviceName(result: ScanResult): String? {
        val advertised = result.scanRecord?.deviceName
        if (!advertised.isNullOrBlank()) return advertised
        return try {
            result.device.name?.takeIf { it.isNotBlank() }
        } catch (e: SecurityException) {
            null
        }
    }

    private fun selectDevice(name: String, address: String) {
        Prefs.setName(this, name)
        Prefs.setAddress(this, address)
        scanEmptyNotice = false
        stopSelectionScan()
        toast("已选择 $name")
        refreshUi()
    }

    @SuppressLint("MissingPermission")
    private fun stopSelectionScan() {
        handler.removeCallbacks(selectionTimeout)
        val oldScanner = scanner
        val oldCallback = scanCallback
        scanner = null
        scanCallback = null
        selectionScanning = false
        selectionScanEndsAt = 0L
        if (oldScanner != null && oldCallback != null) {
            try {
                oldScanner.stopScan(oldCallback)
            } catch (_: Exception) {
            }
        }
        updateScanButtonText()
    }

    private fun updateScanButtonText() {
        if (!::scanButton.isInitialized) return
        if (selectionScanning) {
            val remainingMs = selectionScanEndsAt - SystemClock.elapsedRealtime()
            val seconds = ((remainingMs.coerceAtLeast(0L) + 999L) / 1000L)
            scanButton.text = "正在扫描 · ${seconds} 秒（点击停止）"
        } else {
            scanButton.text = "扫描附近数字钥匙（10 秒）"
        }
    }

    private fun refreshUi() {
        val permissionsGranted = hasPermissions()
        // 撤销权限可能终止进程，持久化的运行记录仍为 true；展示前先清理失效状态。
        if (!permissionsGranted && (WakeState.running || Prefs.monitoring(this))) {
            stopMonitoring()
        }
        when (currentPage) {
            Page.HOME -> {
                val active = WakeState.running || Prefs.monitoring(this)
                serviceSwitch.isChecked = active
                statusView.text = when {
                    !active -> "未开启"
                    WakeState.pausedByUnlock -> "暂停中"
                    else -> "运行中"
                }
                keySummaryView.text = selectedCarLabel()
                vehicleStatusView.text = lockStateSummaryText()
                signalLogView.text = if (WakeState.lastSeenAt > 0L) {
                    "${formatRelativeTime(System.currentTimeMillis() - WakeState.lastSeenAt)} · ${WakeState.lastRssi} dBm"
                } else "暂无记录"
                wakeLogView.text = if (WakeState.lastWakeAt > 0L) {
                    val result = when (WakeState.lastWakeSuccess) {
                        true -> "成功"
                        false -> "失败"
                        null -> "暂无结果"
                    }
                    "${formatRelativeTime(System.currentTimeMillis() - WakeState.lastWakeAt)} · $result"
                } else "暂无记录"
            }
            Page.KEY -> {
                addressView.text = selectedCarLabel()
                updateScanButtonText()
                updateScanResultsView()
            }
            Page.VEHICLE -> {
                vehicleDetailView.text = lockStateSummaryText()
                if (::hostDeviceView.isInitialized) hostDeviceView.text = hostSummaryText()
            }
            Page.SIGNAL_LOGS, Page.WAKE_LOGS -> refreshLogPage()
            Page.KEEP_ALIVE -> Unit
            Page.HELP -> Unit
        }
    }

    private fun selectedCarLabel(): String = when {
        Prefs.name(this).isNotEmpty() -> Prefs.name(this)
        Prefs.address(this).isNotEmpty() -> "已选择数字钥匙"
        else -> "未选择"
    }

    private fun hostSummaryText(): String {
        val name = Prefs.hostName(this)
        val address = Prefs.hostAddress(this)
        if (name.isEmpty() && address.isEmpty()) return "未选择 · 从已配对蓝牙中选择"
        val label = name.ifEmpty { "已选择主机" }
        return if (WakeState.hostConnected) "$label · 已连接" else label
    }

    private fun detachHostedCard() {
        shownCardView?.let { view -> (view.parent as? ViewGroup)?.removeView(view) }
        shownCardView = null
        LynkCardMonitor.detachUi()
    }

    private fun lockStateSummaryText(): String {
        // 主机蓝牙连接优先级最高；即使卡片仍显示锁定，也按已连接处理。
        if (WakeState.hostConnected) {
            return if (WakeState.lockState == LynkCardMonitor.LockState.UNLOCKED) {
                "蓝牙已连接，已解锁"
            } else {
                "蓝牙已连接"
            }
        }
        if (WakeState.pausedByUnlock || WakeState.lockState == LynkCardMonitor.LockState.UNLOCKED) {
            return "已解锁"
        }
        if (WakeState.lockState == LynkCardMonitor.LockState.LOCKED) return "已锁定"
        return "未知"
    }

    private fun chooseHostBluetooth() {
        if (!hasPermissions()) {
            requestBluetoothPermissions(BluetoothAction.CHOOSE_HOST)
            return
        }
        if (!isBluetoothEnabled()) {
            showBluetoothEnableGuide(BluetoothAction.CHOOSE_HOST)
            return
        }
        showHostPicker()
    }

    @SuppressLint("MissingPermission")
    private fun showHostPicker() {
        if (!hasPermissions()) {
            requestBluetoothPermissions(BluetoothAction.CHOOSE_HOST)
            return
        }
        if (!isBluetoothEnabled()) {
            showBluetoothEnableGuide(BluetoothAction.CHOOSE_HOST)
            return
        }
        val adapter = adapter()
        if (adapter == null) {
            toast("蓝牙不可用")
            return
        }
        val bonded = try {
            adapter.bondedDevices
        } catch (_: SecurityException) {
            null
        }
        if (bonded == null) {
            toast("无法读取已配对蓝牙")
            return
        }
        // 只列出经典/双模设备，并排除数字钥匙（LE 设备 / Lynk&CoVehicle 名称）。
        val devices = bonded.filter { device ->
            try {
                if (device.type == BluetoothDevice.DEVICE_TYPE_LE) return@filter false
                val name = device.name
                !(name != null && VEHICLE_NAME.matches(name))
            } catch (_: SecurityException) {
                false
            }
        }.sortedBy { device ->
            try {
                device.name?.lowercase(Locale.getDefault()).orEmpty()
            } catch (_: SecurityException) {
                ""
            }
        }
        if (devices.isEmpty()) {
            ui.showDialog(
                title = "车机蓝牙",
                message = "未找到已配对的经典蓝牙设备。\n\n请先在系统蓝牙设置中与车机主机（如 LYNK&CO）完成配对，再回来选择。数字钥匙蓝牙不会显示在这里。",
                positive = DialogAction("知道了")
            )
            return
        }
        val selectedAddress = Prefs.hostAddress(this)
        val list = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        for (device in devices) {
            val address = try {
                device.address
            } catch (_: SecurityException) {
                continue
            }
            val name = try {
                device.name?.takeIf { it.isNotBlank() }
            } catch (_: SecurityException) {
                null
            } ?: "未命名设备"
            val typeLabel = try {
                when (device.type) {
                    BluetoothDevice.DEVICE_TYPE_DUAL -> "经典/双模蓝牙"
                    BluetoothDevice.DEVICE_TYPE_CLASSIC -> "经典蓝牙"
                    else -> "已配对蓝牙"
                }
            } catch (_: SecurityException) {
                "已配对蓝牙"
            }
            val selected = address.equals(selectedAddress, ignoreCase = true)
            list.addView(RadioButton(this).apply {
                id = View.generateViewId()
                text = SpannableString("$name\n$typeLabel").apply {
                    setSpan(ForegroundColorSpan(DashboardUi.MUTED), name.length + 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    setSpan(RelativeSizeSpan(13f / 16f), name.length + 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                textSize = 16f
                setTextColor(DashboardUi.TEXT)
                setLineSpacing(ui.dp(3).toFloat(), 1f)
                gravity = Gravity.CENTER_VERTICAL
                minHeight = ui.dp(64)
                setPadding(ui.dp(8), ui.dp(10), ui.dp(12), ui.dp(10))
                compoundDrawablePadding = ui.dp(12)
                buttonTintList = ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(DashboardUi.PRIMARY, DashboardUi.MUTED)
                )
                isChecked = selected
                ui.clickable(this, radius = 12, color = DashboardUi.DIALOG) {
                    ui.dismissDialog()
                    selectHostDevice(name, address)
                }
            }, RadioGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        ui.showDialog(
            title = "车机蓝牙",
            content = list,
            positive = DialogAction("取消"),
            negative = if (selectedAddress.isNotEmpty()) DialogAction("取消选择") {
                clearHostDevice()
            } else null
        )
    }

    private fun selectHostDevice(name: String, address: String) {
        Prefs.setHostName(this, name)
        Prefs.setHostAddress(this, address)
        notifyHostChanged()
        toast("已选择主机 $name")
        refreshUi()
    }

    private fun clearHostDevice() {
        Prefs.setHostName(this, "")
        Prefs.setHostAddress(this, "")
        notifyHostChanged()
        toast("已取消车机主机")
        refreshUi()
    }

    private fun notifyHostChanged() {
        if (WakeState.running || Prefs.monitoring(this)) {
            try {
                startService(Intent(this, WakeService::class.java).setAction(WakeService.ACTION_RELOAD_HOST))
            } catch (_: Exception) {
            }
        }
    }

    private fun bindLynkCard() {
        if (pendingWidgetBindId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            toast("正在等待系统确认")
            return
        }
        val request = try {
            LynkCardMonitor.requestBind(this, REQUEST_BIND_WIDGET)
        } catch (_: Exception) {
            toast("当前系统无法打开小组件授权页")
            null
        }
        if (request == null) {
            toast("未找到领克官方中型卡片，请先安装并登录领克 App")
            return
        }
        if (request.needsSystemConfirm) {
            pendingWidgetBindId = request.widgetId
            toast("请在系统弹窗中允许绑定领克卡片")
        } else {
            finishLynkCardBind(request.widgetId)
        }
        refreshUi()
    }

    private fun finishLynkCardBind(widgetId: Int) {
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return
        LynkCardMonitor.acceptBound(this, widgetId)
        WakeState.lockState = LynkCardMonitor.LockState.UNKNOWN
        WakeState.pausedByUnlock = false
        if (WakeState.running || Prefs.monitoring(this)) {
            try {
                startService(Intent(this, WakeService::class.java).setAction(WakeService.ACTION_RELOAD_CARD))
            } catch (_: Exception) {
            }
        }
        toast("已绑定领克官方卡片")
        if (currentPage == Page.VEHICLE) showPage(Page.VEHICLE) else refreshUi()
    }

    private fun confirmRemoveLynkCard() {
        ui.showDialog(
            title = "移除卡片",
            message = "移除后将不再读取领克卡片锁态；若主机蓝牙未连接，自动唤醒恢复为持续唤醒。",
            positive = DialogAction("移除") { removeLynkCard() },
            negative = DialogAction("取消")
        )
    }

    private fun removeLynkCard() {
        LynkCardMonitor.remove(this)
        WakeState.lockState = LynkCardMonitor.LockState.UNKNOWN
        WakeState.pausedByUnlock = false
        if (WakeState.running || Prefs.monitoring(this)) {
            try {
                startService(Intent(this, WakeService::class.java).setAction(WakeService.ACTION_RELOAD_CARD))
            } catch (_: Exception) {
            }
        }
        toast("已移除卡片绑定")
        if (currentPage == Page.VEHICLE) showPage(Page.VEHICLE) else refreshUi()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_BIND_WIDGET) return
        val id = pendingWidgetBindId
        pendingWidgetBindId = AppWidgetManager.INVALID_APPWIDGET_ID
        if (LynkCardMonitor.completeBind(this, id, resultCode)) {
            finishLynkCardBind(id)
        } else {
            toast("未绑定领克卡片")
        }
        refreshUi()
    }

    private fun refreshLogPage() {
        val signals = currentPage == Page.SIGNAL_LOGS
        val logs = if (signals) WakeState.signalLogs() else WakeState.wakeLogs()
        if (displayedLogs == logs) return
        displayedLogs = logs
        logList.removeAllViews()
        if (logs.isEmpty()) {
            ui.section(logList, "暂无记录", if (signals) "开启服务并发现数字钥匙后，扫描记录会显示在这里" else "自动或手动唤醒后，结果会显示在这里")
            return
        }
        val format = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault())
        if (signals) {
            WakeState.signalLogs().asReversed().forEach { log ->
                ui.add(logList, ui.entry("${log.rssi} dBm", format.format(Date(log.time)), DashboardIcon.SCAN).view)
            }
        } else {
            WakeState.wakeLogs().asReversed().forEach { log ->
                val result = if (log.success) "成功" else "失败"
                val summary = "${format.format(Date(log.time))} · ${log.source}唤醒"
                val detail = log.detail.ifBlank {
                    log.result.takeUnless { it.isBlank() || it == "${log.source}：$result" }.orEmpty()
                }
                logList.addView(ui.wakeLogItem(
                    "唤醒$result",
                    if (detail.isBlank()) summary else "$summary\n$detail",
                    log.success
                ))
            }
        }
    }

    private fun formatRelativeTime(elapsedMs: Long): String {
        val seconds = (elapsedMs / 1000L).coerceAtLeast(0L)
        return when {
            seconds < 60L -> "${seconds} 秒前"
            seconds < 3600L -> "${seconds / 60L} 分钟前"
            seconds < 86400L -> "${seconds / 3600L} 小时前"
            else -> "${seconds / 86400L} 天前"
        }
    }

    private fun adapter(): BluetoothAdapter? =
        (getSystemService(BluetoothManager::class.java))?.adapter

    private fun isBluetoothEnabled(): Boolean {
        val adapter = adapter() ?: return false
        return try {
            adapter.isEnabled
        } catch (e: SecurityException) {
            false
        }
    }

    private fun openBluetoothSettings(): Boolean {
        return try {
            startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            true
        } catch (e: Exception) {
            toast("无法打开蓝牙设置")
            false
        }
    }

    private fun blePermissions(): Array<String> = arrayOf(
        Manifest.permission.BLUETOOTH_SCAN,
        Manifest.permission.BLUETOOTH_CONNECT
    )

    private fun ensureBluetoothPermissions(): Boolean {
        if (hasPermissions()) {
            bluetoothPermissionSettingsRequired = false
            bluetoothPermissionDialog?.dismiss()
            return true
        }
        if (isFinishing || isDestroyed || requestingBluetoothPermissions || waitingForBluetoothSettings) return false
        if (!bluetoothPermissionCheckStarted) requestBluetoothPermissions()
        else showBluetoothPermissionGuide()
        return false
    }

    private fun requestBluetoothPermissions(action: BluetoothAction? = pendingBluetoothAction) {
        rememberBluetoothAction(action)
        bluetoothPermissionCheckStarted = true
        if (requestingBluetoothPermissions) return
        if (bluetoothPermissionSettingsRequired) {
            showBluetoothPermissionGuide()
            return
        }
        val missing = blePermissions().filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isEmpty()) {
            resumeBluetoothAction()
            return
        }
        bluetoothPermissionDialog?.dismiss()
        requestingBluetoothPermissions = true
        requestPermissions(missing.toTypedArray(), REQ_PERMISSIONS)
    }

    private fun rememberBluetoothAction(action: BluetoothAction?) {
        val previousId = pendingBluetoothActionId
        if (action != null && action == pendingBluetoothAction && previousId != null &&
            previousId == Prefs.pendingBluetoothActionId(this)
        ) return
        pendingBluetoothAction = action
        pendingBluetoothActionId = if (action == null) null else UUID.randomUUID().toString()
        if (action != null || (previousId != null && previousId == Prefs.pendingBluetoothActionId(this))) {
            Prefs.setPendingBluetoothActionId(this, pendingBluetoothActionId)
        }
    }

    private fun resumeBluetoothAction() {
        val action = pendingBluetoothAction.takeIf {
            pendingBluetoothActionId != null && pendingBluetoothActionId == Prefs.pendingBluetoothActionId(this)
        }
        // 先清除持久化标记，避免系统恢复旧的 Activity 状态时重复执行已完成的操作。
        rememberBluetoothAction(null)
        when (action) {
            BluetoothAction.START_MONITORING -> requestStartMonitoring()
            BluetoothAction.DETECT_CONNECTED_CAR -> detectConnectedCar()
            BluetoothAction.SCAN_NEARBY -> if (currentPage == Page.KEY) startSelectionScan()
            BluetoothAction.CHOOSE_HOST -> if (currentPage == Page.VEHICLE) showHostPicker()
            null -> Unit
        }
    }

    private fun showBluetoothPermissionGuide() {
        if (bluetoothPermissionDialog?.isShowing == true || isFinishing || isDestroyed) return
        val needsSettings = bluetoothPermissionSettingsRequired
        bluetoothPermissionDialog = ui.showDialog(
            title = "需要附近设备权限",
            message = if (needsSettings) {
                "检测数字钥匙和后台唤醒需要附近设备权限。请进入本应用的权限设置，允许访问「附近设备」（部分系统显示为「附近的设备」），完成后返回应用。"
            } else {
                "检测数字钥匙和后台唤醒需要附近设备权限，请授权后使用。"
            },
            positive = DialogAction(if (needsSettings) "去设置" else "授权") {
                if (needsSettings) {
                    waitingForBluetoothSettings = openAppDetails()
                    if (!waitingForBluetoothSettings) showBluetoothPermissionGuide()
                } else {
                    requestBluetoothPermissions()
                }
            },
            negative = DialogAction("退出") {
                rememberBluetoothAction(null)
                finish()
            },
            onDismiss = { bluetoothPermissionDialog = null }
        ).apply {
            setCancelable(false)
            setCanceledOnTouchOutside(false)
        }
    }

    private fun showBluetoothEnableGuide(action: BluetoothAction) {
        ui.showDialog(
            title = "请先打开蓝牙",
            message = "检测数字钥匙和后台唤醒需要打开手机蓝牙。请前往系统设置开启蓝牙，返回后继续刚才的操作。",
            positive = DialogAction("去设置") {
                rememberBluetoothAction(action)
                waitingForBluetoothEnable = openBluetoothSettings()
                if (!waitingForBluetoothEnable) rememberBluetoothAction(null)
            },
            negative = DialogAction("取消")
        )
    }

    private fun hasPermissions(): Boolean = blePermissions().all {
        checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_PERMISSIONS) return
        requestingBluetoothPermissions = false
        refreshUi()
        if (hasPermissions()) {
            bluetoothPermissionSettingsRequired = false
            bluetoothPermissionDialog?.dismiss()
            resumeBluetoothAction()
            maybeRestoreMonitoring()
            return
        }
        // 仅在有效的申请回调后判断，避免把首次申请或中断的空结果误判为永久拒绝。
        if (permissions.isNotEmpty() && grantResults.isNotEmpty()) {
            bluetoothPermissionSettingsRequired = blePermissions().any {
                checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED &&
                    !shouldShowRequestPermissionRationale(it)
            }
        }
        showBluetoothPermissionGuide()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    companion object {
        const val ACTION_START_MONITORING = "io.github.zcteo.lynkwake.action.START_MONITORING"
        const val EXTRA_START_REQUEST_ID = "io.github.zcteo.lynkwake.extra.START_REQUEST_ID"
        private const val REQ_PERMISSIONS = 100
        private const val REQUEST_BIND_WIDGET = 4101
        private const val SELECTION_SCAN_MS = 10_000L
        private val VEHICLE_NAME = Regex("^Lynk&CoVehicle[0-9]+$", RegexOption.IGNORE_CASE)
    }
}
