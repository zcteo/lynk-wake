package io.github.zcteo.lynkwake

import android.annotation.SuppressLint
import android.companion.AssociationInfo
import android.companion.CompanionDeviceService
import android.companion.DevicePresenceEvent

/**
 * 系统 CompanionDeviceManager 回调入口：数字钥匙出现/消失时由系统绑定并唤醒，
 * 即使本应用进程未运行也能收到回调（依赖关联关系）。
 */
@SuppressLint("NewApi")
class KeyCompanionDeviceService : CompanionDeviceService() {
    override fun onDeviceAppeared(address: String) {
        KeyCompanionManager.handleAppeared(this, "callback")
    }

    override fun onDeviceDisappeared(address: String) {
        KeyCompanionManager.handleDisappeared(this, "callback")
    }

    override fun onDeviceAppeared(associationInfo: AssociationInfo) {
        KeyCompanionManager.handleAppeared(this, "callback-association")
    }

    override fun onDeviceDisappeared(associationInfo: AssociationInfo) {
        KeyCompanionManager.handleDisappeared(this, "callback-association")
    }

    override fun onDevicePresenceEvent(event: DevicePresenceEvent) {
        when (event.event) {
            DevicePresenceEvent.EVENT_BLE_APPEARED -> KeyCompanionManager.handleAppeared(this, "ble")
            DevicePresenceEvent.EVENT_BLE_DISAPPEARED -> KeyCompanionManager.handleDisappeared(this, "ble")
            DevicePresenceEvent.EVENT_BT_CONNECTED -> KeyCompanionManager.handleAppeared(this, "bt-connected")
            // 经典/双模连接断开不等于数字钥匙离开，不能触发自动锁车。
            DevicePresenceEvent.EVENT_BT_DISCONNECTED -> KeyCompanionManager.handleBtDisconnected(this)
        }
    }
}
