package io.github.zcteo.lynkwake

import android.content.Context

object Prefs {
    private const val FILE = "lynk_wake_prefs"
    private const val KEY_ADDRESS = "car_address"
    private const val KEY_NAME = "car_name"
    private const val KEY_MONITORING = "monitoring"
    private const val KEY_EXCLUDE_FROM_RECENTS = "exclude_from_recents"
    private const val KEY_SIGNAL_LOGS = "signal_logs"
    private const val KEY_WAKE_LOGS = "wake_logs"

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

    /**
     * 后台检测状态记录（持久化）：
     * - true：上次退出/被杀时后台检测处于运行状态；
     * - false：上次退出/被杀时后台检测已停止；
     * - null：没有记录（从未开启过），默认按不启用处理。
     */
    fun monitoringState(context: Context): Boolean? {
        val prefs = prefs(context)
        return if (prefs.contains(KEY_MONITORING)) {
            prefs.getBoolean(KEY_MONITORING, false)
        } else {
            null
        }
    }

    fun monitoring(context: Context): Boolean = monitoringState(context) == true

    fun setMonitoring(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_MONITORING, enabled).apply()
    }

    fun excludeFromRecents(context: Context): Boolean =
        prefs(context).getBoolean(KEY_EXCLUDE_FROM_RECENTS, false)

    fun setExcludeFromRecents(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_EXCLUDE_FROM_RECENTS, enabled).apply()
    }

    fun signalLogsRaw(context: Context): String =
        prefs(context).getString(KEY_SIGNAL_LOGS, "").orEmpty()

    fun setSignalLogsRaw(context: Context, value: String) {
        prefs(context).edit().putString(KEY_SIGNAL_LOGS, value).apply()
    }

    fun wakeLogsRaw(context: Context): String =
        prefs(context).getString(KEY_WAKE_LOGS, "").orEmpty()

    fun setWakeLogsRaw(context: Context, value: String) {
        prefs(context).edit().putString(KEY_WAKE_LOGS, value).apply()
    }
}
