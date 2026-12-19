# 背景调研与参考项目实现

本文记录 `pocket-car-control` 的参考做法，以及 2026-12-19 在真机上对领克 App 4.3.3 的 adb 发现结果，供后续会话核对。

## 1. 参考项目 `pocket-car-control` 的车机选择

代码位置（参考项目）：

- `android/app/src/main/java/com/otrong/carcontrol/phone/MainActivity.java`
  - `learnLynkVehicle()` → `checkLynkVehicle()` → `saveLynkVehicle()`
- `android/app/src/main/java/com/otrong/carcontrol/phone/CarKeyConnections.java`
- `android/app/src/main/java/com/otrong/carcontrol/phone/GalaxyKeyPeer.java`
- `android/app/src/main/java/com/otrong/carcontrol/phone/LynkKeyAutomation.java`
- `android/app/src/main/java/com/otrong/carcontrol/phone/LynkKeyLink.java`

### 选择流程

1. 读取系统已连接 GATT 设备：
   ```java
   manager.getConnectedDevices(BluetoothProfile.GATT)
   manager.getConnectedDevices(BluetoothProfile.GATT_SERVER)
   ```
   要求 `BLUETOOTH_CONNECT` 权限；过滤 `DEVICE_TYPE_CLASSIC`。
2. 按名称过滤：
   ```text
   Lynk&CoVehicle[0-9]+   （忽略大小写）
   ```
3. `CarKeyConnections.candidate(GalaxyKeyPeer.Names.LYNK)` 要求恰好一个候选：
   - 0 个：`NO_GATT_CONNECTION` / `NO_RECOGNIZED_VEHICLE`
   - 多个：`MULTIPLE_VEHICLES`
4. 找不到时弹窗提示“请在领克 App 连接本车钥匙，返回后会自动检测”，并提供“打开领克 App”。
5. 找到后显示 `name + 地址后 5 位`，弹“确认是同一辆车”，并结合官方小组件核对。
6. `LynkKeyAutomation.bind()` 保存：
   - `lynkKeyAddress`
   - `lynkReviewedPeerName`
   - `lynkOwnerReviewedAddressesV2`（已核对地址历史，处理 RPA 地址轮换）
   - `lynkKeyWidgetId` / `lynkKeyWidgetSignature`

结论：参考项目**不是扫描所有 BLE 设备让用户挑**，而是利用“领克 App 已连接的 GATT 设备”+ 名称正则来识别唯一的车机。

## 2. 领克 App 真机发现（4.3.3）

设备：OPPO `PHY110`，Android 17 / SDK 37。

- 包名：`com.lynkco.customer`
- versionName：`4.3.3`
- versionCode：`403222140`
- minSdk 24 / targetSdk 35

### 2.1 导出的数字钥匙服务

```text
com.lynkco.customer/com.ecarx.blekey.thirdadapter.service.MiuiService
```

- `exported=true`
- `enabled=true`
- 无 `android:permission`
- `foregroundServiceType=0x10`（connectedDevice）
- action：

```text
com.geely.geometry.miuiservice.action
```

### 2.2 内部数字钥匙服务

```text
com.lynkco.customer/com.geely.snc.digitalkey.base.service.DigitalKeyBgService
```

- `exported=false`
- 进程：`:dkservice`
- `foregroundServiceType=0x18`
- intent-filter actions 包含：
  - `com.zeekr.snc.service.action.DK_START`
  - `com.geely.pendintent.scanresult`
  - 系统电池/时间/媒体广播等
- 无法被第三方直接 bind/start；领克 App 被唤醒后会自己启动它。

### 2.3 其他导出服务（不需要使用）

- `com.geely.icc.ryalivelib.RongYaoAliveService`（荣耀钱包桥接）
- `com.ecarx.blekey.thirdadapter.hwalive.HuaweiService`
- `com.geely.dk.samsungalivelib.SamsungAliveService`
- `com.samsung.android.spay.vas.digitalkeycn.sdk.SDigitalKeyWakeupService`
- `com.vivo.car.networking.sdk.nearby.NearbyService`（有 vivo 权限保护）
- `com.meizu.mznfcpay.carkey.service.CarKeyService`

## 3. 真机启动实验（2026-12-19）

实验前：领克 App 未运行（`ps -A` 无进程）。

### 普通 startservice

```bash
adb.exe shell am startservice \
  -a com.geely.geometry.miuiservice.action \
  -p com.lynkco.customer
```

结果：

```text
Starting service: Intent { act=com.geely.geometry.miuiservice.action pkg=com.lynkco.customer }
Error: app is in background uid null
ActivityManager: Background start not allowed ...
```

### start-foreground-service

```bash
adb.exe shell am start-foreground-service \
  -a com.geely.geometry.miuiservice.action \
  -p com.lynkco.customer
```

结果：成功。

关键日志：

```text
Background started FGS: Allowed [callingPackage: com.android.shell; ... code:SYSTEM_UID ...]
Start proc com.lynkco.customer ... for started-service {..MiuiService}
Start proc com.lynkco.customer:dkservice ... for started-service {..DigitalKeyBgService}
Background started FGS: Allowed [callingPackage: com.lynkco.customer; callingUid: 10416; uidState: FGS ... code:PROC_STATE_FGS ...]
```

服务状态：

```text
MiuiService         isForeground=true foregroundId=1302 types=0x10
DigitalKeyBgService isForeground=true foregroundId=5    types=0x10
```

约 22 秒后 `:dkservice` 开始 BLE 扫描：

```text
BluetoothLeScanner(27100): startScan with filters(not null),
  settings: ScanSettings@... callback: com.geely.snc.digitalkey.sysble.scan.SysBleScanImpl$1
```

观察到扫描周期：

- 18:04:26 start → 18:04:46 stop（20s）
- 18:04:47 start → 18:05:07 stop（20s）
- 18:05:14 start → 18:05:34 stop（20s）

期间领克 App 还绑定了 OPPO 系统数字钥匙：

```text
com.oplus.cardigitalkey/com.oplus.cardigitalkey.IccoaDigitalKeyService
```

日志出现：

```text
重试完成，错误：Register config to mi failure!
```

（OPPO 上非小米路径；没有阻止核心 BLE 扫描。）

### 权限

领克 App 已授予：

- `BLUETOOTH_SCAN`
- `BLUETOOTH_CONNECT`
- `ACCESS_FINE_LOCATION`
- `ACCESS_COARSE_LOCATION`
- `ACCESS_BACKGROUND_LOCATION`
- `POST_NOTIFICATIONS`
- AppOps：`BLUETOOTH_SCAN: allow`、`RUN_ANY_IN_BACKGROUND: allow`

## 4. 车机名称线索

`dumpsys bluetooth_manager` 中看到：

- 已配对的 `LYNK&CO`（DUAL，经典蓝牙）：车机主机，**不是数字钥匙**
- LE 名称 `Lynk&CoVehicle123` 出现多个 MAC 地址（RPA 轮换）
- 扫描历史还有其他名称：`其他 `Lynk&CoVehicle*``、大量 `GeelyVehicle*`，不一定是本车

因此新 App 的车机选择必须按名称规则/已连接 GATT 来，而不是列出所有 BLE 设备让用户按 MAC 猜。

## 5. 参考项目处理 RPA 的方式（供后续扩展参考）

- `LynkKeyLink.observe()`：
  - 候选 peer 的名称必须匹配 `Lynk&CoVehicle[0-9]+`
  - 若地址在已核对历史中 → `RESTORED`
  - 否则连续 1 秒稳定观察（`KeyAddressObservation`）后 → `RESTORED`
- `LynkKeyAutomation.checkAddress()`：
  - `RESTORED` 时更新地址、重建 Run
  - `MiHomeNotificationListener` 收到官方通知时调用 `verifyCurrentOfficialPeer()`
- 已核对地址历史最多保留 4 个（`GalaxyKeyAddresses`）

新项目当前采用更简单的方式：保存名称 + 最近地址，扫描时同时使用名称和地址过滤；发现新地址自动更新。若车边发现 `ScanFilter.setDeviceName` 在 OPPO 上不稳定，可升级为名称回调匹配 + 地址历史。

## 6. OPPO ColorOS 关联启动拦截与验证（2026-12-19）

- 在未放行时，强制停止领克 App 后，从 `io.github.zcteo.lynkwake` 调用 `startForegroundService` / `bindService` 都会出现：

```text
OplusAppStartupManager: prevent start ... MiuiService ... by io.github.zcteo.lynkwake, Type ss
OplusAppStartupManager: isAllowStartFromStartService: prevent start com.lynkco.customer
```

- OPPO 系统设置中的「关联启动」页面是 `com.oplus.battery/com.oplus.startupapp.view.AssociateStartActivity`。
- **需要打开的是列表里的「领克」（被关联启动的目标 App）**，不是「领克唤醒」。
- 打开「领克」后，强制停止再手动唤醒成功：领克主进程、`:dkservice`、`MiuiService`、`DigitalKeyBgService` 均启动，无 OPPO 拦截日志。
- 该设置页受 `oplus.permission.OPLUS_COMPONENT_SAFE` 保护，adb shell 不能直接打开，需要用户在系统设置中手动进入。
