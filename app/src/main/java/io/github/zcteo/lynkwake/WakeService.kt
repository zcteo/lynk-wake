package io.github.zcteo.lynkwake

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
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
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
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
                updateNotification()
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
                    updateNotification()
                    scheduleScan()
                }
                BluetoothAdapter.STATE_OFF -> {
                    stopScan()
                    WakeState.status = "蓝牙已关闭"
                    updateNotification()
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createChannel()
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

        try {
            startForeground(
                NOTICE_ID,
                buildNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
        } catch (e: Exception) {
            Prefs.setMonitoring(this, false)
            WakeState.status = "前台服务启动失败：${e.message ?: e.javaClass.simpleName}"
            stopSelf()
            return START_NOT_STICKY
        }

        Prefs.setMonitoring(this, true)
        WakeState.running = true
        if (!scanning) {
            WakeState.status = "等待车机信号"
            updateNotification()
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
            updateNotification()
            stopSelf()
            return
        }
        val manager = getSystemService(BluetoothManager::class.java)
        val adapter = manager?.adapter
        if (adapter == null || !adapter.isEnabled) {
            WakeState.status = "蓝牙未开启"
            updateNotification()
            return
        }

        val leScanner = try {
            adapter.bluetoothLeScanner
        } catch (e: Exception) {
            null
        }
        if (leScanner == null) {
            WakeState.status = "BLE 扫描不可用，5 秒后重试"
            updateNotification()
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
                    updateNotification()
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
            updateNotification()
        } catch (e: Exception) {
            WakeState.status = "启动扫描失败：${e.message ?: e.javaClass.simpleName}"
            updateNotification()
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
        WakeState.lastSeenAt = System.currentTimeMillis()
        WakeState.lastRssi = result.rssi

        if (lastWakeElapsed != Long.MIN_VALUE && now - lastWakeElapsed < WAKE_COOLDOWN_MS) {
            WakeState.status = "已发现车机 ${result.rssi} dBm"
            updateNotification()
            return
        }

        lastWakeElapsed = now
        wakeOfficialApp()
        pauseUntil = now + WAKE_COOLDOWN_MS
        stopScan()
        WakeState.status = "已唤醒领克 App，暂停扫描 ${WAKE_COOLDOWN_MS / 1000} 秒"
        updateNotification()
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

    private fun createChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "领克唤醒监测",
            NotificationManager.IMPORTANCE_LOW
        )
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, WakeService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopAction = Notification.Action.Builder(
            Icon.createWithResource(this, R.drawable.ic_notification),
            "停止",
            stop
        ).build()

        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("领克唤醒")
            .setContentText(WakeState.status.ifEmpty { "等待车机信号" })
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(stopAction)
            .build()
    }

    private fun updateNotification() {
        if (!WakeState.running) return
        try {
            getSystemService(NotificationManager::class.java)?.notify(NOTICE_ID, buildNotification())
        } catch (_: Exception) {
        }
    }

    override fun onDestroy() {
        stopScan()
        handler.removeCallbacksAndMessages(null)
        if (receiverRegistered) {
            try {
                unregisterReceiver(btStateReceiver)
            } catch (_: Exception) {
            }
            receiverRegistered = false
        }
        Prefs.setMonitoring(this, false)
        WakeState.running = false
        WakeState.scanning = false
        WakeState.status = "已停止"
        super.onDestroy()
    }

    companion object {
        const val ACTION_STOP = "io.github.zcteo.lynkwake.STOP"
        private const val CHANNEL_ID = "lynk_wake"
        private const val NOTICE_ID = 1001
        private const val WAKE_COOLDOWN_MS = 120_000L
    }
}
