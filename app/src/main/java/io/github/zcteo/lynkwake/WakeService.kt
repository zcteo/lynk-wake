package io.github.zcteo.lynkwake

import android.Manifest
import android.annotation.SuppressLint
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock

/**
 * Minimal background detector: watches the selected car name/address over BLE and wakes
 * the official Lynk & Co digital-key service. It never connects to the car itself.
 */
class WakeService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private var scanner: BluetoothLeScanner? = null
    private var scanCallback: ScanCallback? = null
    private var scanning = false
    private var pauseUntil = 0L
    private var lastWakeElapsed = Long.MIN_VALUE
    private var receiverRegistered = false

    private val resumeScan = object : Runnable {
        override fun run() {
            if (!WakeState.running) return
            val remaining = pauseUntil - SystemClock.elapsedRealtime()
            if (remaining > 0L) {
                handler.postDelayed(this, remaining)
            } else {
                WakeState.status = "等待车机信号"
                startScan()
            }
        }
    }

    private val btStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                BluetoothAdapter.STATE_ON -> {
                    WakeState.status = "等待车机信号"
                    scheduleScan()
                }
                BluetoothAdapter.STATE_OFF -> {
                    stopScan()
                    WakeState.status = "蓝牙已关闭"
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        WakeState.load(this)
        val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(btStateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(btStateReceiver, filter)
        }
        receiverRegistered = true
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            Prefs.setMonitoring(this, false)
            stopSelf()
            return START_NOT_STICKY
        }

        // 系统（START_STICKY）重建服务时 intent 为 null：只有上次是运行中才自动恢复
        if (intent == null && Prefs.monitoringState(this) != true) {
            WakeState.status = "未开启后台检测"
            stopSelf()
            return START_NOT_STICKY
        }

        if (Prefs.name(this).isEmpty() && Prefs.address(this).isEmpty()) {
            Prefs.setMonitoring(this, false)
            WakeState.status = "未选择车机"
            stopSelf()
            return START_NOT_STICKY
        }

        Prefs.setMonitoring(this, true)
        WakeState.running = true
        KeepAliveOverlay.sync(this)
        if (!scanning) {
            WakeState.status = "等待车机信号"
            scheduleScan()
        }
        return START_STICKY
    }

    private fun scheduleScan() {
        if (!WakeState.running || scanning) return
        if (Prefs.name(this).isEmpty() && Prefs.address(this).isEmpty()) return
        val remaining = pauseUntil - SystemClock.elapsedRealtime()
        if (remaining > 0L) {
            handler.removeCallbacks(resumeScan)
            handler.postDelayed(resumeScan, remaining)
            return
        }
        startScan()
    }

    @SuppressLint("MissingPermission")
    private fun startScan() {
        if (scanning) return
        val name = Prefs.name(this)
        val address = Prefs.address(this)
        if (name.isEmpty() && address.isEmpty()) return
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED
            || checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            Prefs.setMonitoring(this, false)
            WakeState.status = "缺少蓝牙权限"
            stopSelf()
            return
        }
        val manager = getSystemService(BluetoothManager::class.java)
        val adapter = manager?.adapter
        if (adapter == null || !adapter.isEnabled) {
            WakeState.status = "蓝牙未开启"
            return
        }

        val leScanner = try {
            adapter.bluetoothLeScanner
        } catch (e: Exception) {
            null
        }
        if (leScanner == null) {
            WakeState.status = "BLE 扫描不可用，5 秒后重试"
            handler.postDelayed({ if (WakeState.running) scheduleScan() }, 5_000L)
            return
        }

        val filters = ArrayList<ScanFilter>()
        if (name.isNotEmpty()) {
            filters.add(ScanFilter.Builder().setDeviceName(name).build())
        }
        if (address.isNotEmpty()) {
            filters.add(ScanFilter.Builder().setDeviceAddress(address).build())
        }
        if (filters.isEmpty()) return
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_BALANCED)
            .setReportDelay(0L)
            .build()

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                handler.post { onVehicleSeen(result) }
            }

            override fun onScanFailed(errorCode: Int) {
                handler.post {
                    scanning = false
                    scanner = null
                    scanCallback = null
                    WakeState.scanning = false
                    WakeState.status = "扫描失败（$errorCode），5 秒后重试"
                    handler.postDelayed({ if (WakeState.running) scheduleScan() }, 5_000L)
                }
            }
        }

        try {
            leScanner.startScan(filters, settings, callback)
            scanner = leScanner
            scanCallback = callback
            scanning = true
            WakeState.scanning = true
            WakeState.status = "等待车机信号"
        } catch (e: Exception) {
            WakeState.status = "启动扫描失败：${e.message ?: e.javaClass.simpleName}"
            handler.postDelayed({ if (WakeState.running) scheduleScan() }, 5_000L)
        }
    }

    private fun onVehicleSeen(result: ScanResult) {
        if (!WakeState.running || !scanning) return
        val savedName = Prefs.name(this)
        val advertised = result.scanRecord?.deviceName
        if (savedName.isNotEmpty() && !advertised.isNullOrBlank()
            && !advertised.equals(savedName, ignoreCase = true)
        ) {
            return
        }
        try {
            val currentAddress = result.device.address
            if (!currentAddress.equals(Prefs.address(this), ignoreCase = true)) {
                Prefs.setAddress(this, currentAddress)
            }
        } catch (_: SecurityException) {
        }
        val now = SystemClock.elapsedRealtime()
        val wallNow = System.currentTimeMillis()
        WakeState.lastSeenAt = wallNow
        WakeState.lastRssi = result.rssi
        WakeState.addSignalLog(this, wallNow, result.rssi)

        if (lastWakeElapsed != Long.MIN_VALUE && now - lastWakeElapsed < WAKE_COOLDOWN_MS) {
            WakeState.status = "已发现车机 ${result.rssi} dBm"
            return
        }

        lastWakeElapsed = now
        wakeOfficialApp()
        pauseUntil = now + WAKE_COOLDOWN_MS
        stopScan()
        WakeState.status = "已唤醒领克 App，暂停扫描 ${WAKE_COOLDOWN_MS / 1000} 秒"
        handler.removeCallbacks(resumeScan)
        handler.postDelayed(resumeScan, WAKE_COOLDOWN_MS)
    }

    private fun wakeOfficialApp() {
        WakeLauncher.wake(this, "自动")
    }

    @SuppressLint("MissingPermission")
    private fun stopScan() {
        val oldScanner = scanner
        val oldCallback = scanCallback
        scanner = null
        scanCallback = null
        scanning = false
        WakeState.scanning = false
        if (oldScanner != null && oldCallback != null) {
            try {
                oldScanner.stopScan(oldCallback)
            } catch (_: Exception) {
            }
        }
        handler.removeCallbacks(resumeScan)
    }

    override fun onDestroy() {
        KeepAliveOverlay.detach()
        stopScan()
        handler.removeCallbacksAndMessages(null)
        if (receiverRegistered) {
            try {
                unregisterReceiver(btStateReceiver)
            } catch (_: Exception) {
            }
            receiverRegistered = false
        }
        WakeState.running = false
        WakeState.scanning = false
        WakeState.status = "已停止"
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "io.github.zcteo.lynkwake.STOP"
        private const val WAKE_COOLDOWN_MS = 120_000L
    }
}
