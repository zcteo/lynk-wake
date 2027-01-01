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
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.accessibility.AccessibilityManager
import android.widget.AbsListView
import android.widget.FrameLayout
import android.widget.ListView
import android.widget.RadioButton
import android.widget.RadioGroup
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
    private lateinit var pageContent: ViewGroup
    private lateinit var addressView: TextView
    private lateinit var companionEntry: DashboardEntry
    private lateinit var companionView: TextView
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
    private lateinit var departureLockCheck: DashboardSwitch
    private var departureLockRow: View? = null
    private lateinit var pauseWakeCheck: DashboardSwitch
    private lateinit var logListView: ListView
    private var signalLogAdapter: SignalLogAdapter? = null
    private var wakeLogAdapter: WakeLogAdapter? = null
    private var logDisplayedRevision = -1L
    private var logLoading = false
    private var logHasMore = false
    private var logLoadGeneration = 0
    private val logTimeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
    private lateinit var hostDeviceView: TextView
    private lateinit var scanResultsPanel: View
    private lateinit var scanResultsContainer: RadioGroup
    private var scanResultsSignature: String? = null
    private var scanEmptyNotice = false
    private var shownCardView: View? = null
    private var pendingWidgetBindId: Int = AppWidgetManager.INVALID_APPWIDGET_ID
    private var currentPage = Page.HOME
    private val backCallback = if (Build.VERSION.SDK_INT >= 33) {
        OnBackInvokedCallback { showPage(Page.HOME) }
    } else null

    private enum class Page { HOME, KEY, VEHICLE, SIGNAL_LOGS, WAKE_LOGS, KEEP_ALIVE, HELP }
    private enum class BluetoothAction { START_MONITORING, DETECT_CONNECTED_CAR, SCAN_NEARBY, CHOOSE_HOST, CHOOSE_COMPANION }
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
        setContentView(R.layout.activity_main)
        val root = findViewById<View>(R.id.dashboard_root)
        root.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        val title = when (page) {
            Page.HOME -> R.string.app_name
            Page.KEY -> R.string.title_key
            Page.VEHICLE -> R.string.title_vehicle
            Page.SIGNAL_LOGS -> R.string.title_signal_logs
            Page.WAKE_LOGS -> R.string.title_wake_logs
            Page.KEEP_ALIVE -> R.string.title_keep_alive
            Page.HELP -> R.string.title_help
        }
        findViewById<TextView>(R.id.page_title).apply {
            setText(title)
            if (page == Page.HOME) setTextAppearance(R.style.HomePageTitle)
        }
        findViewById<View>(R.id.toolbar).apply {
            layoutParams = layoutParams.apply {
                height = resources.getDimensionPixelSize(if (page == Page.HOME) R.dimen.toolbar_home_height else R.dimen.toolbar_height)
            }
        }
        findViewById<View>(R.id.back_button).apply {
            visibility = if (page == Page.HOME) View.GONE else View.VISIBLE
            setOnClickListener { showPage(Page.HOME) }
        }
        val logPage = page == Page.SIGNAL_LOGS || page == Page.WAKE_LOGS
        findViewById<View>(R.id.page_scroll).visibility = if (logPage) View.GONE else View.VISIBLE
        findViewById<View>(R.id.page_full).visibility = if (logPage) View.VISIBLE else View.GONE
        pageContent = findViewById(if (logPage) R.id.page_full else R.id.page_content)
        val layout = when (page) {
            Page.HOME -> R.layout.page_home
            Page.KEY -> R.layout.page_key
            Page.VEHICLE -> R.layout.page_vehicle
            Page.SIGNAL_LOGS, Page.WAKE_LOGS -> R.layout.page_logs
            Page.KEEP_ALIVE -> R.layout.page_keep_alive
            Page.HELP -> R.layout.page_help
        }
        layoutInflater.inflate(layout, pageContent, true)
        when (page) {
            Page.HOME -> bindHomePage()
            Page.KEY -> bindKeyPage()
            Page.VEHICLE -> bindVehiclePage()
            Page.SIGNAL_LOGS, Page.WAKE_LOGS -> bindLogPage()
            Page.KEEP_ALIVE -> bindKeepAlivePage()
            Page.HELP -> Unit
        }
        refreshUi()
    }

    private fun entry(id: Int, action: (() -> Unit)? = null): DashboardEntry =
        pageContent.findViewById<DashboardEntry>(id).apply {
            if (action != null) {
                isFocusable = true
                setOnClickListener { action() }
            }
        }

    private fun bindHomePage() {
        serviceSwitch = findViewById<DashboardSwitch>(R.id.service_switch).apply {
            setOnClickListener { toggleMonitoring() }
        }
        statusView = entry(R.id.service_entry) { toggleMonitoring() }.subtitle
        keySummaryView = entry(R.id.key_entry) { showPage(Page.KEY) }.subtitle
        vehicleStatusView = entry(R.id.vehicle_entry) { showPage(Page.VEHICLE) }.subtitle
        signalLogView = entry(R.id.signal_entry) { showPage(Page.SIGNAL_LOGS) }.subtitle
        wakeLogView = entry(R.id.wake_entry) { showPage(Page.WAKE_LOGS) }.subtitle
        entry(R.id.keep_alive_entry) { showPage(Page.KEEP_ALIVE) }
        entry(R.id.help_entry) { showPage(Page.HELP) }
    }

    private fun bindKeyPage() {
        addressView = entry(R.id.selected_key_entry).subtitle
        companionEntry = entry(R.id.companion_key_entry) { handleCompanionKey() }
        companionView = companionEntry.subtitle
        entry(R.id.detect_key_entry) { detectConnectedCar() }
        scanButton = entry(R.id.scan_key_entry) {
            if (selectionScanning) {
                stopSelectionScan()
                scanEmptyNotice = false
                updateScanResultsView(force = true)
            } else {
                startSelectionScan()
            }
        }.subtitle
        scanResultsPanel = findViewById(R.id.scan_results_panel)
        scanResultsContainer = findViewById(R.id.scan_results)
        scanResultsSignature = null
        scanEmptyNotice = false
    }

    private fun bindVehiclePage() {
        val bound = Prefs.widgetId(this) != AppWidgetManager.INVALID_APPWIDGET_ID
        if (!bound && Prefs.departureLock(this)) Prefs.setDepartureLock(this, false)
        vehicleDetailView = entry(R.id.state_entry).subtitle
        hostDeviceView = entry(R.id.host_entry) { showHostPicker() }.subtitle
        pauseWakeCheck = findViewById<DashboardSwitch>(R.id.pause_wake_switch).apply {
            isChecked = Prefs.pauseOnUnlock(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                Prefs.setPauseOnUnlock(this@MainActivity, checked)
                AppLog.i(this@MainActivity, "pause wake setting=$checked")
                if (!checked) {
                    WakeState.pausedByUnlock = false
                } else if (WakeState.hostConnected ||
                    WakeState.lockState == LynkCardMonitor.LockState.UNLOCKED
                ) {
                    WakeState.pausedByUnlock = true
                }
                notifyMonitoringService(WakeService.ACTION_RELOAD_PAUSE)
                refreshUi()
            }
        }
        entry(R.id.pause_wake_entry) { pauseWakeCheck.performClick() }
        departureLockCheck = findViewById<DashboardSwitch>(R.id.departure_lock_switch).apply {
            isChecked = bound && Prefs.departureLock(this@MainActivity)
            setOnCheckedChangeListener { _, checked ->
                Prefs.setDepartureLock(this@MainActivity, checked)
            }
        }
        departureLockRow = entry(R.id.departure_lock_entry) { departureLockCheck.performClick() }.also {
            it.visibility = if (bound) View.VISIBLE else View.GONE
        }
        entry(R.id.bind_card_entry) { bindLynkCard() }.visibility = if (bound) View.GONE else View.VISIBLE
        entry(R.id.remove_card_entry) { confirmRemoveLynkCard() }.visibility = if (bound) View.VISIBLE else View.GONE
        val cardView = LynkCardMonitor.hostView(this)
        if (cardView != null) {
            (cardView.parent as? ViewGroup)?.removeView(cardView)
            findViewById<FrameLayout>(R.id.card_preview).apply {
                addView(cardView, FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                ))
                visibility = View.VISIBLE
            }
        }
        shownCardView = cardView
    }

    private fun bindLogPage() {
        val signals = currentPage == Page.SIGNAL_LOGS
        val wakePage = currentPage == Page.WAKE_LOGS
        entry(R.id.manual_wake_entry) {
            WakeLauncher.wake(this, WakeState.WakeTrigger.MANUAL) { _, message ->
                toast(message)
                refreshUi()
            }
        }.visibility = if (wakePage) View.VISIBLE else View.GONE
        logLoadGeneration++
        logLoading = false
        logHasMore = false
        logDisplayedRevision = -1L
        signalLogAdapter = if (signals) SignalLogAdapter(this) else null
        wakeLogAdapter = if (wakePage) WakeLogAdapter(this) { wakeLogDisplay(it) } else null
        logListView = findViewById(R.id.log_list)
        val empty = findViewById<DashboardSection>(R.id.log_empty).apply {
            title.text = getString(R.string.empty_logs)
            body.text = getString(if (signals) R.string.signal_logs_empty_body else R.string.wake_logs_empty_body)
        }
        logListView.emptyView = empty
        logListView.adapter = signalLogAdapter ?: wakeLogAdapter
        logListView.setOnScrollListener(object : AbsListView.OnScrollListener {
            override fun onScrollStateChanged(view: AbsListView, scrollState: Int) = Unit

            override fun onScroll(
                view: AbsListView,
                firstVisibleItem: Int,
                visibleItemCount: Int,
                totalItemCount: Int
            ) {
                if (totalItemCount > 0 && !logLoading && logHasMore &&
                    firstVisibleItem + visibleItemCount >= totalItemCount - LOG_PRELOAD_THRESHOLD
                ) {
                    loadMoreLogs()
                }
            }
        })
    }

    private fun bindKeepAlivePage() {
        accessibilityButton = entry(R.id.accessibility_entry) { openAccessibilitySettings() }.subtitle
        overlayButton = entry(R.id.overlay_entry) { handleOverlayKeepAlive() }.subtitle
        batteryButton = entry(R.id.battery_entry) { handleBatteryOptimization() }.subtitle
        autostartView = entry(R.id.autostart_entry) { showAutostartGuide() }.subtitle
        recentsLockView = entry(R.id.recents_lock_entry) { showRecentsLockGuide() }.subtitle
        tileView = entry(R.id.tile_entry) { showTileGuide() }.subtitle
        hideRecentsCheck = findViewById<DashboardSwitch>(R.id.hide_recents_switch).apply {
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
        entry(R.id.hide_recents_entry) { hideRecentsCheck.performClick() }
        updateKeepAliveUi()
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
        KeyCompanionManager.ensureObserving(this)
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
        if (!Prefs.monitoring(this) || WakeState.running) return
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
        WakeState.pausedByUnlock = false
        WakeState.hostConnected = false
        WakeState.lockState = LynkCardMonitor.LockState.UNKNOWN
    }

    private fun requestStartMonitoring() {
        if (!hasPermissions()) {
            requestBluetoothPermissions(BluetoothAction.START_MONITORING)
            return
        }
        if (noCarSelected()) {
            toast(getString(R.string.select_key_first))
            return
        }
        if (!isBluetoothEnabled()) {
            showBluetoothEnableGuide(BluetoothAction.START_MONITORING)
            return
        }
        Prefs.setMonitoring(this, true)
        try {
            startService(Intent(this, WakeService::class.java))
        } catch (e: Exception) {
            Prefs.setMonitoring(this, false)
            toast(getString(R.string.monitoring_start_failed, e.message ?: e.javaClass.simpleName))
            refreshUi()
            return
        }
        refreshUi()
        showKeepAliveReminder()
    }

    private fun showKeepAliveReminder() {
        val missing = buildList {
            if (!Settings.canDrawOverlays(this@MainActivity)) add(getString(R.string.keep_alive_missing_overlay))
            if (!ignoresBatteryOptimizations()) add(getString(R.string.keep_alive_missing_battery))
            if (!Prefs.autostartConfirmed(this@MainActivity)) add(getString(R.string.keep_alive_missing_autostart))
            if (!Prefs.recentsLockConfirmed(this@MainActivity)) add(getString(R.string.keep_alive_missing_recents_lock))
            if (Prefs.tileAdded(this@MainActivity) != true) {
                add(if (Prefs.tileAdded(this@MainActivity) == false) getString(R.string.keep_alive_missing_tile) else getString(R.string.keep_alive_unchecked_tile))
            }
            if (!Prefs.excludeFromRecents(this@MainActivity)) add(getString(R.string.keep_alive_missing_hide_recents))
        }
        if (missing.isEmpty()) return
        ui.showDialog(
            title = getString(R.string.keep_alive_reminder_title),
            message = getString(R.string.keep_alive_reminder_intro) +
                missing.joinToString("\n") { getString(R.string.keep_alive_missing_item, it) } +
                getString(R.string.keep_alive_reminder_footer),
            positive = DialogAction(getString(R.string.action_open_settings)) { showPage(Page.KEEP_ALIVE) },
            negative = DialogAction(getString(R.string.action_settings_later))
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
        accessibilityButton.text = if (isAccessibilityServiceEnabled()) getString(R.string.accessibility_enabled) else getString(R.string.accessibility_disabled)
        overlayButton.text = if (Settings.canDrawOverlays(this)) getString(R.string.overlay_granted) else getString(R.string.overlay_denied)
        batteryButton.text = if (ignoresBatteryOptimizations()) {
            getString(R.string.battery_exempted)
        } else {
            getString(R.string.battery_not_exempted)
        }
        autostartView.text = if (Prefs.autostartConfirmed(this)) getString(R.string.setting_confirmed) else getString(R.string.setting_unconfirmed)
        recentsLockView.text = if (Prefs.recentsLockConfirmed(this)) getString(R.string.setting_confirmed) else getString(R.string.setting_unconfirmed)
        tileView.text = when (Prefs.tileAdded(this)) {
            true -> getString(R.string.tile_added)
            false -> getString(R.string.tile_not_added)
            null -> getString(R.string.tile_unchecked)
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
                toast(getString(R.string.open_overlay_settings_failed))
            } else {
                openAppDetails()
            }
        }
    }

    private fun handleBatteryOptimization() {
        val powerManager = getSystemService(PowerManager::class.java)
        if (powerManager?.isIgnoringBatteryOptimizations(packageName) == true) {
            ui.showDialog(
                title = getString(R.string.battery_notice_title),
                message = getString(R.string.battery_notice_body),
                positive = DialogAction(getString(R.string.action_open_app_details)) { openAppDetails() },
                negative = DialogAction(getString(R.string.action_ok))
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
                toast(getString(R.string.open_battery_settings_failed))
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
            toast(getString(R.string.open_accessibility_settings_failed))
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
            toast(getString(R.string.open_app_details_failed))
            false
        }
    }

    private fun showAutostartGuide() {
        ui.showDialog(
            title = getString(R.string.title_autostart),
            message = getString(R.string.autostart_guide_body),
            positive = DialogAction(getString(R.string.action_settings)) { openAppDetails() },
            negative = DialogAction(getString(R.string.action_setting_done)) {
                Prefs.setAutostartConfirmed(this, true)
                updateKeepAliveUi()
            },
            neutral = DialogAction(getString(R.string.action_setting_not_done)) {
                Prefs.setAutostartConfirmed(this, false)
                updateKeepAliveUi()
            }
        )
    }

    private fun showRecentsLockGuide() {
        ui.showDialog(
            title = getString(R.string.title_recents_lock),
            message = getString(R.string.recents_lock_guide_body, getString(R.string.app_name)),
            positive = DialogAction(getString(R.string.state_locked)) {
                Prefs.setRecentsLockConfirmed(this, true)
                updateKeepAliveUi()
            },
            negative = DialogAction(getString(R.string.action_recents_not_locked)) {
                Prefs.setRecentsLockConfirmed(this, false)
                updateKeepAliveUi()
            }
        )
    }

    private fun showTileGuide() {
        val appName = getString(R.string.app_name)
        val content = ui.inflate(R.layout.dialog_tile_guide)
        content.findViewById<TextView>(R.id.tile_intro).text = getString(R.string.tile_guide_intro, appName)
        content.findViewById<TextView>(R.id.tile_step_two).text = getString(R.string.tile_guide_step_two, appName)
        content.findViewById<TextView>(R.id.tile_label).text = appName
        ui.showDialog(
            title = getString(R.string.title_tile),
            content = content,
            positive = if (Build.VERSION.SDK_INT >= 33) DialogAction(getString(R.string.action_add_tile)) { requestAddTile() }
                else DialogAction(getString(R.string.action_ok)),
            negative = if (Build.VERSION.SDK_INT >= 33) DialogAction(getString(R.string.action_close)) else null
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
                        toast(getString(R.string.tile_add_success))
                    }
                    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> {
                        Prefs.setTileAdded(this, false)
                        toast(getString(R.string.tile_add_declined))
                    }
                    else -> toast(getString(R.string.tile_add_failed))
                }
                updateKeepAliveUi()
            }
        } catch (_: Exception) {
            toast(getString(R.string.tile_add_failed))
        }
    }

    private fun showEnableHideRecentsDialog() {
        ui.showDialog(
            title = getString(R.string.title_hide_recents),
            message = getString(R.string.hide_recents_confirm_body),
            positive = DialogAction(getString(R.string.action_enable)) {
                Prefs.setExcludeFromRecents(this, true)
                applyExcludeFromRecents()
                updateKeepAliveUi()
            },
            negative = DialogAction(getString(R.string.action_cancel)),
            onDismiss = { updateKeepAliveUi() }
        )
    }

    private fun noCarSelected(): Boolean =
        Prefs.name(this).isEmpty() && Prefs.address(this).isEmpty()

    @SuppressLint("MissingPermission")
    private fun detectConnectedCar() {
        if (!requireBluetooth(BluetoothAction.DETECT_CONNECTED_CAR)) return
        val manager = getSystemService(BluetoothManager::class.java)
        if (manager == null) {
            toast(getString(R.string.bluetooth_unavailable))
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
            0 -> toast(getString(R.string.connected_key_not_found))
            1 -> {
                val entry = matches.entries.first()
                selectKey(entry.key, entry.value)
            }
            else -> toast(getString(R.string.multiple_connected_keys, matches.keys.joinToString(getString(R.string.list_separator))))
        }
    }

    @SuppressLint("MissingPermission")
    private fun startSelectionScan() {
        if (!requireBluetooth(BluetoothAction.SCAN_NEARBY)) return
        val adapter = adapter()
        if (adapter == null) {
            toast(getString(R.string.bluetooth_unavailable))
            return
        }
        val leScanner = try {
            adapter.bluetoothLeScanner
        } catch (e: Exception) {
            null
        }
        if (leScanner == null) {
            toast(getString(R.string.ble_scan_unavailable))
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
                    toast(getString(R.string.ble_scan_failed, errorCode))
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
            toast(getString(R.string.ble_scan_start_failed, e.message ?: e.javaClass.simpleName))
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
        scanResultsPanel.visibility = if (items.isEmpty()) View.GONE else View.VISIBLE
        findViewById<View>(R.id.scan_empty).visibility = if (showEmpty) View.VISIBLE else View.GONE
        if (items.isEmpty()) return
        for ((name, result) in items) {
            val address = try {
                result.device.address
            } catch (_: SecurityException) {
                continue
            }
            val selected = name.equals(selectedName, ignoreCase = true)
            val detail = getString(R.string.scan_result_summary, result.rssi)
            val label = SpannableString("$name $detail").apply {
                val detailStart = name.length + 1
                setSpan(
                    ForegroundColorSpan(getColor(R.color.muted)),
                    detailStart,
                    length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                setSpan(
                    RelativeSizeSpan(resources.getFraction(R.fraction.host_detail_text_scale, 1, 1)),
                    detailStart,
                    length,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            val choice = RadioButton(this, null, 0, R.style.ScanChoice).apply {
                id = View.generateViewId()
                text = label
                isChecked = selected
                setOnClickListener { selectDevice(name, address) }
            }
            scanResultsContainer.addView(
                choice,
                RadioGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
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
        scanEmptyNotice = false
        stopSelectionScan()
        selectKey(name, address)
    }

    /** 选择第一项当前数字钥匙；系统关联只允许手动点击第二项发起。 */
    private fun selectKey(name: String, address: String) {
        Prefs.setName(this, name)
        Prefs.setAddress(this, address)
        AppLog.i(this, "selected digital key updated")
        if (KeyCompanionManager.isAssociated(this) && !KeyCompanionManager.isAssociatedWithSelected(this)) {
            KeyCompanionManager.disassociate(this)
        }
        toast(getString(R.string.key_selected, name))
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
            scanButton.text = getString(R.string.scan_countdown, seconds)
        } else {
            scanButton.text = getString(R.string.scan_idle)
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
                    !active -> getString(R.string.state_stopped)
                    WakeState.pausedByUnlock -> getString(R.string.state_paused)
                    else -> getString(R.string.state_running)
                }
                keySummaryView.text = selectedCarLabel()
                vehicleStatusView.text = lockStateSummaryText()
                signalLogView.text = if (WakeState.lastSeenAt > 0L) {
                    getString(R.string.latest_signal_summary, formatRelativeTime(System.currentTimeMillis() - WakeState.lastSeenAt), WakeState.lastRssi)
                } else getString(R.string.empty_logs)
                wakeLogView.text = if (WakeState.lastWakeAt > 0L) {
                    val result = when (WakeState.lastWakeSuccess) {
                        true -> getString(R.string.result_success)
                        false -> getString(R.string.result_failure)
                        null -> getString(R.string.wake_result_empty)
                    }
                    getString(R.string.latest_wake_summary, formatRelativeTime(System.currentTimeMillis() - WakeState.lastWakeAt), result)
                } else getString(R.string.empty_logs)
            }
            Page.KEY -> {
                addressView.text = selectedCarLabel()
                updateCompanionEntryState()
                companionView.text = companionSummaryText()
                updateScanButtonText()
                updateScanResultsView()
            }
            Page.VEHICLE -> {
                vehicleDetailView.text = lockStateSummaryText()
                if (::hostDeviceView.isInitialized) hostDeviceView.text = hostSummaryText()
                if (::pauseWakeCheck.isInitialized) {
                    val checked = Prefs.pauseOnUnlock(this)
                    if (pauseWakeCheck.isChecked != checked) pauseWakeCheck.isChecked = checked
                }
                val bound = Prefs.widgetId(this) != AppWidgetManager.INVALID_APPWIDGET_ID
                if (!bound && Prefs.departureLock(this)) Prefs.setDepartureLock(this, false)
                departureLockRow?.visibility = if (bound) View.VISIBLE else View.GONE
                if (::departureLockCheck.isInitialized) {
                    val checked = bound && Prefs.departureLock(this)
                    if (departureLockCheck.isChecked != checked) departureLockCheck.isChecked = checked
                }
            }
            Page.SIGNAL_LOGS, Page.WAKE_LOGS -> refreshLogPage()
            Page.KEEP_ALIVE -> Unit
            Page.HELP -> Unit
        }
    }

    private fun hasSelectedKeyName(): Boolean = Prefs.name(this).trim().isNotEmpty()

    private fun updateCompanionEntryState() {
        if (!::companionEntry.isInitialized) return
        val enabled = hasSelectedKeyName()
        companionEntry.isEnabled = enabled
        companionEntry.isClickable = enabled
        companionEntry.isFocusable = enabled
        companionEntry.alpha = if (enabled) 1f else 0.45f
        companionEntry.showArrow(enabled)
    }

    private fun companionSummaryText(): String {
        if (!KeyCompanionManager.isSupported(this)) return getString(R.string.companion_unsupported)
        if (!hasSelectedKeyName()) return getString(R.string.companion_no_key)
        return when {
            KeyCompanionManager.isAssociatedWithSelected(this) ->
                getString(R.string.companion_associated, selectedCarLabel())
            KeyCompanionManager.isAssociating() ->
                getString(R.string.companion_scanning, selectedCarLabel())
            else -> getString(R.string.companion_unassociated)
        }
    }

    private fun handleCompanionKey() {
        if (!hasSelectedKeyName()) {
            toast(getString(R.string.companion_select_key_first))
            return
        }
        if (!KeyCompanionManager.isSupported(this)) {
            ui.showDialog(
                title = getString(R.string.title_companion_key),
                message = getString(R.string.companion_unsupported),
                positive = DialogAction(getString(R.string.action_ok))
            )
            return
        }
        if (KeyCompanionManager.isAssociatedWithSelected(this)) {
            ui.showDialog(
                title = getString(R.string.companion_remove_title),
                message = getString(R.string.companion_remove_body),
                positive = DialogAction(getString(R.string.companion_remove_confirm)) {
                    KeyCompanionManager.disassociate(this)
                    toast(getString(R.string.companion_removed))
                    refreshUi()
                },
                negative = DialogAction(getString(R.string.action_cancel))
            )
            return
        }
        if (KeyCompanionManager.isAssociating()) {
            toast(getString(R.string.companion_associating_toast, selectedCarLabel()))
            return
        }
        if (!requireBluetooth(BluetoothAction.CHOOSE_COMPANION)) return
        ui.showDialog(
            title = getString(R.string.companion_add_title),
            message = getString(R.string.companion_add_body),
            positive = DialogAction(getString(R.string.companion_add_confirm)) { startCompanionAssociate() },
            negative = DialogAction(getString(R.string.action_cancel))
        )
    }

    private fun startCompanionAssociate() {
        if (!hasSelectedKeyName()) {
            toast(getString(R.string.companion_select_key_first))
            return
        }
        if (!requireBluetooth(BluetoothAction.CHOOSE_COMPANION)) return
        if (KeyCompanionManager.isAssociatedWithSelected(this)) {
            KeyCompanionManager.ensureObserving(this)
            refreshUi()
            return
        }
        if (KeyCompanionManager.associateSelected(this, KeyCompanionManager.REQUEST_ASSOCIATE_COMPANION)) {
            toast(getString(R.string.companion_associating_toast, selectedCarLabel()))
        } else {
            toast(getString(R.string.companion_associate_unavailable))
        }
        refreshUi()
    }

    private fun selectedCarLabel(): String = when {
        Prefs.name(this).isNotEmpty() -> Prefs.name(this)
        Prefs.address(this).isNotEmpty() -> getString(R.string.key_selected_unnamed)
        else -> getString(R.string.state_unselected)
    }

    private fun hostSummaryText(): String {
        val name = Prefs.hostName(this)
        val address = Prefs.hostAddress(this)
        if (name.isEmpty() && address.isEmpty()) return getString(R.string.host_unselected)
        val label = name.ifEmpty { getString(R.string.host_selected_unnamed) }
        return if (WakeState.hostConnected) getString(R.string.host_connected_summary, label) else label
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
                getString(R.string.state_host_connected_unlocked)
            } else {
                getString(R.string.state_host_connected)
            }
        }
        if (WakeState.pausedByUnlock || WakeState.lockState == LynkCardMonitor.LockState.UNLOCKED) {
            return getString(R.string.state_unlocked)
        }
        if (WakeState.lockState == LynkCardMonitor.LockState.LOCKED) return getString(R.string.state_locked)
        return getString(R.string.state_unknown)
    }

    @SuppressLint("MissingPermission")
    private fun showHostPicker() {
        if (!requireBluetooth(BluetoothAction.CHOOSE_HOST)) return
        val adapter = adapter()
        if (adapter == null) {
            toast(getString(R.string.bluetooth_unavailable))
            return
        }
        val bonded = try {
            adapter.bondedDevices
        } catch (_: SecurityException) {
            null
        }
        if (bonded == null) {
            toast(getString(R.string.bonded_devices_unavailable))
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
                title = getString(R.string.title_host),
                message = getString(R.string.bonded_devices_empty),
                positive = DialogAction(getString(R.string.action_ok))
            )
            return
        }
        val selectedAddress = Prefs.hostAddress(this)
        val list = RadioGroup(this)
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
            } ?: getString(R.string.device_unnamed)
            val typeLabel = try {
                when (device.type) {
                    BluetoothDevice.DEVICE_TYPE_DUAL -> getString(R.string.device_type_dual)
                    BluetoothDevice.DEVICE_TYPE_CLASSIC -> getString(R.string.device_type_classic)
                    else -> getString(R.string.device_type_bonded)
                }
            } catch (_: SecurityException) {
                getString(R.string.device_type_bonded)
            }
            val selected = address.equals(selectedAddress, ignoreCase = true)
            val choice = RadioButton(this, null, 0, R.style.HostChoice)
            choice.apply {
                id = View.generateViewId()
                text = SpannableString(getString(R.string.host_choice_label, name, typeLabel)).apply {
                    setSpan(ForegroundColorSpan(getColor(R.color.muted)), name.length + 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    setSpan(RelativeSizeSpan(resources.getFraction(R.fraction.host_detail_text_scale, 1, 1)), name.length + 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
                isChecked = selected
                setOnClickListener {
                    ui.dismissDialog()
                    selectHostDevice(name, address)
                }
            }
            list.addView(choice, RadioGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        ui.showDialog(
            title = getString(R.string.title_host),
            content = list,
            positive = DialogAction(getString(R.string.action_cancel)),
            negative = if (selectedAddress.isNotEmpty()) DialogAction(getString(R.string.action_clear_selection)) {
                clearHostDevice()
            } else null
        )
    }

    private fun selectHostDevice(name: String, address: String) {
        Prefs.setHostName(this, name)
        Prefs.setHostAddress(this, address)
        notifyMonitoringService(WakeService.ACTION_RELOAD_HOST)
        toast(getString(R.string.host_selected, name))
        refreshUi()
    }

    private fun clearHostDevice() {
        Prefs.setHostName(this, "")
        Prefs.setHostAddress(this, "")
        notifyMonitoringService(WakeService.ACTION_RELOAD_HOST)
        toast(getString(R.string.host_cleared))
        refreshUi()
    }

    private fun notifyMonitoringService(action: String) {
        if (WakeState.running || Prefs.monitoring(this)) {
            try {
                startService(Intent(this, WakeService::class.java).setAction(action))
            } catch (_: Exception) {
            }
        }
    }

    private fun bindLynkCard() {
        if (pendingWidgetBindId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            toast(getString(R.string.widget_bind_pending))
            return
        }
        val request = try {
            LynkCardMonitor.requestBind(this, REQUEST_BIND_WIDGET)
        } catch (_: Exception) {
            toast(getString(R.string.widget_bind_settings_unavailable))
            null
        }
        if (request == null) {
            toast(getString(R.string.widget_provider_unavailable))
            return
        }
        if (request.needsSystemConfirm) {
            pendingWidgetBindId = request.widgetId
            toast(getString(R.string.widget_bind_allow_prompt))
        } else {
            finishLynkCardBind(request.widgetId)
        }
        refreshUi()
    }

    private fun finishLynkCardBind(widgetId: Int) {
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) return
        LynkCardMonitor.acceptBound(this, widgetId)
        onCardBindingChanged(getString(R.string.widget_bound))
    }

    private fun confirmRemoveLynkCard() {
        ui.showDialog(
            title = getString(R.string.title_remove_card),
            message = getString(R.string.widget_remove_confirm_body),
            positive = DialogAction(getString(R.string.action_remove)) { removeLynkCard() },
            negative = DialogAction(getString(R.string.action_cancel))
        )
    }

    private fun removeLynkCard() {
        Prefs.setDepartureLock(this, false)
        LynkCardMonitor.remove(this)
        onCardBindingChanged(getString(R.string.widget_removed))
    }

    private fun onCardBindingChanged(message: String) {
        WakeState.lockState = LynkCardMonitor.LockState.UNKNOWN
        WakeState.pausedByUnlock = false
        notifyMonitoringService(WakeService.ACTION_RELOAD_CARD)
        toast(message)
        if (currentPage == Page.VEHICLE) showPage(Page.VEHICLE) else refreshUi()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == KeyCompanionManager.REQUEST_ASSOCIATE_COMPANION) {
            KeyCompanionManager.onActivityResult(this, resultCode, data)
            refreshUi()
            return
        }
        if (requestCode != REQUEST_BIND_WIDGET) return
        val id = pendingWidgetBindId
        pendingWidgetBindId = AppWidgetManager.INVALID_APPWIDGET_ID
        if (LynkCardMonitor.completeBind(this, id, resultCode)) {
            finishLynkCardBind(id)
        } else {
            toast(getString(R.string.widget_not_bound))
        }
        refreshUi()
    }

    private fun refreshLogPage() {
        if (currentPage != Page.SIGNAL_LOGS && currentPage != Page.WAKE_LOGS) return
        if (WakeState.logRevision == logDisplayedRevision) return
        if (logAdapterCount() == 0 || isLogListAtTop()) reloadLogs()
    }

    private fun isLogListAtTop(): Boolean {
        if (logListView.childCount == 0) return true
        return logListView.firstVisiblePosition == 0 &&
            logListView.getChildAt(0).top >= logListView.paddingTop
    }

    private fun logAdapterCount(): Int =
        if (currentPage == Page.SIGNAL_LOGS) signalLogAdapter?.count ?: 0 else wakeLogAdapter?.count ?: 0

    private fun reloadLogs() {
        val signals = currentPage == Page.SIGNAL_LOGS
        if (!signals && currentPage != Page.WAKE_LOGS) return
        val generation = ++logLoadGeneration
        logLoading = true
        logHasMore = false
        logDisplayedRevision = WakeState.logRevision
        if (signals) {
            WakeState.loadSignalPage(this, null, LOG_PAGE_SIZE) { rows ->
                if (generation != logLoadGeneration || currentPage != Page.SIGNAL_LOGS) return@loadSignalPage
                signalLogAdapter?.replace(rows)
                logLoading = false
                logHasMore = rows.size >= LOG_PAGE_SIZE
            }
        } else {
            WakeState.loadWakePage(this, null, LOG_PAGE_SIZE) { rows ->
                if (generation != logLoadGeneration || currentPage != Page.WAKE_LOGS) return@loadWakePage
                wakeLogAdapter?.replace(rows)
                logLoading = false
                logHasMore = rows.size >= LOG_PAGE_SIZE
            }
        }
    }

    private fun loadMoreLogs() {
        if (logLoading || !logHasMore) return
        val signals = currentPage == Page.SIGNAL_LOGS
        val beforeId = if (signals) signalLogAdapter?.lastId() else wakeLogAdapter?.lastId()
        if (beforeId == null) return
        val generation = logLoadGeneration
        logLoading = true
        if (signals) {
            WakeState.loadSignalPage(this, beforeId, LOG_PAGE_SIZE) { rows ->
                if (generation != logLoadGeneration || currentPage != Page.SIGNAL_LOGS) return@loadSignalPage
                signalLogAdapter?.append(rows)
                logLoading = false
                logHasMore = rows.size >= LOG_PAGE_SIZE
            }
        } else {
            WakeState.loadWakePage(this, beforeId, LOG_PAGE_SIZE) { rows ->
                if (generation != logLoadGeneration || currentPage != Page.WAKE_LOGS) return@loadWakePage
                wakeLogAdapter?.append(rows)
                logLoading = false
                logHasMore = rows.size >= LOG_PAGE_SIZE
            }
        }
    }

    private fun wakeLogDisplay(log: WakeState.WakeLog): WakeLogDisplay {
        val result = getString(if (log.success) R.string.result_success else R.string.result_failure)
        val title = when {
            log.kind == WakeState.WakeKind.DEPARTURE_LOCK && log.success ->
                getString(R.string.departure_lock_success_title)
            log.kind == WakeState.WakeKind.DEPARTURE_LOCK ->
                getString(R.string.departure_lock_log_title, result)
            else -> getString(R.string.wake_log_title, result)
        }
        val source = getString(when (log.trigger) {
            WakeState.WakeTrigger.SCAN -> R.string.wake_trigger_scan
            WakeState.WakeTrigger.COMPANION -> R.string.wake_trigger_companion
            WakeState.WakeTrigger.MANUAL -> R.string.wake_trigger_manual
        })
        val screen = getString(if (log.screenOn) R.string.screen_on else R.string.screen_off)
        val time = logTimeFormat.format(Date(log.time))
        val summary = listOf(time, source, screen).joinToString(" · ")
        val text = if (log.detail.isBlank()) summary else "$summary\n${log.detail}"
        return WakeLogDisplay(title, text, log.success)
    }

    private fun formatRelativeTime(elapsedMs: Long): String {
        val seconds = (elapsedMs / 1000L).coerceAtLeast(0L)
        return when {
            seconds < 60L -> getString(R.string.time_seconds_ago, seconds)
            seconds < 3600L -> getString(R.string.time_minutes_ago, seconds / 60L)
            seconds < 86400L -> getString(R.string.time_hours_ago, seconds / 3600L)
            else -> getString(R.string.time_days_ago, seconds / 86400L)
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
            toast(getString(R.string.open_bluetooth_settings_failed))
            false
        }
    }

    private fun blePermissions(): Array<String> = arrayOf(
        Manifest.permission.BLUETOOTH_SCAN,
        Manifest.permission.BLUETOOTH_CONNECT
    )

    private fun requireBluetooth(action: BluetoothAction): Boolean {
        if (!hasPermissions()) {
            requestBluetoothPermissions(action)
            return false
        }
        if (!isBluetoothEnabled()) {
            showBluetoothEnableGuide(action)
            return false
        }
        return true
    }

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
            BluetoothAction.CHOOSE_COMPANION -> if (currentPage == Page.KEY) startCompanionAssociate()
            null -> Unit
        }
    }

    private fun showBluetoothPermissionGuide() {
        if (bluetoothPermissionDialog?.isShowing == true || isFinishing || isDestroyed) return
        val needsSettings = bluetoothPermissionSettingsRequired
        bluetoothPermissionDialog = ui.showDialog(
            title = getString(R.string.bluetooth_permission_title),
            message = if (needsSettings) {
                getString(R.string.bluetooth_permission_settings_body)
            } else {
                getString(R.string.bluetooth_permission_request_body)
            },
            positive = DialogAction(if (needsSettings) getString(R.string.action_settings) else getString(R.string.action_grant)) {
                if (needsSettings) {
                    waitingForBluetoothSettings = openAppDetails()
                    if (!waitingForBluetoothSettings) showBluetoothPermissionGuide()
                } else {
                    requestBluetoothPermissions()
                }
            },
            negative = DialogAction(getString(R.string.action_exit)) {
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
            title = getString(R.string.bluetooth_enable_title),
            message = getString(R.string.bluetooth_enable_body),
            positive = DialogAction(getString(R.string.action_settings)) {
                rememberBluetoothAction(action)
                waitingForBluetoothEnable = openBluetoothSettings()
                if (!waitingForBluetoothEnable) rememberBluetoothAction(null)
            },
            negative = DialogAction(getString(R.string.action_cancel))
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

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    companion object {
        const val ACTION_START_MONITORING = "io.github.zcteo.lynkwake.action.START_MONITORING"
        const val EXTRA_START_REQUEST_ID = "io.github.zcteo.lynkwake.extra.START_REQUEST_ID"
        private const val REQ_PERMISSIONS = 100
        private const val REQUEST_BIND_WIDGET = 4101
        private const val SELECTION_SCAN_MS = 10_000L
        private const val LOG_PAGE_SIZE = 50
        private const val LOG_PRELOAD_THRESHOLD = 5
        private val VEHICLE_NAME = Regex("^Lynk&CoVehicle[0-9]+$", RegexOption.IGNORE_CASE)
    }
}
