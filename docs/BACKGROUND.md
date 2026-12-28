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

## 5. 参考项目卡片点击与官方确认（2026-12-24 查阅）

参考项目的领克实现主要在 `LynkWidgets.java`、`GalaxyWidgets.java`、`WidgetTree.java` 与 `LegacyLynkConfirmation.java`：

- 通过 `AppWidgetHost` 创建 `HostedView`（`AppWidgetHostView` 子类），`createView` 后 `startListening`，不依赖领克 App 导出 Activity。
- 后台没有窗口时，`GalaxyWidgets.layoutForScan` 会按屏幕宽度与卡片高度手动 `measure` / `layout`，确保 RemoteViews 子按钮有有效宽高，再调用 `performClick()`；`WidgetTree.performViewOrAdapterItemClick` 优先 `targetView.performClick()`，必要时回退到 AdapterView 的 item click。
- 领克锁车槽位为 `fr_unlock`（图标视图名 `unlock`，加载视图 `pb_unlock`）。参考项目 `BrandConfig` 中领克卡片确认弹窗容器为 `verify`，确认按钮 `tv_verify`，取消按钮 `tv_cancel`，标题 `ty_confirm_title`。
- 参考项目 `LegacyLynkConfirmation` 不会无脑点确认：先核对本次派发后的新卡片 revision，再要求 `ty_confirm_title` 与 `LynkConfirmation.LOCK` 的标题集合匹配（`确认上锁车辆`、`确认锁车`、`确认锁定车辆`、`确认上锁车门`、`确认上锁`、`确认闭锁车辆`、`确认闭锁`；兼容问号、`确定`、`是否确认` 等前缀），最后才点击 `tv_verify`。
- 参考项目通过 `HOST_ID`（`pocket-car-control` 用 `0x4c43`，本项目用 `0x4c57`）托管同一个卡片，不修改卡片 RemoteViews；点击动作由 RemoteViews 自带的点击监听器/PendingIntent 完成。`HostedView` 拦截真实触摸只影响手指操作，程序化 `performClick()` 仍会触发官方按钮逻辑。

因此本项目的「离车补锁」复用同一套托管 View：默认 `dispatchTouchEvent` 返回 false 保持只读；仅在开关开启且数字钥匙广播从有到无、卡片仍为已解锁时，手动 layout 后 `performClick` 锁车按钮，并只对上锁标题的确认弹窗点击 `tv_verify`。

## 6. ColorOS 息屏 BLE 扫描限制与验证（2026-12-28）

### 现象

- 12-27 21:10–21:19、12-28 19:08–19:17 息屏走到车旁：App 无扫描记录、未唤醒。
- `usagestats` 确认时段内息屏，`FOREGROUND_SERVICE_START` 确认息屏时 FGS 已提升成功；但 `dumpsys bluetooth_manager` 显示 App 的扫描在息屏期间被系统挂起：
  - 09:07–19:44 扫描会话：屏幕亮 4.84h / 灭 5.78h，扫描 `Active 4.88h / Suspended 5.74h`；
  - `Number of results (ScreenOff/ScreenOn/Total) = 0 / 2 / 2`（仅亮屏时有结果）。
- 同机只有 GMS（`com.google.uid.shared`，系统特权 `SYSTEM_ALLOW_LISTED`）有 ScreenOff 结果（118 条，`Active 433403ms / Suspend 0`）。

### 尝试过但无效的手段（OPPO PHY110 / Android 17）

| 尝试 | 实测结果 |
| --- | --- |
| 息屏 `SCAN_MODE_LOW_LATENCY` | 约 9 秒后仍被挂起（`Active 9435ms / Suspended 138022ms`） |
| `SCAN_MODE_AMBIENT_DISCOVERY`（raw 3） | 非公开 API，`startScan` 被系统拒绝，无扫描登记 |
| 息屏 `PARTIAL_WAKE_LOCK` | 约 9 秒后被 ColorOS `OplusProxyWakeLock` 强制释放（`... to FroceReleaseWakeLock list`） |
| 息屏 `Handler` 定时重启扫描 | 进入 Doze 后 CPU 休眠，定时器不触发 |
| `PendingIntent` 扫描但无 FGS | 仍被挂起（`Active 60816ms / Suspended 230060ms`） |
| 只设置「完全允许后台行为」 | release 一直有该设置仍被挂起；同条件 2 分钟 `Suspended +120.5s` |
| 空 `ScanFilter`（匹配全部） | 系统拒绝息屏扫描：`Cannot start unfiltered scan in screen-off` |

### 有效方案

- **PendingIntent 版 `startScan(filters, settings, PendingIntent)` + 息屏 FGS 提升**：息屏 4 分钟 `Suspended` 不增长（两段 2 分钟 `Active` 分别 +125,413ms / +128,239ms，`Suspended +0`）。
- 结果投递：临时用匹配全部广播的过滤器验证，11 条结果 → 扫描记录 → 自动唤醒成功（WakeLauncher 成功）。
- `stopService` 可清理 PendingIntent 扫描；每次 `startScan` 前先 `stopScan(同 PendingIntent)` 可清理进程被杀后系统保留的扫描。
- 进程被杀后 `OplusAppStartupManager: prevent restart service` 阻止 `START_STICKY` 自动重启（ColorOS 行为，与扫描方式无关）。

### 其它已知问题

- 扫描进行中 RPA 地址变化时只更新 `Prefs.address`，正在运行的 `ScanFilter` 不刷新（依赖名称 filter 兜底）。
- `dumpsys` 中 `Scan time (Active/Suspend)` 与屏幕亮灭基本一一对应，可用来判断是否发生息屏挂起；`Number of results` 的 `ScreenOff` 计数可作辅助。
