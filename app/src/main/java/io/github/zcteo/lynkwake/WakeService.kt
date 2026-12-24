package io.github.zcteo.lynkwake

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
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
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log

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
    private var inForeground = false
    private var cardSubscribed = false
    private val cardListener: (LynkCardMonitor.LockState) -> Unit = { state -> onCardLockState(state) }
    // 主机蓝牙连接与卡片解锁任一成立时暂停唤醒，其中主机连接优先级更高。
    private var cardPausedForUnlock = false
    private var hostConnected = false
    private val pausedForUnlock: Boolean get() = hostConnected || cardPausedForUnlock
    private var scanStartedWall = 0L
    private var unlockPauseStartedWall = 0L

    private val resumeScan = object : Runnable {
        override fun run() {
            if (!WakeState.running) return
            val remaining = pauseUntil - SystemClock.elapsedRealtime()
            if (remaining > 0L) {
                handler.postDelayed(this, remaining)
            } else {
                WakeState.status = if (pausedForUnlock) "车辆已解锁，暂停唤醒" else "等待车机信号"
                syncForegroundState()
                startScan()
            }
        }
    }

    private val signalLostCheck = object : Runnable {
        override fun run() {
            if (!WakeState.running || !pausedForUnlock || !scanning) return
            // 主机蓝牙已连接时视为已解锁，不因 BLE 信号消失恢复唤醒。
            if (hostConnected) return
            val now = System.currentTimeMillis()
            val last = maxOf(WakeState.lastSeenAt, scanStartedWall, unlockPauseStartedWall)
            val elapsed = now - last
            if (elapsed >= UNLOCK_SIGNAL_LOST_MS) {
                cardPausedForUnlock = false
                unlockPauseStartedWall = 0L
                WakeState.pausedByUnlock = false
                WakeState.status = "车机信号消失，恢复自动唤醒"
            } else {
                handler.postDelayed(this, UNLOCK_SIGNAL_LOST_MS - elapsed)
            }
        }
    }

    private fun scheduleSignalLostCheck() {
        if (hostConnected || !pausedForUnlock || !scanning) return
        val now = System.currentTimeMillis()
        val last = maxOf(WakeState.lastSeenAt, scanStartedWall, unlockPauseStartedWall)
        val remaining = (UNLOCK_SIGNAL_LOST_MS - (now - last)).coerceAtLeast(0L)
        handler.removeCallbacks(signalLostCheck)
        handler.postDelayed(signalLostCheck, remaining)
    }

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                        BluetoothAdapter.STATE_ON -> {
                            WakeState.status = if (pausedForUnlock) "车辆已解锁，暂停唤醒" else "等待车机信号"
                            scheduleScan()
                            refreshHostConnectionFromProfiles()
                        }
                        BluetoothAdapter.STATE_OFF -> {
                            stopScan()
                            hostConnected = false
                            WakeState.hostConnected = false
                            WakeState.pausedByUnlock = cardPausedForUnlock
                            WakeState.status = "蓝牙已关闭"
                        }
                    }
                }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_SCREEN_OFF -> {
                    syncForegroundState()
                }
                BluetoothDevice.ACTION_ACL_CONNECTED -> handleHostAclChanged(intent, true)
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> handleHostAclChanged(intent, false)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        WakeState.load(this)
        val filter = IntentFilter().apply {
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // 蓝牙 ACL/状态广播由独立的 com.android.bluetooth 进程发送（不是 system_server），
            // Android 14+ 下仅 RECEIVER_EXPORTED 能收到；这些均为受保护的系统广播，第三方无法伪造。
            registerReceiver(systemReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            registerReceiver(systemReceiver, filter)
        }
        receiverRegistered = true
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_RELOAD_CARD) {
            if (WakeState.running) {
                reloadCardSession()
                return START_STICKY
            }
            if (Prefs.monitoringState(this) != true) return START_NOT_STICKY
            // 服务已停止但记录仍为运行中：继续走正常启动流程。
        }
        if (intent?.action == ACTION_RELOAD_HOST) {
            if (WakeState.running) {
                reloadHostSession()
                return START_STICKY
            }
            if (Prefs.monitoringState(this) != true) return START_NOT_STICKY
            // 服务已停止但记录仍为运行中：继续走正常启动流程。
        }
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
        startCardSession()
        KeepAliveOverlay.sync(this)
        syncForegroundState()
        if (!scanning) {
            WakeState.status = if (pausedForUnlock) "车辆已解锁，暂停唤醒" else "等待车机信号"
            scheduleScan()
        }
        refreshHostConnectionFromProfiles()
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
            scanStartedWall = System.currentTimeMillis()
            WakeState.status = if (pausedForUnlock) "车辆已解锁，暂停唤醒" else "等待车机信号"
            if (pausedForUnlock) scheduleSignalLostCheck()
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

        if (pausedForUnlock) {
            WakeState.status = "车辆已解锁，暂停唤醒"
            scheduleSignalLostCheck()
            return
        }

        if (lastWakeElapsed != Long.MIN_VALUE && now - lastWakeElapsed < WAKE_COOLDOWN_MS) {
            WakeState.status = "已发现车机 ${result.rssi} dBm"
            return
        }

        lastWakeElapsed = now
        pauseUntil = now + WAKE_COOLDOWN_MS
        stopScan()
        WakeState.status = "正在唤醒领克 App"
        handler.removeCallbacks(resumeScan)
        handler.postDelayed(resumeScan, WAKE_COOLDOWN_MS)
        if (LynkCardMonitor.currentState == LynkCardMonitor.LockState.UNLOCKED) {
            cardPausedForUnlock = true
            unlockPauseStartedWall = System.currentTimeMillis()
            WakeState.pausedByUnlock = pausedForUnlock
        }
        wakeOfficialApp(0)
    }

    private fun wakeOfficialApp(retryCount: Int) {
        if (!WakeState.running) return
        val diagnostics = "WakeService：${if (inForeground) "前台服务" else "普通后台服务"}"
        WakeLauncher.wake(this, "自动", diagnostics) { success, _ ->
            if (!WakeState.running) return@wake
            if (success) {
                WakeState.status = if (pausedForUnlock) {
                    "已唤醒领克 App，车辆已解锁，暂停唤醒"
                } else {
                    "已唤醒领克 App，暂停扫描 ${WAKE_COOLDOWN_MS / 1000} 秒"
                }
            } else if (retryCount < WAKE_MAX_RETRIES) {
                WakeState.status = "唤醒失败，${WAKE_RETRY_DELAY_MS / 1000} 秒后重试"
                handler.postDelayed({ wakeOfficialApp(retryCount + 1) }, WAKE_RETRY_DELAY_MS)
            } else {
                WakeState.status = "唤醒失败，暂停扫描 ${WAKE_COOLDOWN_MS / 1000} 秒"
            }
        }
    }

    /**
     * 息屏时临时提升为前台服务，避免系统把后台应用的 BLE 扫描降级到
     * SCAN_MODE_SCREEN_OFF（512ms/10240ms）；亮屏后立即撤销。
     */
    private fun syncForegroundState() {
        val interactive = getSystemService(PowerManager::class.java)?.isInteractive ?: true
        if (interactive) {
            demoteForeground()
        } else {
            promoteForeground()
        }
    }

    private fun promoteForeground() {
        if (inForeground) return
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN)
                != PackageManager.PERMISSION_GRANTED ||
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        try {
            ensureForegroundChannel()
            startForeground(
                FOREGROUND_NOTIFICATION_ID,
                buildForegroundNotification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
            inForeground = true
        } catch (e: Exception) {
            // 后台启动 FGS 受限（Android 12+/15+ 或厂商拦截）时退回普通 Service 继续扫描
            Log.w(TAG, "息屏前台服务提升失败，继续后台扫描", e)
        }
    }

    private fun demoteForeground() {
        if (!inForeground) return
        try {
            stopForeground(Service.STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
        }
        inForeground = false
    }

    private fun ensureForegroundChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(FOREGROUND_CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            FOREGROUND_CHANNEL_ID,
            "息屏扫描",
            NotificationManager.IMPORTANCE_MIN
        ).apply {
            description = "仅在息屏时临时启用，用于保持车机广播扫描频率"
            setShowBadge(false)
            enableVibration(false)
            setSound(null, null)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildForegroundNotification(): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Builder(this, FOREGROUND_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("领克唤醒")
            .setContentText("息屏扫描中")
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()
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
        handler.removeCallbacks(signalLostCheck)
    }

    override fun onDestroy() {
        if (cardSubscribed) {
            LynkCardMonitor.unsubscribe(cardListener)
            cardSubscribed = false
        }
        cardPausedForUnlock = false
        hostConnected = false
        unlockPauseStartedWall = 0L
        WakeState.pausedByUnlock = false
        WakeState.hostConnected = false
        WakeState.lockState = LynkCardMonitor.LockState.UNKNOWN
        demoteForeground()
        KeepAliveOverlay.detach()
        stopScan()
        handler.removeCallbacksAndMessages(null)
        if (receiverRegistered) {
            try {
                unregisterReceiver(systemReceiver)
            } catch (_: Exception) {
            }
            receiverRegistered = false
        }
        WakeState.running = false
        WakeState.scanning = false
        WakeState.status = "已停止"
        super.onDestroy()
    }

    private fun startCardSession() {
        if (cardSubscribed) return
        cardSubscribed = true
        LynkCardMonitor.subscribe(this, cardListener)
    }

    private fun reloadCardSession() {
        cardPausedForUnlock = false
        unlockPauseStartedWall = if (hostConnected) System.currentTimeMillis() else 0L
        WakeState.pausedByUnlock = hostConnected
        if (hostConnected) WakeState.status = "车辆已解锁，暂停唤醒"
        // 绑定/移除已释放旧 Host；订阅时复用界面刚挂载的新视图，避免界面留在旧卡片上。
        cardSubscribed = true
        LynkCardMonitor.subscribe(this, cardListener)
    }

    private fun reloadHostSession() {
        refreshHostConnectionFromProfiles()
    }

    private fun onHostConnectionChanged(connected: Boolean) {
        if (hostConnected == connected) return
        hostConnected = connected
        WakeState.hostConnected = connected
        Log.i(TAG, "host connected=$connected")
        if (connected) {
            // 主机蓝牙连接优先于卡片锁态：即使卡片未及时更新为已解锁也暂停唤醒。
            WakeState.pausedByUnlock = true
            WakeState.status = "车辆已解锁，暂停唤醒"
        } else if (cardPausedForUnlock) {
            // 主机断开后仍以卡片解锁为准，重新开始信号消失计时。
            unlockPauseStartedWall = System.currentTimeMillis()
            WakeState.pausedByUnlock = true
            WakeState.status = "车辆已解锁，暂停唤醒"
            if (scanning) scheduleSignalLostCheck()
        } else {
            unlockPauseStartedWall = 0L
            WakeState.pausedByUnlock = false
            handler.removeCallbacks(signalLostCheck)
            WakeState.status = "车机主机已断开，恢复自动唤醒"
        }
    }

    private fun handleHostAclChanged(intent: Intent, connected: Boolean) {
        if (!WakeState.running) return
        val host = Prefs.hostAddress(this)
        if (host.isEmpty()) return
        val device = deviceFromIntent(intent) ?: return
        val address = try {
            device.address
        } catch (_: SecurityException) {
            return
        }
        val type = try {
            device.type
        } catch (_: SecurityException) {
            return
        }
        // 只接受经典/双模主机；纯 LE 设备是数字钥匙，不是车机主机。
        if (type == BluetoothDevice.DEVICE_TYPE_LE) return
        if (!address.equals(host, ignoreCase = true)) return
        onHostConnectionChanged(connected)
    }

    private fun deviceFromIntent(intent: Intent): BluetoothDevice? = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        }
    } catch (_: Exception) {
        null
    }

    /**
     * 启动/重载时查询已选主机是否已通过经典蓝牙 profile 连接。
     * Android 17 上 BluetoothManager.getConnectedDevices(HEADSET/A2DP) 会报
     * IllegalArgumentException（Profile not supported），因此改用 profile proxy 查询。
     */
    @SuppressLint("MissingPermission")
    private fun refreshHostConnectionFromProfiles() {
        val host = Prefs.hostAddress(this)
        if (host.isEmpty()) {
            onHostConnectionChanged(false)
            return
        }
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            return
        }
        val manager = getSystemService(BluetoothManager::class.java)
        val adapter = manager?.adapter ?: return
        val enabled = try {
            adapter.isEnabled
        } catch (_: SecurityException) {
            false
        }
        if (!enabled) return
        queryHostProfile(adapter, BluetoothProfile.HEADSET, host) { matched ->
            if (matched) {
                onHostConnectionChanged(true)
            } else {
                queryHostProfile(adapter, BluetoothProfile.A2DP, host) { matchedA2dp ->
                    onHostConnectionChanged(matchedA2dp)
                }
            }
        }
    }

    private fun queryHostProfile(
        adapter: BluetoothAdapter,
        profile: Int,
        host: String,
        onResult: (Boolean) -> Unit
    ) {
        var finished = false
        val listener = object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profileType: Int, proxy: BluetoothProfile?) {
                if (finished) return
                finished = true
                var matched = false
                try {
                    val devices = proxy?.connectedDevices.orEmpty()
                    matched = devices.any { device ->
                        try {
                            device.address.equals(host, ignoreCase = true)
                        } catch (_: SecurityException) {
                            false
                        }
                    }
                    Log.i(TAG, "host profile=$profileType count=${devices.size} matched=$matched")
                } catch (e: Exception) {
                    Log.w(TAG, "host profile=$profileType query failed: ${e.javaClass.simpleName}")
                }
                try {
                    adapter.closeProfileProxy(profileType, proxy)
                } catch (_: Exception) {
                }
                onResult(matched)
            }

            override fun onServiceDisconnected(profileType: Int) {
                if (finished) return
                finished = true
                onResult(false)
            }
        }
        val ok = try {
            adapter.getProfileProxy(this, listener, profile)
        } catch (e: Exception) {
            Log.w(TAG, "host profile=$profile proxy failed: ${e.javaClass.simpleName}")
            false
        }
        if (!ok) {
            finished = true
            onResult(false)
        }
    }

    private fun onCardLockState(state: LynkCardMonitor.LockState) {
        WakeState.lockState = state
        when (state) {
            LynkCardMonitor.LockState.UNLOCKED -> {
                if (!cardPausedForUnlock) {
                    cardPausedForUnlock = true
                    if (!hostConnected) unlockPauseStartedWall = System.currentTimeMillis()
                }
                WakeState.pausedByUnlock = true
                WakeState.status = "车辆已解锁，暂停唤醒"
                if (scanning) scheduleSignalLostCheck()
            }
            LynkCardMonitor.LockState.LOCKED -> {
                val wasPaused = pausedForUnlock
                cardPausedForUnlock = false
                if (hostConnected) {
                    // 主机蓝牙仍连接时保持暂停，优先级高于卡片锁态。
                    WakeState.pausedByUnlock = true
                } else {
                    unlockPauseStartedWall = 0L
                    WakeState.pausedByUnlock = false
                    handler.removeCallbacks(signalLostCheck)
                    if (wasPaused) WakeState.status = "车辆已锁定，恢复自动唤醒"
                }
            }
            LynkCardMonitor.LockState.UNKNOWN -> Unit
        }
    }

    companion object {
        const val ACTION_STOP = "io.github.zcteo.lynkwake.STOP"
        const val ACTION_RELOAD_CARD = "io.github.zcteo.lynkwake.RELOAD_CARD"
        const val ACTION_RELOAD_HOST = "io.github.zcteo.lynkwake.RELOAD_HOST"
        private const val TAG = "LynkWake"
        private const val WAKE_COOLDOWN_MS = 120_000L
        private const val UNLOCK_SIGNAL_LOST_MS = 60_000L
        private const val WAKE_RETRY_DELAY_MS = 1_000L
        private const val WAKE_MAX_RETRIES = 5
        private const val FOREGROUND_NOTIFICATION_ID = 1001
        private const val FOREGROUND_CHANNEL_ID = "lynk_wake_screen_off"
    }
}