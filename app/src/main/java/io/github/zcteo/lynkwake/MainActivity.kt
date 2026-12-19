package io.github.zcteo.lynkwake

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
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
    private lateinit var deviceList: LinearLayout
    private lateinit var scanButton: Button
    private lateinit var toggleButton: Button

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

        val bluetoothButton = primaryButton("打开蓝牙设置") { openBluetoothSettings() }
        root.addView(bluetoothButton, matchWidth().apply { topMargin = dp(14) })
    }

    override fun onResume() {
        super.onResume()
        handler.removeCallbacks(refreshRunnable)
        handler.post(refreshRunnable)
        maybeRestoreMonitoring()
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
        if (!Prefs.monitoring(this) || WakeState.running) return
        if (!hasPermissions() || noCarSelected()) return
        if (!isBluetoothEnabled()) return
        try {
            startForegroundService(Intent(this, WakeService::class.java))
        } catch (e: Exception) {
            Prefs.setMonitoring(this, false)
        }
    }

    private fun toggleMonitoring() {
        if (WakeState.running || Prefs.monitoring(this)) {
            Prefs.setMonitoring(this, false)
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
            startForegroundService(Intent(this, WakeService::class.java))
            WakeState.status = "正在启动"
        } catch (e: Exception) {
            Prefs.setMonitoring(this, false)
            toast("启动失败：${e.message ?: e.javaClass.simpleName}")
        }
        refreshUi()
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
                toast("已选择 ${entry.key}（尾号 ${entry.value.takeLast(5)}）")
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
                text = "$marker$name\n${address.takeLast(5)} · ${result.rssi} dBm"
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
        toast("已选择 $name（尾号 ${address.takeLast(5)}）")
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
                "当前车机：$name · 尾号 ${address.takeLast(5)}"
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

        val lines = ArrayList<String>()
        lines.add("后台检测：${if (WakeState.running) "运行中" else "已停止"}")
        if (WakeState.lastSeenAt > 0L) {
            val seconds = ((System.currentTimeMillis() - WakeState.lastSeenAt) / 1000L)
                .coerceAtLeast(0L)
            lines.add("最近车机信号：${seconds} 秒前（${WakeState.lastRssi} dBm）")
        } else {
            lines.add("最近车机信号：暂无")
        }
        if (WakeState.lastWakeAt > 0L) {
            val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
                .format(Date(WakeState.lastWakeAt))
            lines.add("最近唤醒：$time · ${WakeState.lastWakeResult.ifEmpty { "无结果" }}")
        } else {
            lines.add("最近唤醒：暂无")
        }
        lines.add("蓝牙：${if (isBluetoothEnabled()) "已开启" else "未开启"}")
        detailView.text = lines.joinToString("\n")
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

    private fun requestPermissionsList(): Array<String> {
        val permissions = blePermissions().toMutableList()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        return permissions.toTypedArray()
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
        if (requestCode == REQ_PERMISSIONS) {
            if (hasPermissions()) {
                refreshUi()
                maybeRestoreMonitoring()
            } else {
                toast("需要蓝牙权限")
            }
        }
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
