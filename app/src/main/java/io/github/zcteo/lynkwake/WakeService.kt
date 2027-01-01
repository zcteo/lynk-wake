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

/**
 * Minimal background detector: watches the selected car name/address over BLE and wakes
 * the official Lynk & Co digital-key service. It never connects to the car itself.
 */
class WakeService : Service() {

    private val handler = Handler(Looper.getMainLooper())
    private var scanner: BluetoothLeScanner? = null
    private var scanPendingIntent: PendingIntent? = null
    private var scanResultReceiverRegistered = false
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
    private var hostStatusKnown = false
    private val pausedForUnlock: Boolean
        get() = Prefs.pauseOnUnlock(this) && (hostConnected || cardPausedForUnlock)
    private var scanStartedWall = 0L
    private var unlockPauseStartedWall = 0L
    // 解锁暂停后至少见到过一次数字钥匙广播，才会把后续“信号消失”视为离车。
    private var pausedSignalSeen = false
    private var departureLockInFlight = false

    private fun logI(message: String) = AppLog.i(this, message)
    private fun logW(message: String) = AppLog.w(this, message)
    private fun logW(message: String, throwable: Throwable) = AppLog.w(this, message, throwable)

    private val resumeScan = object : Runnable {
        override fun run() {
            if (!WakeState.running) return
            val remaining = pauseUntil - SystemClock.elapsedRealtime()
            if (remaining > 0L) {
                handler.postDelayed(this, remaining)
            } else {
                syncForegroundState()
                startScan()
            }
        }
    }

    private val scanRefresh = object : Runnable {
        override fun run() {
            if (!WakeState.running || !scanning) return
            logI("scan refresh")
            refreshScan()
        }
    }

    private val signalLostCheck = object : Runnable {
        override fun run() {
            if (!WakeState.running || !pausedForUnlock) return
            // 主机蓝牙已连接时视为已解锁，不因 BLE 信号消失恢复唤醒。
            if (hostConnected) return
            if (!hostStatusKnown) return
            if (departureLockEligible()) {
                val now = System.currentTimeMillis()
                val deadline = departureLostDeadline()
                if (deadline == null) {
                    // 严格模式：系统关联已建立时等待其 disappeared，不再只凭 BLE 超时锁车。
                    return
                }
                if (now >= deadline) {
                    onUnlockSignalLost()
                } else {
                    handler.postDelayed(this, deadline - now)
                }
                return
            }
            if (!scanning) return
            val now = System.currentTimeMillis()
            val last = maxOf(WakeState.lastSeenAt, WakeState.companionSeenAt, scanStartedWall, unlockPauseStartedWall)
            val elapsed = now - last
            if (elapsed >= UNLOCK_SIGNAL_LOST_MS) {
                onUnlockSignalLost()
            } else {
                handler.postDelayed(this, UNLOCK_SIGNAL_LOST_MS - elapsed)
            }
        }
    }

    private fun scheduleSignalLostCheck() {
        if (hostConnected || !pausedForUnlock || !hostStatusKnown) return
        handler.removeCallbacks(signalLostCheck)
        if (departureLockEligible()) {
            val deadline = departureLostDeadline() ?: return
            val remaining = (deadline - System.currentTimeMillis()).coerceAtLeast(0L)
            handler.postDelayed(signalLostCheck, remaining)
            return
        }
        if (!scanning) return
        val now = System.currentTimeMillis()
        val last = maxOf(WakeState.lastSeenAt, WakeState.companionSeenAt, scanStartedWall, unlockPauseStartedWall)
        val remaining = (UNLOCK_SIGNAL_LOST_MS - (now - last)).coerceAtLeast(0L)
        handler.postDelayed(signalLostCheck, remaining)
    }

    private fun departureLockEligible(): Boolean =
        Prefs.pauseOnUnlock(this) &&
            Prefs.departureLock(this) &&
            pausedSignalSeen &&
            !departureLockInFlight &&
            hostStatusKnown &&
            !hostConnected &&
            LynkCardMonitor.currentState == LynkCardMonitor.LockState.UNLOCKED

    /**
     * 自动锁车严格模式：
     * - 系统关联已建立且观察正常：必须收到其 BLE disappeared 事件，并在之后 10 秒内没有任何出现信号；
     * - 系统关联未建立/观察不可用：退回应用 BLE 扫描 10 秒无广播的原有判定。
     * 返回 null 表示暂时没有消失证据，等待系统关联消失事件或后续出现事件。
     */
    private fun departureLostDeadline(): Long? {
        if (!departureLockEligible()) return null
        val presenceAt = maxOf(WakeState.lastSeenAt, WakeState.companionSeenAt)
        if (KeyCompanionManager.isObserving(this)) {
            val lostAt = WakeState.companionLostAt
            if (lostAt <= presenceAt || lostAt <= 0L) return null
            val now = System.currentTimeMillis()
            if (now - lostAt > COMPANION_LOST_FRESH_MS) {
                logI("departure lock ignored: stale companion lost event")
                return null
            }
            return maxOf(presenceAt, lostAt) + DEPARTURE_SIGNAL_LOST_MS
        }
        if (!scanning) return null
        val base = maxOf(WakeState.lastSeenAt, scanStartedWall, unlockPauseStartedWall)
        return base + DEPARTURE_SIGNAL_LOST_MS
    }

    /** 进入解锁暂停时，若系统关联最后状态仍是在场，或刚消失不久，继承“已见过信号”。 */
    private fun inheritCompanionEvidence() {
        if (!KeyCompanionManager.isAssociated(this)) return
        val now = System.currentTimeMillis()
        val present = WakeState.companionPresent()
        val lostAt = WakeState.companionLostAt
        val recentLost = WakeState.companionSeenAt > 0L && lostAt > WakeState.companionSeenAt &&
            lostAt > 0L && now - lostAt <= COMPANION_LOST_FRESH_MS
        if (present || recentLost) {
            pausedSignalSeen = true
            logI("departure lock: inherited companion evidence present=$present recentLost=$recentLost")
        }
    }

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)) {
                        BluetoothAdapter.STATE_ON -> {
                            logI("bluetooth on")
                            scheduleScan()
                            refreshHostConnectionFromProfiles()
                        }
                        BluetoothAdapter.STATE_OFF -> {
                            logI("bluetooth off")
                            stopScan()
                            hostConnected = false
                            pausedSignalSeen = false
                            handler.removeCallbacks(signalLostCheck)
                            WakeState.hostConnected = false
                            WakeState.pausedByUnlock = pausedForUnlock
                        }
                    }
                }
                Intent.ACTION_SCREEN_ON, Intent.ACTION_SCREEN_OFF -> {
                    logI(if (intent.action == Intent.ACTION_SCREEN_ON) "screen on" else "screen off")
                    syncForegroundState()
                }
                BluetoothDevice.ACTION_ACL_CONNECTED -> handleHostAclChanged(intent, true)
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> handleHostAclChanged(intent, false)
            }
        }
    }

    /**
     * PendingIntent 扫描的结果/错误回调。ColorOS 息屏时会挂起回调式的 BLE 扫描
     * （即使已提升前台服务），但 PendingIntent 方式的扫描在息屏时仍保持活跃，
     * 因此扫描改由系统托管，命中后通过该广播回调。
     */
    private val scanResultReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != ACTION_SCAN_RESULT) return
            val error = intent.getIntExtra(BluetoothLeScanner.EXTRA_ERROR_CODE, -1)
            if (error != -1) {
                logW("scan error=$error")
                scanning = false
                scanner = null
                scanPendingIntent = null
                handler.postDelayed({ if (WakeState.running) scheduleScan() }, 5_000L)
                return
            }
            val results = extractScanResults(intent) ?: return
            for (result in results) {
                handler.post { onVehicleSeen(result) }
            }
        }
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun registerScanResultReceiver() {
        val scanResultFilter = IntentFilter(ACTION_SCAN_RESULT)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // PendingIntent 由系统蓝牙扫描服务触发，最终按本应用身份投递广播，NOT_EXPORTED 即可接收。
            registerReceiver(scanResultReceiver, scanResultFilter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            // Android 13 以下没有导出标志概念，动态注册的接收器默认对同应用/系统可见。
            registerReceiver(scanResultReceiver, scanResultFilter)
        }
        scanResultReceiverRegistered = true
    }

    override fun onCreate() {
        super.onCreate()
        WakeState.load(this)
        registerScanResultReceiver()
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
        val action = intent?.action
        logI("service command action=${action ?: "null"}")
        if (action == ACTION_COMPANION_SEEN) {
            if (WakeState.running) onCompanionSeen() else logI("companion seen ignored: service not running")
            return START_STICKY
        }
        if (action == ACTION_COMPANION_CHANGED) {
            if (!WakeState.running) return START_NOT_STICKY
            scheduleSignalLostCheck()
            return START_STICKY
        }
        if (action == ACTION_COMPANION_LOST) {
            if (WakeState.running) {
                onCompanionLost()
                return START_STICKY
            }
            if (!Prefs.monitoring(this) || !Prefs.pauseOnUnlock(this) || !Prefs.departureLock(this)) {
                logI("companion lost ignored: monitoring/pause wake/departure lock off")
                return START_NOT_STICKY
            }
        }
        if (action == ACTION_RELOAD_CARD || action == ACTION_RELOAD_HOST ||
            action == ACTION_RELOAD_PAUSE
        ) {
            if (WakeState.running) {
                when (action) {
                    ACTION_RELOAD_CARD -> reloadCardSession()
                    ACTION_RELOAD_HOST -> refreshHostConnectionFromProfiles()
                    ACTION_RELOAD_PAUSE -> reloadPauseSetting()
                }
                return START_STICKY
            }
            if (!Prefs.monitoring(this)) return START_NOT_STICKY
            // 服务已停止但记录仍为运行中：继续走正常启动流程。
        }
        // 系统（START_STICKY）重建服务时 intent 为 null：只有上次是运行中才自动恢复
        if (intent == null && !Prefs.monitoring(this)) {
            logI("service stop: monitoring not set")
            stopSelf()
            return START_NOT_STICKY
        }

        if (Prefs.name(this).isEmpty() && Prefs.address(this).isEmpty()) {
            logI("service stop: no car selected")
            Prefs.setMonitoring(this, false)
            stopSelf()
            return START_NOT_STICKY
        }

        Prefs.setMonitoring(this, true)
        WakeState.running = true
        logI("service started")
        KeyCompanionManager.ensureObserving(this)
        startCardSession()
        KeepAliveOverlay.sync(this)
        syncForegroundState()
        scheduleScan()
        refreshHostConnectionFromProfiles()
        if (action == ACTION_RELOAD_PAUSE) reloadPauseSetting()
        if (action == ACTION_COMPANION_LOST) onCompanionLost()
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
            logW("scan start skipped: missing bluetooth permission")
            Prefs.setMonitoring(this, false)
            stopSelf()
            return
        }
        val manager = getSystemService(BluetoothManager::class.java)
        val adapter = manager?.adapter
        if (adapter == null || !adapter.isEnabled) {
            logI("scan start skipped: bluetooth off")
            return
        }

        val leScanner = try {
            adapter.bluetoothLeScanner
        } catch (e: Exception) {
            null
        }
        if (leScanner == null) {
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
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setReportDelay(0L)
            .build()

        val pendingIntent = PendingIntent.getBroadcast(
            this,
            0,
            Intent(ACTION_SCAN_RESULT).setPackage(packageName),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        )
        try {
            // 进程被杀后系统可能仍保留上一次的 PendingIntent 扫描，先清掉避免重复或残留。
            leScanner.stopScan(pendingIntent)
        } catch (_: Exception) {
        }
        try {
            val code = leScanner.startScan(filters, settings, pendingIntent)
            if (code != 0) {
                logW("scan start failed code=$code")
                handler.postDelayed({ if (WakeState.running) scheduleScan() }, 5_000L)
                return
            }
            scanner = leScanner
            scanPendingIntent = pendingIntent
            scanning = true
            scanStartedWall = System.currentTimeMillis()
            if (pausedForUnlock) scheduleSignalLostCheck()
            handler.removeCallbacks(scanRefresh)
            handler.postDelayed(scanRefresh, SCAN_REFRESH_MS)
            logI("scan started")
        } catch (e: Exception) {
            logW("scan start exception: ${e.javaClass.simpleName}")
            handler.postDelayed({ if (WakeState.running) scheduleScan() }, 5_000L)
        }
    }

    /**
     * 周期重启扫描：长时间不重启会被系统标记 scan timeout 并强制降级（dumpsys 的 Forced），
     * 重启可重置超时并顺带刷新 RPA 地址过滤，且不改变信号消失检测的基准时间。
     */
    @SuppressLint("MissingPermission")
    private fun refreshScan() {
        val keepStartedWall = scanStartedWall
        val oldScanner = scanner
        val oldPendingIntent = scanPendingIntent
        scanner = null
        scanPendingIntent = null
        scanning = false
        if (oldScanner != null && oldPendingIntent != null) {
            try {
                oldScanner.stopScan(oldPendingIntent)
            } catch (_: Exception) {
            }
        }
        handler.removeCallbacks(scanRefresh)
        startScan()
        if (scanning) {
            if (keepStartedWall > 0L) scanStartedWall = keepStartedWall
            if (pausedForUnlock) scheduleSignalLostCheck()
        }
    }

    @Suppress("DEPRECATION")
    private fun extractScanResults(intent: Intent): List<ScanResult>? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayListExtra(BluetoothLeScanner.EXTRA_LIST_SCAN_RESULT, ScanResult::class.java)
        } else {
            intent.getParcelableArrayListExtra<ScanResult>(BluetoothLeScanner.EXTRA_LIST_SCAN_RESULT)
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
            pausedSignalSeen = true
            scheduleSignalLostCheck()
            return
        }

        if (lastWakeElapsed != Long.MIN_VALUE && now - lastWakeElapsed < WakeState.WAKE_COOLDOWN_MS) {
            logI("scan wake skipped: cooldown")
            return
        }
        if (WakeState.lastWakeAt > 0L && wallNow - WakeState.lastWakeAt < WakeState.WAKE_COOLDOWN_MS) {
            logI("scan wake skipped: cooldown")
            return
        }

        lastWakeElapsed = now
        pauseUntil = now + WakeState.WAKE_COOLDOWN_MS
        logI("wake triggered source=scan rssi=${result.rssi}")
        stopScan()
        handler.removeCallbacks(resumeScan)
        handler.postDelayed(resumeScan, WakeState.WAKE_COOLDOWN_MS)
        if (LynkCardMonitor.currentState == LynkCardMonitor.LockState.UNLOCKED) {
            cardPausedForUnlock = true
            pausedSignalSeen = false
            unlockPauseStartedWall = System.currentTimeMillis()
            WakeState.pausedByUnlock = pausedForUnlock
            inheritCompanionEvidence()
            scheduleSignalLostCheck()
        }
        wakeOfficialApp(0, R.string.wake_source_auto_scan)
    }

    /** CompanionDeviceManager 报设备出现：与扫描命中走同一套暂停/冷却/唤醒逻辑。 */
    private fun onCompanionSeen() {
        if (!WakeState.running) return
        val wallNow = System.currentTimeMillis()
        if (pausedForUnlock) {
            pausedSignalSeen = true
            logI("companion seen while paused")
            scheduleSignalLostCheck()
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (lastWakeElapsed != Long.MIN_VALUE && now - lastWakeElapsed < WakeState.WAKE_COOLDOWN_MS) {
            logI("companion wake skipped: cooldown")
            return
        }
        if (WakeState.lastWakeAt > 0L && wallNow - WakeState.lastWakeAt < WakeState.WAKE_COOLDOWN_MS) {
            logI("companion wake skipped: cooldown")
            return
        }
        lastWakeElapsed = now
        pauseUntil = now + WakeState.WAKE_COOLDOWN_MS
        logI("wake triggered source=companion")
        stopScan()
        handler.removeCallbacks(resumeScan)
        handler.postDelayed(resumeScan, WakeState.WAKE_COOLDOWN_MS)
        if (LynkCardMonitor.currentState == LynkCardMonitor.LockState.UNLOCKED) {
            cardPausedForUnlock = true
            pausedSignalSeen = false
            unlockPauseStartedWall = wallNow
            WakeState.pausedByUnlock = pausedForUnlock
            inheritCompanionEvidence()
            scheduleSignalLostCheck()
        }
        wakeOfficialApp(0, R.string.wake_source_companion)
    }

    private fun onCompanionLost() {
        if (!WakeState.running) return
        logI("companion disappeared handling paused=$pausedForUnlock scanning=$scanning")
        if (!pausedForUnlock) return
        scheduleSignalLostCheck()
    }

    private fun wakeOfficialApp(retryCount: Int, sourceRes: Int) {
        if (!WakeState.running) return
        val diagnostics = getString(R.string.wake_service_diagnostic,
            getString(if (inForeground) R.string.service_foreground else R.string.service_background))
        WakeLauncher.wake(this, getString(sourceRes), diagnostics) { success, _ ->
            if (!WakeState.running) return@wake
            if (!success && retryCount < WAKE_MAX_RETRIES) {
                logW("wake failed source=${getString(sourceRes)} retry ${retryCount + 1}")
                handler.postDelayed({ wakeOfficialApp(retryCount + 1, sourceRes) }, WAKE_RETRY_DELAY_MS)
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
            logI("FGS promoted")
        } catch (e: Exception) {
            // 后台启动 FGS 受限（Android 12+/15+ 或厂商拦截）时退回普通 Service 继续扫描
            logW("息屏前台服务提升失败，继续后台扫描", e)
        }
    }

    private fun demoteForeground() {
        if (!inForeground) return
        try {
            stopForeground(Service.STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
        }
        inForeground = false
        logI("FGS demoted")
    }

    private fun ensureForegroundChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(FOREGROUND_CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            FOREGROUND_CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_MIN
        ).apply {
            description = getString(R.string.notification_channel_description)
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
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.notification_scanning))
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .build()
    }

    @SuppressLint("MissingPermission")
    private fun stopScan() {
        if (scanning) logI("scan stopped")
        val oldScanner = scanner
        val oldPendingIntent = scanPendingIntent
        scanner = null
        scanPendingIntent = null
        scanning = false
        if (oldScanner != null && oldPendingIntent != null) {
            try {
                oldScanner.stopScan(oldPendingIntent)
            } catch (_: Exception) {
            }
        }
        handler.removeCallbacks(resumeScan)
        handler.removeCallbacks(scanRefresh)
        // 不在这里移除 signalLostCheck：系统关联消失后的自动锁车计时不能因扫描停止而丢失。
    }

    override fun onDestroy() {
        logI("service destroy")
        if (cardSubscribed) {
            LynkCardMonitor.unsubscribe(cardListener)
            cardSubscribed = false
        }
        cardPausedForUnlock = false
        hostConnected = false
        hostStatusKnown = false
        pausedSignalSeen = false
        departureLockInFlight = false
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
        if (scanResultReceiverRegistered) {
            try {
                unregisterReceiver(scanResultReceiver)
            } catch (_: Exception) {
            }
            scanResultReceiverRegistered = false
        }
        WakeState.running = false
        super.onDestroy()
    }

    private fun startCardSession() {
        if (cardSubscribed) return
        cardSubscribed = true
        LynkCardMonitor.subscribe(this, cardListener)
    }

    private fun reloadCardSession() {
        cardPausedForUnlock = false
        pausedSignalSeen = false
        departureLockInFlight = false
        unlockPauseStartedWall = if (hostConnected) System.currentTimeMillis() else 0L
        WakeState.pausedByUnlock = pausedForUnlock
        // 绑定/移除已释放旧 Host；订阅时复用界面刚挂载的新视图，避免界面留在旧卡片上。
        cardSubscribed = true
        LynkCardMonitor.subscribe(this, cardListener)
    }

    private fun reloadPauseSetting() {
        val enabled = Prefs.pauseOnUnlock(this)
        logI("pause wake reloaded enabled=$enabled hostConnected=$hostConnected cardPaused=$cardPausedForUnlock")
        if (!enabled) {
            pausedSignalSeen = false
            unlockPauseStartedWall = 0L
            handler.removeCallbacks(signalLostCheck)
            WakeState.pausedByUnlock = false
            scheduleScan()
            return
        }
        if (!cardPausedForUnlock &&
            LynkCardMonitor.currentState == LynkCardMonitor.LockState.UNLOCKED
        ) {
            cardPausedForUnlock = true
            pausedSignalSeen = false
        }
        if (pausedForUnlock) {
            if (hostConnected) {
                handler.removeCallbacks(signalLostCheck)
                WakeState.pausedByUnlock = true
            } else {
                unlockPauseStartedWall = System.currentTimeMillis()
                WakeState.pausedByUnlock = true
                inheritCompanionEvidence()
                scheduleSignalLostCheck()
            }
        } else {
            WakeState.pausedByUnlock = false
            handler.removeCallbacks(signalLostCheck)
        }
    }

    private fun onHostConnectionChanged(connected: Boolean) {
        hostStatusKnown = true
        if (hostConnected == connected) {
            if (cardPausedForUnlock) scheduleSignalLostCheck()
            return
        }
        hostConnected = connected
        WakeState.hostConnected = connected
        logI("host connected=$connected pauseWake=${Prefs.pauseOnUnlock(this)}")
        if (connected) {
            // 主机蓝牙连接优先于卡片锁态：开启「暂停唤醒」时暂停唤醒。
            handler.removeCallbacks(signalLostCheck)
            WakeState.pausedByUnlock = pausedForUnlock
        } else if (cardPausedForUnlock) {
            // 主机断开后仍以卡片解锁为准，重新开始信号消失计时。
            if (Prefs.pauseOnUnlock(this)) {
                unlockPauseStartedWall = System.currentTimeMillis()
                WakeState.pausedByUnlock = true
                inheritCompanionEvidence()
                scheduleSignalLostCheck()
            } else {
                pausedSignalSeen = false
                unlockPauseStartedWall = 0L
                WakeState.pausedByUnlock = false
                handler.removeCallbacks(signalLostCheck)
            }
        } else {
            pausedSignalSeen = false
            unlockPauseStartedWall = 0L
            WakeState.pausedByUnlock = false
            handler.removeCallbacks(signalLostCheck)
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
            hostStatusKnown = false
            logW("host query skipped: no BLUETOOTH_CONNECT permission")
            return
        }
        val manager = getSystemService(BluetoothManager::class.java)
        val adapter = manager?.adapter
        if (adapter == null) {
            hostStatusKnown = false
            logW("host query skipped: no bluetooth adapter")
            return
        }
        val enabled = try {
            adapter.isEnabled
        } catch (_: SecurityException) {
            false
        }
        if (!enabled) {
            onHostConnectionChanged(false)
            return
        }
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
                    logI("host profile=$profileType count=${devices.size} matched=$matched")
                } catch (e: Exception) {
                    logW("host profile=$profileType query failed: ${e.javaClass.simpleName}")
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
            logW("host profile=$profile proxy failed: ${e.javaClass.simpleName}")
            false
        }
        if (!ok) {
            finished = true
            onResult(false)
        }
    }

    /**
     * 解锁暂停期间数字钥匙信号从有到无：开关开启且卡片仍为已解锁时，
     * 程序化点击官方卡片锁定按钮；否则维持原有的恢复自动唤醒行为。
     */
    private fun onUnlockSignalLost() {
        if (departureLockInFlight) return
        val now = System.currentTimeMillis()
        val deadline = departureLostDeadline()
        val shouldLock = departureLockEligible() && deadline != null && now >= deadline
        if (!shouldLock) {
            logI("unlock pause cleared: signal lost")
            clearUnlockPause()
            return
        }
        val fromCompanion = KeyCompanionManager.isObserving(this)
        val sourceRes = if (fromCompanion) {
            R.string.wake_source_departure_lock_companion
        } else {
            R.string.wake_source_departure_lock_scan
        }
        val sourceDetail = getString(
            if (fromCompanion) R.string.signal_source_companion else R.string.signal_source_scan
        )
        departureLockInFlight = true
        logI("departure lock: signal lost while unlocked source=${if (fromCompanion) "companion" else "scan"}, clicking card lock")
        LynkCardMonitor.requestLock(this) { result, detail ->
            handler.post {
                departureLockInFlight = false
                if (!WakeState.running) return@post
                val success = result == LynkCardMonitor.LockRequestResult.LOCKED
                val source = getString(sourceRes)
                val resultText = getString(
                    R.string.wake_result,
                    source,
                    getString(if (success) R.string.result_success else R.string.result_failure)
                )
                val detailText = if (success) {
                    sourceDetail
                } else if (detail.isBlank()) {
                    sourceDetail
                } else {
                    "$detail；$sourceDetail"
                }
                WakeState.addWakeLog(
                    this@WakeService,
                    System.currentTimeMillis(),
                    source,
                    success,
                    resultText,
                    detailText
                )
                logI("departure lock result=$result source=${if (fromCompanion) "companion" else "scan"} detail=$detail")
                if (!success && cardPausedForUnlock) {
                    // 一次锁车失败后恢复原唤醒逻辑，避免卡片停在已解锁时一直暂停。
                    clearUnlockPause()
                }
            }
        }
    }

    private fun clearUnlockPause() {
        cardPausedForUnlock = false
        pausedSignalSeen = false
        unlockPauseStartedWall = 0L
        WakeState.pausedByUnlock = pausedForUnlock
        handler.removeCallbacks(signalLostCheck)
    }

    private fun onCardLockState(state: LynkCardMonitor.LockState) {
        WakeState.lockState = state
        when (state) {
            LynkCardMonitor.LockState.UNLOCKED -> {
                if (!cardPausedForUnlock) {
                    cardPausedForUnlock = true
                    pausedSignalSeen = false
                    if (!hostConnected) unlockPauseStartedWall = System.currentTimeMillis()
                    if (Prefs.pauseOnUnlock(this)) inheritCompanionEvidence()
                    logI("card unlocked: pauseWake=${Prefs.pauseOnUnlock(this)} pausedSignalSeen=$pausedSignalSeen")
                }
                WakeState.pausedByUnlock = pausedForUnlock
                scheduleSignalLostCheck()
            }
            LynkCardMonitor.LockState.LOCKED -> {
                cardPausedForUnlock = false
                pausedSignalSeen = false
                if (!pausedForUnlock) unlockPauseStartedWall = 0L
                WakeState.pausedByUnlock = pausedForUnlock
                handler.removeCallbacks(signalLostCheck)
            }
            LynkCardMonitor.LockState.UNKNOWN -> Unit
        }
    }

    companion object {
        private const val ACTION_SCAN_RESULT = "io.github.zcteo.lynkwake.SCAN_RESULT"
        const val ACTION_RELOAD_CARD = "io.github.zcteo.lynkwake.RELOAD_CARD"
        const val ACTION_RELOAD_HOST = "io.github.zcteo.lynkwake.RELOAD_HOST"
        const val ACTION_RELOAD_PAUSE = "io.github.zcteo.lynkwake.RELOAD_PAUSE"
        const val ACTION_COMPANION_SEEN = "io.github.zcteo.lynkwake.COMPANION_SEEN"
        const val ACTION_COMPANION_LOST = "io.github.zcteo.lynkwake.COMPANION_LOST"
        const val ACTION_COMPANION_CHANGED = "io.github.zcteo.lynkwake.COMPANION_CHANGED"
        private const val TAG = "LynkWake"
        private const val SCAN_REFRESH_MS = 3 * 60 * 1000L
        private const val UNLOCK_SIGNAL_LOST_MS = 60_000L
        private const val DEPARTURE_SIGNAL_LOST_MS = 10_000L
        private const val COMPANION_LOST_FRESH_MS = 120_000L
        private const val WAKE_RETRY_DELAY_MS = 1_000L
        private const val WAKE_MAX_RETRIES = 5
        private const val FOREGROUND_NOTIFICATION_ID = 1001
        private const val FOREGROUND_CHANNEL_ID = "lynk_wake_screen_off"
    }
}