package io.github.zcteo.lynkwake

import android.annotation.SuppressLint
import android.app.Activity
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothDeviceFilter
import android.companion.CompanionDeviceManager
import android.companion.ObservingDevicePresenceRequest
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import java.util.regex.Pattern

/**
 * Android 13+ CompanionDeviceManager 关联与存在检测。
 *
 * 数字钥匙设备使用 RPA（可解析私有地址）且已与手机配对，系统可以用 IRK 解析地址，
 * 适合通过 CDM 观察设备出现；由系统服务扫描并回调 CompanionDeviceService，
 * 不依赖本应用的 BLE 扫描在息屏时保持活跃。
 */
object KeyCompanionManager {
    const val REQUEST_ASSOCIATE_COMPANION = 4102
    private const val VEHICLE_NAME_PATTERN = "^Lynk&CoVehicle[0-9]+$"

    @Volatile
    private var observedInProcess = false

    @Volatile
    private var lastAppearedAt = 0L

    @Volatile
    private var lastDisappearedAt = 0L

    fun isSupported(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_COMPANION_DEVICE_SETUP)

    fun isAssociated(context: Context): Boolean =
        isSupported(context) && Prefs.companionAssociationId(context) >= 0

    fun associatedName(context: Context): String =
        Prefs.name(context).ifBlank { context.getString(R.string.key_selected_unnamed) }

    /** 标记为真正的关联创建（回调与 Activity 结果可能都会到达，避免重复提示）。 */
    @SuppressLint("NewApi")
    private fun handleAssociationCreated(context: Context, info: AssociationInfo): Boolean {
        val app = context.applicationContext
        val id = info.id
        val address = try {
            info.deviceMacAddress?.toString().orEmpty()
        } catch (_: Exception) {
            ""
        }
        val displayName = try {
            info.displayName?.toString()?.trim().orEmpty()
        } catch (_: Exception) {
            ""
        }
        val unchanged = Prefs.companionAssociationId(app) == id &&
            Prefs.companionAddress(app).isNotEmpty()
        Prefs.setCompanionAssociationId(app, id)
        Prefs.setCompanionAddress(app, address)
        if (Prefs.name(app).isEmpty() && displayName.matches(Regex(VEHICLE_NAME_PATTERN, RegexOption.IGNORE_CASE))) {
            Prefs.setName(app, displayName)
        }
        AppLog.i(app, "companion associated id=$id hasAddress=${address.isNotEmpty()}")
        observedInProcess = startObserving(app, id, address)
        return !unchanged
    }

    @SuppressLint("NewApi")
    fun associate(activity: Activity, requestCode: Int): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        if (!isSupported(activity)) return false
        val cdm = activity.getSystemService(CompanionDeviceManager::class.java) ?: return false
        val filter = BluetoothDeviceFilter.Builder()
            .setNamePattern(Pattern.compile(VEHICLE_NAME_PATTERN, Pattern.CASE_INSENSITIVE))
            .build()
        val request = AssociationRequest.Builder()
            .addDeviceFilter(filter)
            .setSingleDevice(true)
            .build()
        val callback = object : CompanionDeviceManager.Callback() {
            override fun onAssociationPending(intentSender: IntentSender) {
                try {
                    activity.startIntentSenderForResult(intentSender, requestCode, null, 0, 0, 0)
                } catch (e: Exception) {
                    AppLog.w(activity, "companion associate launch failed", e)
                    Toast.makeText(activity, activity.getString(R.string.companion_associate_failed), Toast.LENGTH_SHORT).show()
                }
            }

            override fun onAssociationCreated(associationInfo: AssociationInfo) {
                val isNew = handleAssociationCreated(activity, associationInfo)
                if (isNew) {
                    Toast.makeText(
                        activity,
                        activity.getString(R.string.companion_associated_toast, associatedName(activity)),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }

            override fun onFailure(error: CharSequence?) {
                AppLog.w(activity, "companion associate failed: ${error.toString().take(120)}")
                Toast.makeText(activity, activity.getString(R.string.companion_associate_failed), Toast.LENGTH_SHORT).show()
            }
        }
        return try {
            cdm.associate(request, activity.mainExecutor, callback)
            true
        } catch (e: Exception) {
            AppLog.w(activity, "companion associate error", e)
            false
        }
    }

    @SuppressLint("NewApi")
    fun onActivityResult(activity: Activity, resultCode: Int, data: Intent?): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        if (resultCode != Activity.RESULT_OK || data == null) {
            AppLog.i(activity, "companion associate canceled")
            Toast.makeText(activity, activity.getString(R.string.companion_associate_canceled), Toast.LENGTH_SHORT).show()
            return false
        }
        val info = try {
            data.getParcelableExtra(CompanionDeviceManager.EXTRA_ASSOCIATION, AssociationInfo::class.java)
        } catch (_: Exception) {
            null
        }
        if (info == null) {
            AppLog.w(activity, "companion associate result missing")
            return false
        }
        val isNew = handleAssociationCreated(activity, info)
        if (isNew) {
            Toast.makeText(
                activity,
                activity.getString(R.string.companion_associated_toast, associatedName(activity)),
                Toast.LENGTH_SHORT
            ).show()
        }
        return true
    }

    /** 进程启动/返回应用时确认关联仍存在并重新注册观察（部分机型重启后需要重新注册）。 */
    @SuppressLint("NewApi")
    fun ensureObserving(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (!isSupported(context)) return
        if (observedInProcess) return
        val app = context.applicationContext
        val id = Prefs.companionAssociationId(app)
        if (id < 0) return
        val cdm = app.getSystemService(CompanionDeviceManager::class.java) ?: return
        val info = try {
            cdm.myAssociations.firstOrNull { it.id == id }
        } catch (e: Exception) {
            AppLog.w(app, "companion query failed", e)
            null
        }
        if (info == null) {
            AppLog.w(app, "companion association missing, clear local state")
            clearLocal(app)
            return
        }
        val address = try {
            info.deviceMacAddress?.toString().orEmpty()
        } catch (_: Exception) {
            ""
        }
        if (address.isNotEmpty() && !address.equals(Prefs.companionAddress(app), ignoreCase = true)) {
            Prefs.setCompanionAddress(app, address)
        }
        observedInProcess = startObserving(app, id, address)
    }

    @SuppressLint("NewApi")
    fun disassociate(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        val app = context.applicationContext
        val id = Prefs.companionAssociationId(app)
        if (id < 0) return false
        stopObserving(app, id, Prefs.companionAddress(app))
        val cdm = app.getSystemService(CompanionDeviceManager::class.java)
        try {
            cdm?.disassociate(id)
        } catch (e: Exception) {
            AppLog.w(app, "companion disassociate failed", e)
        }
        clearLocal(app)
        AppLog.i(app, "companion disassociated")
        return true
    }

    @SuppressLint("NewApi")
    private fun startObserving(context: Context, id: Int, address: String): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        val cdm = context.getSystemService(CompanionDeviceManager::class.java) ?: return false
        return try {
            if (Build.VERSION.SDK_INT >= 36) {
                val request = ObservingDevicePresenceRequest.Builder()
                    .setAssociationId(id)
                    .build()
                cdm.startObservingDevicePresence(request)
            } else {
                if (address.isEmpty()) return false
                cdm.startObservingDevicePresence(address)
            }
            AppLog.i(context, "companion observing id=$id")
            true
        } catch (e: Exception) {
            AppLog.w(context, "companion observe failed", e)
            false
        }
    }

    @SuppressLint("NewApi")
    private fun stopObserving(context: Context, id: Int, address: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val cdm = context.getSystemService(CompanionDeviceManager::class.java) ?: return
        try {
            if (Build.VERSION.SDK_INT >= 36) {
                val request = ObservingDevicePresenceRequest.Builder()
                    .setAssociationId(id)
                    .build()
                cdm.stopObservingDevicePresence(request)
            } else if (address.isNotEmpty()) {
                cdm.stopObservingDevicePresence(address)
            }
        } catch (_: Exception) {
        }
    }

    private fun clearLocal(context: Context) {
        Prefs.clearCompanion(context)
        observedInProcess = false
    }

    /** 系统回调：数字钥匙出现。 */
    fun handleAppeared(context: Context) {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        if (now - lastAppearedAt < 2_000L) return
        lastAppearedAt = now
        WakeState.load(app)
        AppLog.i(app, "companion appeared")
        WakeState.lastSeenAt = now
        if (WakeState.running) {
            try {
                app.startService(Intent(app, WakeService::class.java).setAction(WakeService.ACTION_COMPANION_SEEN))
                return
            } catch (e: Exception) {
                // 屏幕亮起时 WakeService 可能已降级为普通后台服务，后台 startService 受限；继续走直接唤醒判断。
                AppLog.w(app, "companion notify service failed", e)
            }
        }
        if (!Prefs.monitoring(app)) return
        if (Prefs.name(app).isEmpty() && Prefs.address(app).isEmpty()) return
        if (WakeState.lastWakeAt > 0L && now - WakeState.lastWakeAt < WakeState.WAKE_COOLDOWN_MS) return
        if (WakeState.hostConnected || WakeState.pausedByUnlock) return
        WakeLauncher.wake(app, app.getString(R.string.wake_source_companion), app.getString(R.string.companion_wake_diagnostic))
    }

    /** 系统回调：数字钥匙消失。仅记录日志；离开判断仍由本地 BLE 信号与卡片锁态逻辑负责。 */
    fun handleDisappeared(context: Context) {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        if (now - lastDisappearedAt < 2_000L) return
        lastDisappearedAt = now
        AppLog.i(app, "companion disappeared")
    }
}
