package io.github.zcteo.lynkwake

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanFilter
import android.companion.AssociationInfo
import android.companion.AssociationRequest
import android.companion.BluetoothLeDeviceFilter
import android.companion.CompanionDeviceManager
import android.companion.ObservingDevicePresenceRequest
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.widget.Toast
import java.util.regex.Pattern

/**
 * Android 13+ CompanionDeviceManager 关联与存在检测。
 *
 * 数字钥匙是 LE-only 广播并使用 RPA（可解析私有地址）；关联必须使用 BLE 设备过滤器，
 * 系统才会启动 BLE 扫描发现设备。适合通过 CDM 观察设备出现/消失；由系统服务扫描并
 * 回调 CompanionDeviceService，不依赖本应用的 BLE 扫描在息屏时保持活跃。
 */
object KeyCompanionManager {
    const val REQUEST_ASSOCIATE_COMPANION = 4102

    @Volatile
    private var observedInProcess = false

    @Volatile
    private var associating = false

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

    @Volatile
    private var associateStartedAtElapsed = 0L

    private fun elapsedSinceAssociate(): Long {
        val startedAt = associateStartedAtElapsed
        return if (startedAt > 0L) SystemClock.elapsedRealtime() - startedAt else -1L
    }

    private fun ageText(time: Long): String {
        if (time <= 0L) return "never"
        val age = System.currentTimeMillis() - time
        return if (age < 0L) "0ms" else "${age}ms"
    }

    private fun permissionGranted(context: Context, permission: String): Boolean =
        context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("NewApi")
    private fun associationDiagnostics(context: Context): String {
        val app = context.applicationContext
        WakeState.load(app)
        val cdm = app.getSystemService(CompanionDeviceManager::class.java)
        val associationCount = try {
            cdm?.myAssociations?.size ?: -1
        } catch (_: Exception) {
            -1
        }
        val adapter = app.getSystemService(BluetoothManager::class.java)?.adapter
        val scanGranted = permissionGranted(app, Manifest.permission.BLUETOOTH_SCAN)
        val connectGranted = permissionGranted(app, Manifest.permission.BLUETOOTH_CONNECT)
        val observeGranted = permissionGranted(
            app,
            "android.permission.REQUEST_OBSERVE_COMPANION_DEVICE_PRESENCE"
        )
        return "supported=${isSupported(app)} sdk=${Build.VERSION.SDK_INT} " +
            "associated=${isAssociated(app)} associationCount=$associationCount " +
            "observing=$observedInProcess bluetoothEnabled=${adapter?.isEnabled == true} " +
            "scanGranted=$scanGranted connectGranted=$connectGranted observeGranted=$observeGranted " +
            "monitoring=${Prefs.monitoring(app)} serviceRunning=${WakeState.running} " +
            "bleLastSeenAge=${ageText(WakeState.lastSeenAt)} " +
            "companionLastSeenAge=${ageText(WakeState.companionSeenAt)}"
    }

    fun isSupported(context: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_COMPANION_DEVICE_SETUP)

    fun isAssociated(context: Context): Boolean =
        isSupported(context) && Prefs.companionAssociationId(context) >= 0

    /** 系统关联存在且当前进程已成功注册设备存在观察。 */
    fun isObserving(context: Context): Boolean =
        isAssociated(context) && observedInProcess

    /** 是否正在等待系统关联选择器/关联结果。 */
    fun isAssociating(): Boolean = associating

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
     * 关联只能针对第一项已选择的数字钥匙（必须已有名称）。如果已关联的是另一把钥匙，先解除旧关联。
     * 返回 true 表示已发起系统关联流程。
     */
    fun associateSelected(activity: Activity, requestCode: Int): Boolean {
        if (!isSupported(activity)) {
            AppLog.w(activity, "companion associate skipped: unsupported")
            return false
        }
        val name = Prefs.name(activity).trim()
        val address = Prefs.address(activity)
        if (name.isEmpty()) {
            AppLog.w(activity, "companion associate skipped: no selected key name")
            return false
        }
        if (isAssociatedWithSelected(activity)) {
            ensureObserving(activity)
            return false
        }
        AppLog.i(
            activity,
            "companion associate selected namePresent=${name.isNotEmpty()} " +
                "addressPresent=${address.isNotEmpty()} existingAssociation=${isAssociated(activity)}"
        )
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
        val selectedName = expectedName.ifBlank { Prefs.name(app) }.trim()
        val selectedAddress = expectedAddress.ifBlank { Prefs.address(app) }
        val currentName = Prefs.name(app).trim()
        if (selectedName.isEmpty() || currentName.isEmpty() ||
            !currentName.equals(selectedName, ignoreCase = true)
        ) {
            AppLog.w(app, "companion association rejected: selected key changed or missing id=$id")
            disassociateById(app, id)
            return false
        }
        // 只允许关联第一项当前数字钥匙：必须按名称匹配，不能回退到地址或任意领克设备。
        val nameMatches = displayName.isNotEmpty() &&
            displayName.equals(selectedName, ignoreCase = true)
        val addressMatches = address.isNotEmpty() && selectedAddress.isNotEmpty() &&
            address.equals(selectedAddress, ignoreCase = true)
        if (!nameMatches) {
            AppLog.w(app, "companion association mismatch selected key name, rejected id=$id")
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
            "companion associated id=$id hasAddress=${address.isNotEmpty()} " +
                "hasDisplayName=${displayName.isNotEmpty()} nameMatched=$nameMatches " +
                "addressMatched=$addressMatches unchanged=$unchanged"
        )
        observedInProcess = startObserving(app, id, address)
        AppLog.i(app, "companion associated observing=$observedInProcess")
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
        val selectedName = Prefs.name(activity).trim()
        val selectedAddress = Prefs.address(activity)
        if (selectedName.isEmpty()) {
            AppLog.w(activity, "companion associate skipped: no selected key name")
            return false
        }
        val cdm = activity.getSystemService(CompanionDeviceManager::class.java) ?: return false
        // 只允许关联第一项当前数字钥匙；数字钥匙使用 RPA 地址轮换，不能按地址过滤。
        val namePattern = Pattern.compile(
            "^" + Pattern.quote(selectedName) + "$",
            Pattern.CASE_INSENSITIVE
        )
        // 数字钥匙是 LE-only 广播，必须使用 BLE 过滤器；BluetoothDeviceFilter 只会触发系统经典蓝牙发现。
        val filter = BluetoothLeDeviceFilter.Builder()
            .setNamePattern(namePattern)
            .setScanFilter(ScanFilter.Builder().setDeviceName(selectedName).build())
            .build()
        val request = AssociationRequest.Builder()
            .addDeviceFilter(filter)
            .setSingleDevice(true)
            .build()
        associateStartedAtElapsed = SystemClock.elapsedRealtime()
        AppLog.i(
            activity,
            "companion associate request filter=ble nameOnly exact=true " +
                "scanFilterName=true singleDevice=true " +
                "diag[${associationDiagnostics(activity)}]"
        )
        expectedName = selectedName
        expectedAddress = selectedAddress
        val callback = object : CompanionDeviceManager.Callback() {
            override fun onAssociationPending(intentSender: IntentSender) {
                AppLog.i(
                    activity,
                    "companion associate pending elapsedMs=${elapsedSinceAssociate()}"
                )
                try {
                    activity.startIntentSenderForResult(intentSender, requestCode, null, 0, 0, 0)
                    AppLog.i(
                        activity,
                        "companion associate launch elapsedMs=${elapsedSinceAssociate()}"
                    )
                } catch (e: Exception) {
                    associating = false
                    AppLog.w(
                        activity,
                        "companion associate launch failed elapsedMs=${elapsedSinceAssociate()}: " +
                            "${e.javaClass.simpleName}: ${e.message.orEmpty().take(160)}"
                    )
                    Toast.makeText(activity, activity.getString(R.string.companion_associate_failed), Toast.LENGTH_SHORT).show()
                }
            }

            override fun onAssociationCreated(associationInfo: AssociationInfo) {
                associating = false
                AppLog.i(
                    activity,
                    "companion associate created callback elapsedMs=${elapsedSinceAssociate()}"
                )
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
                associating = false
                AppLog.w(
                    activity,
                    "companion associate failed elapsedMs=${elapsedSinceAssociate()} " +
                        "error=${error.toString().take(160)} " +
                        "diag[${associationDiagnostics(activity)}]"
                )
                Toast.makeText(activity, activity.getString(R.string.companion_associate_failed), Toast.LENGTH_SHORT).show()
            }
        }
        return try {
            associating = true
            cdm.associate(request, activity.mainExecutor, callback)
            AppLog.i(activity, "companion associate requested")
            true
        } catch (e: Exception) {
            associating = false
            AppLog.w(
                activity,
                "companion associate error: ${e.javaClass.simpleName}: ${e.message.orEmpty().take(160)} " +
                    "diag[${associationDiagnostics(activity)}]"
            )
            false
        }
    }

    @SuppressLint("NewApi")
    fun onActivityResult(activity: Activity, resultCode: Int, data: Intent?): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        associating = false
        val elapsedMs = elapsedSinceAssociate()
        val hasAssociation = try {
            data?.hasExtra(CompanionDeviceManager.EXTRA_ASSOCIATION) == true
        } catch (_: Exception) {
            false
        }
        AppLog.i(
            activity,
            "companion associate result resultCode=$resultCode hasData=${data != null} " +
                "hasAssociation=$hasAssociation elapsedMs=$elapsedMs"
        )
        if (resultCode != Activity.RESULT_OK || data == null) {
            AppLog.i(
                activity,
                "companion associate canceled resultCode=$resultCode elapsedMs=$elapsedMs " +
                    "diag[${associationDiagnostics(activity)}]"
            )
            Toast.makeText(activity, activity.getString(R.string.companion_associate_canceled), Toast.LENGTH_SHORT).show()
            return false
        }
        val info = try {
            data.getParcelableExtra(CompanionDeviceManager.EXTRA_ASSOCIATION, AssociationInfo::class.java)
        } catch (_: Exception) {
            null
        }
        if (info == null) {
            AppLog.w(
                activity,
                "companion associate result missing elapsedMs=$elapsedMs " +
                    "diag[${associationDiagnostics(activity)}]"
            )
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
            AppLog.i(
                app,
                "companion ensure observing id=$id hasAddress=${address.isNotEmpty()} " +
                    "hasDisplayName=${displayName.isNotEmpty()} started=$observedInProcess"
            )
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
            AppLog.w(
                context,
                "companion observe failed id=$id: ${e.javaClass.simpleName}: ${e.message.orEmpty().take(160)}"
            )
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
