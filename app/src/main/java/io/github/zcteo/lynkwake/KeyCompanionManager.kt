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
import android.os.PowerManager
import android.widget.Toast
import java.util.regex.Pattern

/**
 * Android 13+ CompanionDeviceManager 关联与存在检测。
 *
 * 数字钥匙设备使用 RPA（可解析私有地址）且已与手机配对，系统可以用 IRK 解析地址，
 * 适合通过 CDM 观察设备出现/消失；由系统服务扫描并回调 CompanionDeviceService，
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

    @Volatile
    private var expectedName = ""

    @Volatile
    private var expectedAddress = ""

    @Volatile
    private var lastMismatchToastAt = 0L

    fun isSupported(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_COMPANION_DEVICE_SETUP)

    fun isAssociated(context: Context): Boolean =
        isSupported(context) && Prefs.companionAssociationId(context) >= 0

    /** 系统关联存在且当前进程已成功注册设备存在观察。 */
    fun isObserving(context: Context): Boolean =
        isAssociated(context) && observedInProcess

    /** 当前系统关联是否就是第一项已选择的数字钥匙；关联只允许对应第一项。 */
    fun isAssociatedWithSelected(context: Context): Boolean {
        if (!isAssociated(context)) return false
        val selectedName = Prefs.name(context)
        val selectedAddress = Prefs.address(context)
        if (selectedName.isEmpty() && selectedAddress.isEmpty()) return false
        val associatedName = Prefs.companionName(context)
        val associatedAddress = Prefs.companionAddress(context)
        if (associatedName.isNotEmpty() && selectedName.isNotEmpty()) {
            return associatedName.equals(selectedName, ignoreCase = true)
        }
        if (associatedAddress.isNotEmpty() && selectedAddress.isNotEmpty()) {
            return associatedAddress.equals(selectedAddress, ignoreCase = true)
        }
        // 升级前的旧关联没有保存名称：先按兼容处理，ensureObserving 会补齐。
        return true
    }

    fun associatedName(context: Context): String =
        Prefs.companionName(context)
            .ifBlank { Prefs.name(context) }
            .ifBlank { context.getString(R.string.key_selected_unnamed) }

    /** 当前是否存在可用的系统关联观察；决定离车补锁是否走严格判定。 */
    fun observationAvailable(context: Context): Boolean = isObserving(context)

    /**
     * 选择第一项数字钥匙后自动发起系统关联；系统选择器仍需要用户确认一次。
     * 返回 true 表示已弹出系统关联流程。
     */
    fun autoAssociateIfSupported(activity: Activity): Boolean =
        associateSelected(activity, REQUEST_ASSOCIATE_COMPANION)

    /**
     * 关联只能针对第一项已选择的数字钥匙。如果已关联的是另一把钥匙，先解除旧关联。
     * 返回 true 表示已发起系统关联流程（或已有同一个关联，无需重复）。
     */
    fun associateSelected(activity: Activity, requestCode: Int): Boolean {
        if (!isSupported(activity)) return false
        val name = Prefs.name(activity)
        val address = Prefs.address(activity)
        if (name.isEmpty() && address.isEmpty()) return false
        if (isAssociatedWithSelected(activity)) {
            ensureObserving(activity)
            return false
        }
        if (isAssociated(activity)) {
            AppLog.i(activity, "companion association differs from selected key, replacing")
            disassociate(activity)
        }
        return associate(activity, requestCode)
    }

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
        val selectedName = expectedName.ifBlank { Prefs.name(app) }
        val selectedAddress = expectedAddress.ifBlank { Prefs.address(app) }
        if (selectedName.isEmpty() && selectedAddress.isEmpty()) {
            AppLog.w(app, "companion association rejected: no selected key id=$id")
            disassociateById(app, id)
            return false
        }
        val nameMatches = displayName.isNotEmpty() && selectedName.isNotEmpty() &&
            displayName.equals(selectedName, ignoreCase = true)
        val addressMatches = address.isNotEmpty() && selectedAddress.isNotEmpty() &&
            address.equals(selectedAddress, ignoreCase = true)
        val nameVerifiable = displayName.isNotEmpty() && selectedName.isNotEmpty()
        val addressVerifiable = address.isNotEmpty() && selectedAddress.isNotEmpty()
        val matches = when {
            nameVerifiable -> nameMatches
            addressVerifiable -> addressMatches
            else -> true
        }
        if (!matches) {
            AppLog.w(app, "companion association mismatch selected key, rejected id=$id")
            disassociateById(app, id)
            val now = System.currentTimeMillis()
            if (now - lastMismatchToastAt >= 2_000L) {
                lastMismatchToastAt = now
                Toast.makeText(
                    app,
                    app.getString(R.string.companion_associate_mismatch),
                    Toast.LENGTH_SHORT
                ).show()
            }
            return false
        }
        val unchanged = Prefs.companionAssociationId(app) == id &&
            Prefs.companionAddress(app).isNotEmpty()
        Prefs.setCompanionAssociationId(app, id)
        Prefs.setCompanionAddress(app, address)
        Prefs.setCompanionName(app, displayName.ifBlank { selectedName })
        if (!unchanged) {
            WakeState.clearCompanionState()
            Prefs.setCompanionLastSeenAt(app, 0L)
            Prefs.setCompanionLastLostAt(app, 0L)
        }
        AppLog.i(
            app,
            "companion associated id=$id hasAddress=${address.isNotEmpty()} nameMatched=$nameMatches addressMatched=$addressMatches"
        )
        observedInProcess = startObserving(app, id, address)
        notifyService(app, WakeService.ACTION_COMPANION_CHANGED, startIfStopped = false)
        return !unchanged
    }

    @SuppressLint("NewApi")
    private fun disassociateById(app: Context, id: Int) {
        try {
            app.getSystemService(CompanionDeviceManager::class.java)?.disassociate(id)
        } catch (e: Exception) {
            AppLog.w(app, "companion reject disassociate failed", e)
        }
    }

    @SuppressLint("NewApi")
    private fun associate(activity: Activity, requestCode: Int): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        if (!isSupported(activity)) return false
        val selectedName = Prefs.name(activity)
        val selectedAddress = Prefs.address(activity)
        if (selectedName.isEmpty() && selectedAddress.isEmpty()) return false
        val cdm = activity.getSystemService(CompanionDeviceManager::class.java) ?: return false
        // 数字钥匙使用 RPA 地址轮换，不能按上次地址过滤；已选择第一项时完全按当前钥匙名称精确过滤。
        val namePattern = if (selectedName.isNotEmpty()) {
            Pattern.compile("^" + Pattern.quote(selectedName) + "$", Pattern.CASE_INSENSITIVE)
        } else {
            Pattern.compile(VEHICLE_NAME_PATTERN, Pattern.CASE_INSENSITIVE)
        }
        val filter = BluetoothDeviceFilter.Builder()
            .setNamePattern(namePattern)
            .build()
        val request = AssociationRequest.Builder()
            .addDeviceFilter(filter)
            .setSingleDevice(true)
            .build()
        AppLog.i(activity, "companion associate request nameOnly exact=${selectedName.isNotEmpty()}")
        expectedName = selectedName
        expectedAddress = selectedAddress
        val callback = object : CompanionDeviceManager.Callback() {
            override fun onAssociationPending(intentSender: IntentSender) {
                try {
                    activity.startIntentSenderForResult(intentSender, requestCode, null, 0, 0, 0)
                    AppLog.i(activity, "companion associate launch")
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

    /** 进程启动/返回应用/服务启动时确认关联仍存在并重新注册观察（不弹系统选择器）。 */
    @SuppressLint("NewApi")
    fun ensureObserving(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (!isSupported(context)) return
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
        val displayName = try {
            info.displayName?.toString()?.trim().orEmpty()
        } catch (_: Exception) {
            ""
        }
        if (address.isNotEmpty() && !address.equals(Prefs.companionAddress(app), ignoreCase = true)) {
            Prefs.setCompanionAddress(app, address)
        }
        if (displayName.isNotEmpty() && !displayName.equals(Prefs.companionName(app), ignoreCase = true)) {
            Prefs.setCompanionName(app, displayName)
        }
        if (!observedInProcess) {
            observedInProcess = startObserving(app, id, address)
        }
    }

    @SuppressLint("NewApi")
    fun disassociate(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        val app = context.applicationContext
        val id = Prefs.companionAssociationId(app)
        if (id < 0) return false
        stopObserving(app, id, Prefs.companionAddress(app))
        try {
            app.getSystemService(CompanionDeviceManager::class.java)?.disassociate(id)
        } catch (e: Exception) {
            AppLog.w(app, "companion disassociate failed", e)
        }
        clearLocal(app)
        notifyService(app, WakeService.ACTION_COMPANION_CHANGED, startIfStopped = false)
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
        WakeState.clearCompanionState()
        observedInProcess = false
    }

    private fun notifyService(context: Context, action: String, startIfStopped: Boolean): Boolean {
        val app = context.applicationContext
        val intent = Intent(app, WakeService::class.java).setAction(action)
        return try {
            if (WakeState.running) {
                app.startService(intent)
                true
            } else if (startIfStopped && Prefs.monitoring(app)) {
                // Manifest 已声明 Companion 后台运行/启动前台服务权限；ColorOS 仍可能拦截，失败只记录日志。
                val interactive = app.getSystemService(PowerManager::class.java)?.isInteractive ?: true
                if (!interactive) app.startForegroundService(intent) else app.startService(intent)
                true
            } else {
                false
            }
        } catch (e: Exception) {
            AppLog.w(app, "companion notify service failed action=$action", e)
            false
        }
    }

    /** 系统回调：数字钥匙出现。 */
    fun handleAppeared(context: Context, reason: String = "ble") {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        if (now - lastAppearedAt < 2_000L) return
        lastAppearedAt = now
        WakeState.load(app)
        if (Prefs.companionAssociationId(app) >= 0) observedInProcess = true
        WakeState.recordCompanionSeen(app, now)
        AppLog.i(app, "companion appeared reason=$reason")
        if (WakeState.running) {
            if (notifyService(app, WakeService.ACTION_COMPANION_SEEN, startIfStopped = false)) return
            AppLog.w(app, "companion seen service unreachable, direct wake fallback")
        }
        if (!Prefs.monitoring(app)) {
            AppLog.i(app, "companion wake skipped: monitoring off")
            return
        }
        if (Prefs.name(app).isEmpty() && Prefs.address(app).isEmpty()) {
            AppLog.i(app, "companion wake skipped: no selected key")
            return
        }
        if (WakeState.lastWakeAt > 0L && now - WakeState.lastWakeAt < WakeState.WAKE_COOLDOWN_MS) {
            AppLog.i(app, "companion wake skipped: cooldown")
            return
        }
        if (WakeState.hostConnected || WakeState.pausedByUnlock) {
            AppLog.i(app, "companion wake skipped: hostConnected=${WakeState.hostConnected} paused=${WakeState.pausedByUnlock}")
            return
        }
        AppLog.i(app, "wake triggered by companion (service not running)")
        WakeLauncher.wake(app, app.getString(R.string.wake_source_companion), app.getString(R.string.companion_wake_diagnostic))
    }

    /** 系统回调：数字钥匙消失。仅记录 BLE 消失并通知服务，BT 断开不调用这里。 */
    fun handleDisappeared(context: Context, reason: String = "ble") {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        if (now - lastDisappearedAt < 2_000L) return
        lastDisappearedAt = now
        WakeState.load(app)
        if (Prefs.companionAssociationId(app) >= 0) observedInProcess = true
        WakeState.recordCompanionLost(app, now)
        AppLog.i(
            app,
            "companion disappeared reason=$reason monitoring=${Prefs.monitoring(app)} departureLock=${Prefs.departureLock(app)}"
        )
        if (!Prefs.monitoring(app)) return
        val started = notifyService(
            app,
            WakeService.ACTION_COMPANION_LOST,
            startIfStopped = Prefs.departureLock(app)
        )
        if (!started) AppLog.w(app, "companion lost service notify failed")
    }

    /** API 36 的 BT 断开事件仅记录，不作为离车补锁的消失依据。 */
    fun handleBtDisconnected(context: Context) {
        AppLog.i(context.applicationContext, "companion bt disconnected (ignored for departure)")
    }
}
