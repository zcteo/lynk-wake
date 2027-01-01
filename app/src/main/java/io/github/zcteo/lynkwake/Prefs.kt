package io.github.zcteo.lynkwake

import android.appwidget.AppWidgetManager
import android.content.Context

object Prefs {
    private const val FILE = "lynk_wake_prefs"
    private const val KEY_ADDRESS = "car_address"
    private const val KEY_NAME = "car_name"
    private const val KEY_HOST_ADDRESS = "host_address"
    private const val KEY_HOST_NAME = "host_name"
    private const val KEY_MONITORING = "monitoring"
    private const val KEY_PENDING_BLUETOOTH_ACTION_ID = "pending_bluetooth_action_id"
    private const val KEY_LAST_TILE_START_REQUEST_ID = "last_tile_start_request_id"
    private const val KEY_EXCLUDE_FROM_RECENTS = "exclude_from_recents"
    private const val KEY_AUTOSTART_CONFIRMED = "autostart_confirmed"
    private const val KEY_RECENTS_LOCK_CONFIRMED = "recents_lock_confirmed"
    private const val KEY_TILE_ADDED = "tile_added"
    private const val KEY_SIGNAL_LOGS = "signal_logs"
    private const val KEY_WAKE_LOGS = "wake_logs"
    private const val KEY_WIDGET_ID = "widget_id"
    private const val KEY_DEPARTURE_LOCK = "departure_lock"
    private const val KEY_PAUSE_ON_UNLOCK = "pause_on_unlock"
    private const val KEY_COMPANION_ASSOCIATION_ID = "companion_association_id"
    private const val KEY_COMPANION_ADDRESS = "companion_address"
    private const val KEY_COMPANION_NAME = "companion_name"
    private const val KEY_COMPANION_LAST_SEEN_AT = "companion_last_seen_at"
    private const val KEY_COMPANION_LAST_LOST_AT = "companion_last_lost_at"

    private fun prefs(context: Context) =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun address(context: Context): String =
        prefs(context).getString(KEY_ADDRESS, "").orEmpty()

    fun setAddress(context: Context, address: String) {
        prefs(context).edit().putString(KEY_ADDRESS, address.trim().uppercase()).apply()
    }

    fun name(context: Context): String =
        prefs(context).getString(KEY_NAME, "").orEmpty()

    fun setName(context: Context, name: String) {
        prefs(context).edit().putString(KEY_NAME, name.trim()).apply()
    }

    /** 用户手动选择的车机主机蓝牙（经典/双模设备，如 LYNK&CO，不是数字钥匙）。 */
    fun hostAddress(context: Context): String =
        prefs(context).getString(KEY_HOST_ADDRESS, "").orEmpty()

    fun setHostAddress(context: Context, address: String) {
        prefs(context).edit().putString(KEY_HOST_ADDRESS, address.trim().uppercase()).apply()
    }

    fun hostName(context: Context): String =
        prefs(context).getString(KEY_HOST_NAME, "").orEmpty()

    fun setHostName(context: Context, name: String) {
        prefs(context).edit().putString(KEY_HOST_NAME, name.trim()).apply()
    }

    /** 只有明确记录为运行中才自动恢复；未记录与已停止均不恢复。 */
    fun monitoring(context: Context): Boolean =
        prefs(context).getBoolean(KEY_MONITORING, false)

    fun setMonitoring(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_MONITORING, enabled).apply()
    }

    fun lastTileStartRequestId(context: Context): String? =
        prefs(context).getString(KEY_LAST_TILE_START_REQUEST_ID, null)

    fun setLastTileStartRequestId(context: Context, requestId: String) {
        prefs(context).edit().putString(KEY_LAST_TILE_START_REQUEST_ID, requestId).apply()
    }

    fun pendingBluetoothActionId(context: Context): String? =
        prefs(context).getString(KEY_PENDING_BLUETOOTH_ACTION_ID, null)

    fun setPendingBluetoothActionId(context: Context, actionId: String?) {
        val editor = prefs(context).edit()
        if (actionId == null) editor.remove(KEY_PENDING_BLUETOOTH_ACTION_ID)
        else editor.putString(KEY_PENDING_BLUETOOTH_ACTION_ID, actionId)
        editor.apply()
    }

    fun excludeFromRecents(context: Context): Boolean =
        prefs(context).getBoolean(KEY_EXCLUDE_FROM_RECENTS, false)

    fun setExcludeFromRecents(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_EXCLUDE_FROM_RECENTS, enabled).apply()
    }

    // 厂商设置没有通用的状态读取接口，仅记录用户明确作出的确认。
    fun autostartConfirmed(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTOSTART_CONFIRMED, false)

    fun setAutostartConfirmed(context: Context, confirmed: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTOSTART_CONFIRMED, confirmed).apply()
    }

    fun recentsLockConfirmed(context: Context): Boolean =
        prefs(context).getBoolean(KEY_RECENTS_LOCK_CONFIRMED, false)

    fun setRecentsLockConfirmed(context: Context, confirmed: Boolean) {
        prefs(context).edit().putBoolean(KEY_RECENTS_LOCK_CONFIRMED, confirmed).apply()
    }

    fun tileAdded(context: Context): Boolean? = prefs(context).let {
        if (it.contains(KEY_TILE_ADDED)) it.getBoolean(KEY_TILE_ADDED, false) else null
    }

    fun setTileAdded(context: Context, added: Boolean) {
        prefs(context).edit().putBoolean(KEY_TILE_ADDED, added).apply()
    }

    fun signalLogsRaw(context: Context): String =
        prefs(context).getString(KEY_SIGNAL_LOGS, "").orEmpty()

    fun setSignalLogsRaw(context: Context, value: String) {
        prefs(context).edit().putString(KEY_SIGNAL_LOGS, value).apply()
    }

    fun widgetId(context: Context): Int =
        prefs(context).getInt(KEY_WIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)

    fun setWidgetId(context: Context, widgetId: Int) {
        prefs(context).edit().putInt(KEY_WIDGET_ID, widgetId).apply()
    }

    /** 蓝牙已连接或卡片显示已解锁时是否暂停唤醒；默认开启。 */
    fun pauseOnUnlock(context: Context): Boolean =
        prefs(context).getBoolean(KEY_PAUSE_ON_UNLOCK, true)

    fun setPauseOnUnlock(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_PAUSE_ON_UNLOCK, enabled).apply()
    }

    /** 离车后卡片仍显示已解锁时，是否自动点击卡片锁定按钮；默认关闭。 */
    fun departureLock(context: Context): Boolean =
        prefs(context).getBoolean(KEY_DEPARTURE_LOCK, false)

    fun setDepartureLock(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_DEPARTURE_LOCK, enabled).apply()
    }

    /** 系统 CompanionDeviceManager 关联 id；-1 表示未关联。 */
    fun companionAssociationId(context: Context): Int =
        prefs(context).getInt(KEY_COMPANION_ASSOCIATION_ID, -1)

    fun setCompanionAssociationId(context: Context, id: Int) {
        prefs(context).edit().putInt(KEY_COMPANION_ASSOCIATION_ID, id).apply()
    }

    fun companionAddress(context: Context): String =
        prefs(context).getString(KEY_COMPANION_ADDRESS, "").orEmpty()

    fun setCompanionAddress(context: Context, address: String) {
        prefs(context).edit().putString(KEY_COMPANION_ADDRESS, address.trim().uppercase()).apply()
    }

    fun companionName(context: Context): String =
        prefs(context).getString(KEY_COMPANION_NAME, "").orEmpty()

    fun setCompanionName(context: Context, name: String) {
        prefs(context).edit().putString(KEY_COMPANION_NAME, name.trim()).apply()
    }

    /** 系统关联回调 appeared 的时间；与 companionLastLostAt 比较可判断最后一次事件是否“在场”。 */
    fun companionLastSeenAt(context: Context): Long =
        prefs(context).getLong(KEY_COMPANION_LAST_SEEN_AT, 0L)

    fun setCompanionLastSeenAt(context: Context, time: Long) {
        prefs(context).edit().putLong(KEY_COMPANION_LAST_SEEN_AT, time).apply()
    }

    /** 系统关联回调 disappeared 的时间；只记录 BLE 消失，不把 BT 断开当离车依据。 */
    fun companionLastLostAt(context: Context): Long =
        prefs(context).getLong(KEY_COMPANION_LAST_LOST_AT, 0L)

    fun setCompanionLastLostAt(context: Context, time: Long) {
        prefs(context).edit().putLong(KEY_COMPANION_LAST_LOST_AT, time).apply()
    }

    fun clearCompanion(context: Context) {
        prefs(context).edit()
            .remove(KEY_COMPANION_ASSOCIATION_ID)
            .remove(KEY_COMPANION_ADDRESS)
            .remove(KEY_COMPANION_NAME)
            .remove(KEY_COMPANION_LAST_SEEN_AT)
            .remove(KEY_COMPANION_LAST_LOST_AT)
            .apply()
    }

    fun wakeLogsRaw(context: Context): String =
        prefs(context).getString(KEY_WAKE_LOGS, "").orEmpty()

    fun setWakeLogsRaw(context: Context, value: String) {
        prefs(context).edit().putString(KEY_WAKE_LOGS, value).apply()
    }
}
