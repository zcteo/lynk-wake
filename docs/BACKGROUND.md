# 背景调研与真机证据

本文记录参考项目做法与 2026-12-19 在 OPPO `PHY110` / Android 17（领克 App 4.3.3）上的 adb 发现结果。

## 1. 参考项目 `pocket-car-control`

GitHub：<https://github.com/zjs215/pocket-car-control>

代码：`CarKeyConnections.java`、`GalaxyKeyPeer.java`、`LynkKeyLink.java`、`LynkKeyAutomation.java`、`MainActivity.java`。

- 通过 `BluetoothManager.getConnectedDevices(GATT / GATT_SERVER)`（需 `BLUETOOTH_CONNECT`）读取已连接设备，过滤 `DEVICE_TYPE_CLASSIC`，再按名称 `Lynk&CoVehicle[0-9]+`（忽略大小写）匹配。
- `CarKeyConnections.candidate(...)` 要求恰好一个候选：0 个提示先在领克 App 连接钥匙，多个拒绝。
- 保存名称 + 地址，并用已核对地址历史（最多 4 个）处理 RPA 轮换。
- 参考项目不扫描所有 BLE 设备让用户猜。

本项目采用更简单方案：保存名称 + 最近地址，扫描时同时按名称和地址过滤，发现新地址自动更新；若 `ScanFilter.setDeviceName` 不稳定，可改为名称回调匹配 + 地址历史。

## 2. 领克 App 4.3.3 发现

- 包名 `com.lynkco.customer`，versionCode `403222140`，minSdk 24 / targetSdk 35。
- 导出服务 `com.ecarx.blekey.thirdadapter.service.MiuiService`：`exported=true`、`enabled=true`、无自定义权限、`foregroundServiceType=0x10`（connectedDevice）、action `com.geely.geometry.miuiservice.action`。
- 内部服务 `com.geely.snc.digitalkey.base.service.DigitalKeyBgService`：`exported=false`，运行在 `:dkservice`，不能由第三方直接启动/绑定，领克 App 被唤醒后自己启动。
- 领克已授予 `BLUETOOTH_SCAN`、`BLUETOOTH_CONNECT`、定位、`POST_NOTIFICATIONS`，AppOps `BLUETOOTH_SCAN: allow`、`RUN_ANY_IN_BACKGROUND: allow`。

### 启动实验

- 普通 `am startservice -a com.geely.geometry.miuiservice.action -p com.lynkco.customer`：后台被拒（`Background start not allowed`）。
- `am start-foreground-service` 同 action：成功启动 `MiuiService`、领克主进程、`:dkservice`、`DigitalKeyBgService`（均 `isForeground=true`、`types=0x10`）。
- 约 22 秒后 `:dkservice` 开始 BLE 扫描（`SysBleScanImpl`），周期约 20 秒扫描 / 7 秒间隔；同时尝试绑定 OPPO 系统数字钥匙并出现 `Register config to mi failure!`，不影响核心扫描。

## 3. 车机名称线索

`dumpsys bluetooth_manager` 中：

- 已配对 `LYNK&CO`（DUAL，经典蓝牙）：车机主机，**不是数字钥匙**。
- LE 名称 `Lynk&CoVehicle123` 出现多个 MAC（RPA 轮换）。
- 还有其他 `Lynk&CoVehicle*`、大量 `GeelyVehicle*`，不一定是本车。

因此选择按名称正则 + 已连接 GATT 设备判断，不按 MAC 猜测。

## 4. OPPO ColorOS 关联启动拦截

未放行且领克被强停时，从本应用调用 `startForegroundService` / `bindService` 会出现：

```text
OplusAppStartupManager: prevent start ... MiuiService ... by io.github.zcteo.lynkwake, Type ss
OplusAppStartupManager: isAllowStartFromStartService: prevent start com.lynkco.customer
```

- 正确设置：系统设置「关联启动」页面（`com.oplus.battery/com.oplus.startupapp.view.AssociateStartActivity`，受 `oplus.permission.OPLUS_COMPONENT_SAFE` 保护，adb/第三方无法直接打开），打开列表中的 **「领克」**（不是「领克唤醒」）。
- 放行后强停领克 App 再手动唤醒成功：主进程、`:dkservice`、`MiuiService`、`DigitalKeyBgService` 均启动，无拦截日志。
- 领克 App 已在后台时再次触发 action 允许；`bindService` 同样受该限制。
