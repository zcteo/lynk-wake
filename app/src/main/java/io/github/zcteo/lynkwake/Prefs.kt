package io.github.zcteo.lynkwake

import android.content.Context

object Prefs {
    private const val FILE = "lynk_wake_prefs"
    private const val KEY_ADDRESS = "car_address"
    private const val KEY_NAME = "car_name"
    private const val KEY_MONITORING = "monitoring"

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

    fun monitoring(context: Context): Boolean =
        prefs(context).getBoolean(KEY_MONITORING, false)

    fun setMonitoring(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_MONITORING, enabled).apply()
    }
}
