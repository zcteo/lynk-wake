package io.github.zcteo.lynkwake

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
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
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.accessibility.AccessibilityManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var addressView: TextView
    private lateinit var statusView: TextView
    private lateinit var wakeOutcomeView: TextView
    private lateinit var detailView: TextView
    private lateinit var signalLogView: TextView
    private lateinit var wakeLogView: TextView
    private lateinit var bluetoothView: TextView
    private lateinit var deviceList: LinearLayout
    private lateinit var scanButton: Button
    private lateinit var toggleButton: Button
    private lateinit var accessibilityButton: Button
    private lateinit var overlayButton: Button
    private lateinit var batteryButton: Button
    private lateinit var hideRecentsCheck: CheckBox

    private var updatingKeepAliveUi = false
    private var lastRestoreAt = 0L
    private var scanner: BluetoothLeScanner? = null
    private var scanCallback: ScanCallback? = null
    private var selectionScanning = false
    private val found = LinkedHashMap<String, ScanResult>()

    private val refreshRunnable = object : Runnable {
        override fun run() {
            refreshUi()
            handler.postDelayed(this, 500L)
        }
    }

    private val selectionTimeout = Runnable {
        if (selectionScanning) {
            stopSelectionScan()
            if (groupedDevices().isEmpty()) {
                toast("未发现 Lynk&CoVehicle 设备，请靠近车机或先在领克 App 连接钥匙")
            } else {
                toast("扫描结束")
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WakeState.load(this)
        window.setDecorFitsSystemWindows(false)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.WHITE)
            isFillViewport = true
            setOnApplyWindowInsetsListener { view, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(16), dp(20), dp(24))
        }
        scroll.addView(
            root,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        setContentView(scroll)

        root.addView(textView("领克唤醒", 24f, Color.BLACK, true))
        root.addView(
            textView(
                "检测到车机蓝牙信号后，唤醒领克 App 自己完成接近解锁/远离上锁。\n本应用只负责探测和唤醒，不做车控。",
                13f,
                Color.GRAY
            ).apply { setPadding(0, dp(6), 0, dp(8)) }
        )
        root.addView(
            textView(
                "车机数字钥匙的蓝牙名通常为 Lynk&CoVehicle 加数字，例如 Lynk&CoVehicle123；经典蓝牙 LYNK&CO 是车机主机，不是数字钥匙。\nOPPO/ColorOS 若唤醒被系统拦截，请在手机系统设置的「关联启动」页面打开「领克」。",
                12f,
                Color.GRAY
            ).apply { setPadding(0, 0, 0, dp(12)) }
        )

        addressView = textView("当前车机：未选择", 15f, Color.BLACK, true)
        root.addView(addressView)

        val detectButton = primaryButton("检测已连接车机（推荐）") { detectConnectedCar() }
        root.addView(detectButton, matchWidth().apply { topMargin = dp(10) })

        scanButton = primaryButton("扫描附近车机（10 秒）") {
            if (selectionScanning) stopSelectionScan() else startSelectionScan()
        }
        root.addView(scanButton, matchWidth().apply { topMargin = dp(6) })

        deviceList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(deviceList, matchWidth().apply { topMargin = dp(6) })

        toggleButton = primaryButton("开始后台检测") { toggleMonitoring() }
        root.addView(toggleButton, matchWidth().apply { topMargin = dp(14) })

        val manualWakeButton = primaryButton("手动唤醒领克 App（测试）") {
            WakeLauncher.wake(this, "手动") { _, message ->
                toast(message)
                refreshUi()
            }
        }
        root.addView(manualWakeButton, matchWidth().apply { topMargin = dp(6) })

        statusView = textView("未启动", 15f, Color.parseColor("#1F6FEB"), true)
        root.addView(statusView, matchWidth().apply { topMargin = dp(14) })

        wakeOutcomeView = textView("唤醒结果：暂无", 15f, Color.DKGRAY, true)
        root.addView(wakeOutcomeView, matchWidth().apply { topMargin = dp(6) })

        detailView = textView("", 14f, Color.DKGRAY)
        root.addView(detailView, matchWidth().apply { topMargin = dp(6) })

        signalLogView = logRowView { showSignalLogs() }
        root.addView(signalLogView, matchWidth())
        wakeLogView = logRowView { showWakeLogs() }
        root.addView(wakeLogView, matchWidth())
        bluetoothView = textView("", 14f, Color.DKGRAY)
        root.addView(bluetoothView, matchWidth().apply { topMargin = dp(2) })

        root.addView(
            textView("保活设置", 16f, Color.BLACK, true)
                .apply { setPadding(0, dp(16), 0, 0) }
        )
        root.addView(
            textView(
                "建议依次设置：最近任务锁定、允许自启动、忽略电池优化、普通悬浮窗保活（备用）。可选开启无障碍保活，开启后会改用无障碍悬浮窗，不显示系统悬浮窗提示；无障碍不读取屏幕内容。",
                12f,
                Color.GRAY
            ).apply { setPadding(0, dp(4), 0, dp(4)) }
        )

        accessibilityButton = primaryButton("无障碍保活（可选）：未开启") {
            openAccessibilitySettings()
        }
        root.addView(accessibilityButton, matchWidth().apply { topMargin = dp(6) })

        overlayButton = primaryButton("普通悬浮窗保活（备用）：未授权（点击授权）") {
            handleOverlayKeepAlive()
        }
        root.addView(overlayButton, matchWidth().apply { topMargin = dp(6) })

        batteryButton = primaryButton("忽略电池优化：未开启（点击设置）") {
            handleBatteryOptimization()
        }
        root.addView(batteryButton, matchWidth().apply { topMargin = dp(6) })

        root.addView(
            primaryButton("允许自启动（打开应用详情）") { openAppDetails() },
            matchWidth().apply { topMargin = dp(6) }
        )
        root.addView(
            primaryButton("最近任务锁定（查看方法）") { showRecentsLockGuide() },
            matchWidth().apply { topMargin = dp(6) }
        )

        hideRecentsCheck = CheckBox(this).apply {
            text = "在最近任务隐藏本应用"
            textSize = 15f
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
        root.addView(hideRecentsCheck, matchWidth().apply { topMargin = dp(10) })
        root.addView(
            textView(
                "建议先在最近任务中锁定本应用，再开启隐藏；隐藏后可能无法再锁定卡片。",
                11f,
                Color.GRAY
            )
        )
    }

    override fun onResume() {
        super.onResume()
        handler.removeCallbacks(refreshRunnable)
        handler.post(refreshRunnable)
        applyExcludeFromRecents()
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
        stopSelectionScan()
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
            Prefs.setMonitoring(this, false)
            KeepAliveOverlay.detach()
            stopService(Intent(this, WakeService::class.java))
            WakeState.running = false
            WakeState.scanning = false
            WakeState.status = "已停止"
            refreshUi()
            return
        }
        if (!hasPermissions()) {
            requestPermissions(requestPermissionsList(), REQ_PERMISSIONS)
            return
        }
        if (noCarSelected()) {
            toast("请先选择车机")
            return
        }
        if (!isBluetoothEnabled()) {
            toast("请先打开蓝牙")
            return
        }
        Prefs.setMonitoring(this, true)
        try {
            startService(Intent(this, WakeService::class.java))
            WakeState.status = "正在启动"
        } catch (e: Exception) {
            Prefs.setMonitoring(this, false)
            toast("启动失败：${e.message ?: e.javaClass.simpleName}")
        }
        refreshUi()
    }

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
        if (!::accessibilityButton.isInitialized ||
            !::overlayButton.isInitialized ||
            !::batteryButton.isInitialized
        ) return
        accessibilityButton.text = if (isAccessibilityServiceEnabled()) {
            "无障碍保活（可选）：已开启"
        } else {
            "无障碍保活（可选）：未开启"
        }
        overlayButton.text = if (Settings.canDrawOverlays(this)) {
            "普通悬浮窗保活（备用）：已授权"
        } else {
            "普通悬浮窗保活（备用）：未授权（点击授权）"
        }
        val powerManager = getSystemService(PowerManager::class.java)
        val ignoringBattery =
            powerManager?.isIgnoringBatteryOptimizations(packageName) == true
        batteryButton.text = if (ignoringBattery) {
            "忽略电池优化：已开启"
        } else {
            "忽略电池优化：未开启（点击设置）"
        }
        updatingKeepAliveUi = true
        hideRecentsCheck.isChecked = Prefs.excludeFromRecents(this)
        updatingKeepAliveUi = false
    }

    private fun handleOverlayKeepAlive() {
        if (Settings.canDrawOverlays(this)) {
            if (WakeState.running || Prefs.monitoring(this)) {
                KeepAliveOverlay.sync(this)
                if (isAccessibilityServiceEnabled()) {
                    toast("已开启无障碍保活，普通悬浮窗作为备用")
                } else {
                    toast("悬浮窗保活已开启")
                }
            } else {
                toast("已授权，开启后台检测后生效")
            }
            return
        }
        try {
            startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
            )
        } catch (e: Exception) {
            openAppDetails()
        }
    }

    private fun handleBatteryOptimization() {
        val powerManager = getSystemService(PowerManager::class.java)
        if (powerManager?.isIgnoringBatteryOptimizations(packageName) == true) {
            toast("已忽略电池优化")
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

    private fun openAppDetails() {
        try {
            startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:$packageName")
                )
            )
        } catch (e: Exception) {
            toast("无法打开应用详情")
        }
    }

    private fun showRecentsLockGuide() {
        AlertDialog.Builder(this)
            .setTitle("最近任务锁定")
            .setMessage(
                "1. 打开最近任务界面（多任务键或从底部上滑悬停）\n" +
                    "2. 找到「领克唤醒」卡片\n" +
                    "3. 长按卡片或点卡片菜单，选择「锁定」\n\n" +
                    "不同 ColorOS 版本入口略有差异。建议先锁定卡片，再开启「在最近任务隐藏」。"
            )
            .setPositiveButton("知道了", null)
            .show()
    }

    private fun showEnableHideRecentsDialog() {
        AlertDialog.Builder(this)
            .setTitle("在最近任务隐藏")
            .setMessage(
                "隐藏后卡片不会出现在最近任务里。部分系统隐藏后无法再对卡片锁定，" +
                    "建议先在最近任务锁定本应用，再开启隐藏。\n\n确定开启吗？"
            )
            .setPositiveButton("开启") { _, _ ->
                Prefs.setExcludeFromRecents(this, true)
                applyExcludeFromRecents()
                updateKeepAliveUi()
            }
            .setNegativeButton("取消") { _, _ ->
                updateKeepAliveUi()
            }
            .setOnCancelListener {
                updateKeepAliveUi()
            }
            .show()
    }

    private fun noCarSelected(): Boolean =
        Prefs.name(this).isEmpty() && Prefs.address(this).isEmpty()

    @SuppressLint("MissingPermission")
    private fun detectConnectedCar() {
        if (!hasPermissions()) {
            requestPermissions(requestPermissionsList(), REQ_PERMISSIONS)
            return
        }
        if (!isBluetoothEnabled()) {
            toast("请先打开蓝牙")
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
            0 -> toast("未发现已连接的领克车机。请先打开领克 App 连接本车钥匙，再回来点击检测。")
            1 -> {
                val entry = matches.entries.first()
                Prefs.setName(this, entry.key)
                Prefs.setAddress(this, entry.value)
                toast("已选择 ${entry.key}")
                refreshUi()
            }
            else -> toast("检测到多台领克车机：${matches.keys.joinToString("、")}，请只连接本车钥匙后重试。")
        }
    }

    @SuppressLint("MissingPermission")
    private fun startSelectionScan() {
        if (!hasPermissions()) {
            requestPermissions(requestPermissionsList(), REQ_PERMISSIONS)
            return
        }
        if (!isBluetoothEnabled()) {
            toast("请先打开蓝牙")
            openBluetoothSettings()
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
        deviceList.removeAllViews()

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
                    renderDevices()
                }
            }

            override fun onScanFailed(errorCode: Int) {
                handler.post {
                    toast("扫描失败（$errorCode）")
                    stopSelectionScan()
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
        scanButton.text = "停止扫描"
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

    private fun renderDevices() {
        deviceList.removeAllViews()
        val selectedName = Prefs.name(this)
        val items = groupedDevices()
        if (items.isEmpty()) {
            deviceList.addView(
                textView(
                    "暂未发现 Lynk&CoVehicle 设备。请靠近车机，或在领克 App 连接钥匙后点“检测已连接车机”。",
                    13f,
                    Color.GRAY
                )
            )
            return
        }
        for ((name, result) in items) {
            val address = try {
                result.device.address
            } catch (e: SecurityException) {
                continue
            }
            val marker = if (name.equals(selectedName, ignoreCase = true)) "✓ " else ""
            val button = Button(this).apply {
                text = "$marker$name  ${result.rssi} dBm"
                isAllCaps = false
                textSize = 14f
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(8), dp(12), dp(8))
                setOnClickListener { selectDevice(name, address) }
            }
            deviceList.addView(button, matchWidth().apply { topMargin = dp(4) })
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
        if (oldScanner != null && oldCallback != null) {
            try {
                oldScanner.stopScan(oldCallback)
            } catch (_: Exception) {
            }
        }
        if (::scanButton.isInitialized) {
            scanButton.text = "扫描附近车机（10 秒）"
        }
    }

    private fun refreshUi() {
        val name = Prefs.name(this)
        val address = Prefs.address(this)
        addressView.text = when {
            name.isNotEmpty() && address.isNotEmpty() ->
                "当前车机：$name"
            address.isNotEmpty() -> "当前车机：$address"
            else -> "当前车机：未选择"
        }

        val active = WakeState.running || Prefs.monitoring(this)
        toggleButton.text = if (active) "停止后台检测" else "开始后台检测"
        statusView.text = WakeState.status.ifEmpty { "未启动" }

        when (WakeState.lastWakeSuccess) {
            true -> {
                wakeOutcomeView.text = "唤醒结果：成功"
                wakeOutcomeView.setTextColor(Color.parseColor("#1A7F37"))
            }
            false -> {
                wakeOutcomeView.text = "唤醒结果：失败"
                wakeOutcomeView.setTextColor(Color.parseColor("#C62828"))
            }
            null -> {
                wakeOutcomeView.text = "唤醒结果：暂无"
                wakeOutcomeView.setTextColor(Color.DKGRAY)
            }
        }

        detailView.text = "后台检测：${if (WakeState.running) "运行中" else "已停止"}"

        signalLogView.text = if (WakeState.lastSeenAt > 0L) {
            val ago = formatRelativeTime(System.currentTimeMillis() - WakeState.lastSeenAt)
            "最近车机信号：$ago（${WakeState.lastRssi} dBm）›"
        } else {
            "最近车机信号：暂无 ›"
        }

        wakeLogView.text = if (WakeState.lastWakeAt > 0L) {
            val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
                .format(Date(WakeState.lastWakeAt))
            "最近唤醒：$time · ${WakeState.lastWakeResult.ifEmpty { "无结果" }} ›"
        } else {
            "最近唤醒：暂无 ›"
        }

        bluetoothView.text = "蓝牙：${if (isBluetoothEnabled()) "已开启" else "未开启"}"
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

    private fun showSignalLogs() {
        val logs = WakeState.signalLogs()
        val format = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault())
        val message = if (logs.isEmpty()) {
            "暂无记录"
        } else {
            logs.asReversed().joinToString("\n") {
                "${format.format(Date(it.time))}  ${it.rssi} dBm"
            }
        }
        AlertDialog.Builder(this)
            .setTitle("最近车机信号日志（${logs.size}）")
            .setMessage(message)
            .setPositiveButton("关闭", null)
            .show()
    }

    private fun showWakeLogs() {
        val logs = WakeState.wakeLogs()
        val format = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault())
        val message = if (logs.isEmpty()) {
            "暂无记录"
        } else {
            logs.asReversed().joinToString("\n") {
                "${format.format(Date(it.time))}  ${it.result}"
            }
        }
        AlertDialog.Builder(this)
            .setTitle("最近唤醒日志（${logs.size}）")
            .setMessage(message)
            .setPositiveButton("关闭", null)
            .show()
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

    private fun openBluetoothSettings() {
        try {
            startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        } catch (e: Exception) {
            toast("无法打开蓝牙设置")
        }
    }

    private fun blePermissions(): Array<String> = arrayOf(
        Manifest.permission.BLUETOOTH_SCAN,
        Manifest.permission.BLUETOOTH_CONNECT
    )

    private fun requestPermissionsList(): Array<String> = blePermissions()

    private fun hasPermissions(): Boolean = blePermissions().all {
        checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_PERMISSIONS) {
            if (hasPermissions()) {
                refreshUi()
                maybeRestoreMonitoring()
            } else {
                toast("需要蓝牙权限")
            }
        }
    }

    private fun logRowView(onClick: () -> Unit): TextView =
        textView("", 14f, Color.parseColor("#1F6FEB")).apply {
            setPadding(0, dp(6), 0, dp(6))
            setOnClickListener { onClick() }
        }

    private fun textView(
        text: String,
        size: Float,
        color: Int,
        bold: Boolean = false
    ): TextView = TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setLineSpacing(0f, 1.15f)
    }

    private fun primaryButton(label: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            isAllCaps = false
            textSize = 16f
            minHeight = dp(48)
            setOnClickListener { onClick() }
        }

    private fun matchWidth(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    companion object {
        private const val REQ_PERMISSIONS = 100
        private const val SELECTION_SCAN_MS = 10_000L
        private val VEHICLE_NAME = Regex("^Lynk&CoVehicle[0-9]+$", RegexOption.IGNORE_CASE)
    }
}
