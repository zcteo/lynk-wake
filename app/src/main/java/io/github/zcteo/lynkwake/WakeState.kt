package io.github.zcteo.lynkwake

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors

object WakeState {
    data class SignalLog(val id: Long, val time: Long, val rssi: Int)

    enum class WakeKind(val value: Int, val logName: String) {
        WAKE(0, "wake"),
        DEPARTURE_LOCK(1, "departure_lock");

        companion object {
            fun fromValue(value: Int): WakeKind =
                entries.firstOrNull { it.value == value } ?: WAKE
        }
    }

    enum class WakeTrigger(val value: Int, val logName: String) {
        SCAN(0, "scan"),
        COMPANION(1, "companion"),
        MANUAL(2, "manual");

        companion object {
            fun fromValue(value: Int): WakeTrigger =
                entries.firstOrNull { it.value == value } ?: SCAN
        }
    }

    data class WakeLog(
        val id: Long,
        val time: Long,
        val kind: WakeKind,
        val trigger: WakeTrigger,
        val success: Boolean,
        val detail: String = "",
        val screenOn: Boolean
    )

    private const val SIGNAL_LOG_INTERVAL_MS = 5_000L
    private const val SIGNAL_LOG_STRONG_INTERVAL_MS = 10_000L
    private const val SIGNAL_LOG_STRONG_RSSI = -70
    private const val SIGNAL_LOG_STRONG_STABLE_MS = 5_000L
    const val WAKE_COOLDOWN_MS = 120_000L
    private val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "WakeLogDb").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    private var initialized = false
    private var database: WakeLogDb? = null
    private var strongSignalSince = 0L
    private var lastSignalLogTime = 0L

    /** 每次实际写入记录时递增，界面据此增量刷新，不轮询数据库。 */
    @Volatile var logRevision: Long = 0L
        private set

    @Volatile var running: Boolean = false
    // 仅记录应用自身 BLE 扫描收到的信号；系统关联事件使用 companionSeenAt/companionLostAt。
    @Volatile var lastSeenAt: Long = 0L
    @Volatile var lastRssi: Int = 0
    @Volatile var companionSeenAt: Long = 0L
    @Volatile var companionLostAt: Long = 0L
    @Volatile var lastWakeAt: Long = 0L
    @Volatile var lastWakeSuccess: Boolean? = null
    @Volatile var lockState: LynkCardMonitor.LockState = LynkCardMonitor.LockState.UNKNOWN
    @Volatile var pausedByUnlock: Boolean = false
    @Volatile var hostConnected: Boolean = false

    fun load(context: Context) {
        synchronized(this) {
            if (initialized) return
            initialized = true
            val appContext = context.applicationContext
            val db = WakeLogDb(appContext)
            database = db
            runCatching { db.latestSignal() }.getOrNull()?.let {
                lastSignalLogTime = it.time
                if (lastSeenAt == 0L) {
                    lastSeenAt = it.time
                    lastRssi = it.rssi
                }
            }
            runCatching { db.latestWake() }.getOrNull()?.let {
                if (lastWakeAt == 0L) {
                    lastWakeAt = it.time
                    lastWakeSuccess = it.success
                }
            }
            if (companionSeenAt == 0L) companionSeenAt = Prefs.companionLastSeenAt(appContext)
            if (companionLostAt == 0L) companionLostAt = Prefs.companionLastLostAt(appContext)
        }
    }

    fun addSignalLog(context: Context, time: Long, rssi: Int) {
        load(context)
        val appContext = context.applicationContext
        var write = false
        synchronized(this) {
            if (rssi > SIGNAL_LOG_STRONG_RSSI) {
                if (strongSignalSince == 0L) strongSignalSince = time
            } else {
                strongSignalSince = 0L
            }
            val strongStable = strongSignalSince > 0L &&
                time - strongSignalSince >= SIGNAL_LOG_STRONG_STABLE_MS
            val interval = if (strongStable) SIGNAL_LOG_STRONG_INTERVAL_MS else SIGNAL_LOG_INTERVAL_MS
            if (lastSignalLogTime == 0L || time - lastSignalLogTime >= interval) {
                lastSignalLogTime = time
                write = true
            }
        }
        if (write) {
            logRevision++
            val db = database
            if (db != null) {
                ioExecutor.execute {
                    runCatching { db.insertSignal(time, rssi) }.onFailure {
                        AppLog.w(appContext, "signal log db insert failed", it)
                    }
                }
            }
        }
        AppLog.i(appContext, "signal rssi=$rssi")
    }

    fun loadSignalPage(
        context: Context,
        beforeId: Long?,
        limit: Int,
        onLoaded: (List<SignalLog>) -> Unit
    ) {
        load(context)
        val appContext = context.applicationContext
        val db = database
        if (db == null) {
            mainHandler.post { onLoaded(emptyList()) }
            return
        }
        ioExecutor.execute {
            val rows = runCatching { db.signalPage(beforeId, limit) }.getOrElse {
                AppLog.w(appContext, "signal logs query failed", it)
                emptyList()
            }
            mainHandler.post { onLoaded(rows) }
        }
    }

    /** 系统关联 appeared：单独记录，不污染首页的 BLE 信号时间与 RSSI。 */
    fun recordCompanionSeen(context: Context, time: Long) {
        load(context)
        companionSeenAt = time
        Prefs.setCompanionLastSeenAt(context.applicationContext, time)
    }

    /** 系统关联 BLE disappeared：只在真正消失时更新，BT 断开不会调用这里。 */
    fun recordCompanionLost(context: Context, time: Long) {
        load(context)
        companionLostAt = time
        Prefs.setCompanionLastLostAt(context.applicationContext, time)
    }

    fun companionPresent(): Boolean = companionSeenAt > companionLostAt && companionSeenAt > 0L

    fun clearCompanionState() {
        companionSeenAt = 0L
        companionLostAt = 0L
    }

    fun addWakeLog(
        context: Context,
        time: Long,
        kind: WakeKind,
        trigger: WakeTrigger,
        success: Boolean,
        detail: String = "",
        screenOn: Boolean
    ) {
        load(context)
        val appContext = context.applicationContext
        logRevision++
        val db = database
        if (db != null) {
            ioExecutor.execute {
                runCatching {
                    db.insertWake(time, kind, trigger, success, detail, screenOn)
                }.onFailure {
                    AppLog.w(appContext, "wake log db insert failed", it)
                }
            }
        }
        val result = if (success) "成功" else "失败"
        val extra = detail.takeIf { it.isNotBlank() }?.let { " detail=${sanitize(it)}" }.orEmpty()
        AppLog.i(
            appContext,
            "${kind.logName} source=${trigger.logName} success=$success result=$result$extra"
        )
    }

    fun loadWakePage(
        context: Context,
        beforeId: Long?,
        limit: Int,
        onLoaded: (List<WakeLog>) -> Unit
    ) {
        load(context)
        val appContext = context.applicationContext
        val db = database
        if (db == null) {
            mainHandler.post { onLoaded(emptyList()) }
            return
        }
        ioExecutor.execute {
            val rows = runCatching { db.wakePage(beforeId, limit) }.getOrElse {
                AppLog.w(appContext, "wake logs query failed", it)
                emptyList()
            }
            mainHandler.post { onLoaded(rows) }
        }
    }

    private fun sanitize(value: String): String =
        value.replace('\n', ' ').replace('\r', ' ').replace('|', '｜').trim()
}
