package io.github.zcteo.lynkwake

import android.content.Context
import java.util.ArrayDeque

object WakeState {
    data class SignalLog(val time: Long, val rssi: Int)
    data class WakeLog(
        val time: Long,
        val source: String,
        val success: Boolean,
        val result: String,
        val detail: String = ""
    )

    private const val MAX_LOGS = 100
    const val WAKE_COOLDOWN_MS = 120_000L
    private val signalLogList = ArrayDeque<SignalLog>()
    private val wakeLogList = ArrayDeque<WakeLog>()
    private var initialized = false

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
            signalLogList.clear()
            for (line in Prefs.signalLogsRaw(appContext).lineSequence()) {
                if (line.isBlank()) continue
                val parts = line.split('|', limit = 2)
                if (parts.size != 2) continue
                val time = parts[0].toLongOrNull() ?: continue
                val rssi = parts[1].toIntOrNull() ?: continue
                signalLogList.addLast(SignalLog(time, rssi))
            }
            while (signalLogList.size > MAX_LOGS) signalLogList.removeFirst()

            wakeLogList.clear()
            for (line in Prefs.wakeLogsRaw(appContext).lineSequence()) {
                if (line.isBlank()) continue
                val parts = line.split('|', limit = 5)
                if (parts.size < 4) continue
                val time = parts[0].toLongOrNull() ?: continue
                val success = when (parts[2]) {
                    "1" -> true
                    "0" -> false
                    else -> continue
                }
                wakeLogList.addLast(WakeLog(time, parts[1], success, parts[3], parts.getOrNull(4).orEmpty()))
            }
            while (wakeLogList.size > MAX_LOGS) wakeLogList.removeFirst()

            signalLogList.lastOrNull()?.let {
                if (lastSeenAt == 0L) {
                    lastSeenAt = it.time
                    lastRssi = it.rssi
                }
            }
            if (companionSeenAt == 0L) companionSeenAt = Prefs.companionLastSeenAt(appContext)
            if (companionLostAt == 0L) companionLostAt = Prefs.companionLastLostAt(appContext)
            wakeLogList.lastOrNull()?.let {
                if (lastWakeAt == 0L) {
                    lastWakeAt = it.time
                    lastWakeSuccess = it.success
                }
            }
        }
    }

    fun addSignalLog(context: Context, time: Long, rssi: Int) {
        load(context)
        val appContext = context.applicationContext
        synchronized(this) {
            if (signalLogList.size >= MAX_LOGS) signalLogList.removeFirst()
            signalLogList.addLast(SignalLog(time, rssi))
            Prefs.setSignalLogsRaw(
                appContext,
                signalLogList.joinToString("\n") { "${it.time}|${it.rssi}" }
            )
        }
        AppLog.i(appContext, "signal rssi=$rssi")
    }

    fun signalLogs(): List<SignalLog> = synchronized(this) { signalLogList.toList() }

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
        source: String,
        success: Boolean,
        result: String,
        detail: String = ""
    ) {
        load(context)
        val appContext = context.applicationContext
        synchronized(this) {
            if (wakeLogList.size >= MAX_LOGS) wakeLogList.removeFirst()
            wakeLogList.addLast(WakeLog(time, source, success, result, detail))
            Prefs.setWakeLogsRaw(
                appContext,
                wakeLogList.joinToString("\n") {
                    "${it.time}|${sanitize(it.source)}|${if (it.success) 1 else 0}|${sanitize(it.result)}|${sanitize(it.detail)}"
                }
            )
        }
        val extra = detail.takeIf { it.isNotBlank() }?.let { " detail=${sanitize(it)}" }.orEmpty()
        AppLog.i(appContext, "wake source=${sanitize(source)} success=$success result=${sanitize(result)}$extra")
    }

    fun wakeLogs(): List<WakeLog> = synchronized(this) { wakeLogList.toList() }

    private fun sanitize(value: String): String =
        value.replace('\n', ' ').replace('\r', ' ').replace('|', '｜').trim()
}
