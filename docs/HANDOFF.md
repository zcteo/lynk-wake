# lynk-wake 交接与车边调试文档

> 给换电脑后的新会话看。项目目前是**未发布原型**，基础版本保持 `0.1.0` / `versionCode 1`（`versionName` 构建时自动追加 `_shortCommitId_yyMMDD`，debug 再追加 `_debug`），未正式发布前不要改版本号。

## 0. 开发与提交流程（重要）

- **未得到用户明确指令时，禁止私自提交代码（不要自动执行 `git commit`）**；
- 用户明确要求提交时，在功能开发并验证完成后统一提交一次；
- 提交时 commit message 使用**一句简短的中文**；
- 未正式发布前保持 `versionCode = 1` / 基础 `versionName = "0.1.0"`；`versionName` 由构建脚本自动生成 `0.1.0_<shortCommitId>_<yyMMDD>`（debug 追加 `_debug`），不要手动改基础版本或递增 versionCode。

## 1. 项目目标（只做这一件事）

在后台探测已绑定车机的 BLE 广播，然后唤醒领克官方 App 的数字钥匙服务：

```
LynkKey 车机广播 → 本 App 后台服务扫描 → startForegroundService(领克 MiuiService)
                                                          ↓
                                           领克 App 自己完成接近解锁/远离上锁
```

明确不做：

- 不托管官方小组件
- 不读取车况、不点官方卡片、不处理官方确认弹窗
- 不做穿戴/语音/米家/自动锁车逻辑
- 不主动连接车机 GATT（只扫描广播）
- 不修改/反编译/注入领克 App，不绕过官方权限
- 不使用无障碍读屏/自动化、不后台静默拉起 Activity；允许 1×1 透明悬浮窗保活（可选开启无障碍服务改用 `TYPE_ACCESSIBILITY_OVERLAY`，不读取屏幕内容；未开启时回退普通 `SYSTEM_ALERT_WINDOW` 悬浮窗）

## 2. 当前状态（2026-12-19）

- 项目目录：`/home/zzc/open/lynk-wake`
- 包名 / applicationId：`io.github.zcteo.lynkwake`（debug 构建 `applicationIdSuffix = ".debug"` → `io.github.zcteo.lynkwake.debug`，可覆盖/共存 release；debug 追加 `versionName` 后缀 `_debug` 并使用橙色图标）
- 应用名：`领克唤醒`
- Kotlin，minSdk 31，targetSdk 35，compileSdk 36
- Gradle 8.13 / AGP 8.13.2 / Kotlin 2.2.20
- 版本：基础 `0.1.0`（versionCode 1，未发布）；release `versionName = 0.1.0_<shortCommitId>_<yyMMDD>`，debug `versionName = 0.1.0_<shortCommitId>_<yyMMDD>_debug`
- 已通过：`:app:assembleDebug`、`:app:lintDebug`
- 已在 OPPO `PHY110`（Android 17 / SDK 37）真机安装并验证能冷启动
- **尚未在车旁验证完整链路**（等待本次去车边调试）

## 3. 关键背景结论（已用真机 adb 验证）

详细证据见 [BACKGROUND.md](BACKGROUND.md)。

### 3.1 领克 App 唤醒入口

领克 App：`com.lynkco.customer`，本次测试版本 `4.3.3`（versionCode 403222140），targetSdk 35。

唯一明确的第三方可调用入口：

```text
com.lynkco.customer/com.ecarx.blekey.thirdadapter.service.MiuiService
```

- `android:exported="true"`
- `android:enabled="true"`
- 无自定义 `android:permission`
- `foregroundServiceType=0x10`（connectedDevice）
- intent-filter action：

```text
com.geely.geometry.miuiservice.action
```

另一个核心服务：

```text
com.lynkco.customer/com.geely.snc.digitalkey.base.service.DigitalKeyBgService
```

- `android:exported="false"`
- 运行在 `:dkservice` 进程
- 不能由第三方直接绑定；领克 App 被唤醒后会自己启动它

### 3.2 真机启动测试结果

- 普通 `am startservice -a com.geely.geometry.miuiservice.action -p com.lynkco.customer`：
  - 被 Android 12+ 后台服务限制拒绝：`Background start not allowed`
- `am start-foreground-service` 同样 action：
  - 成功启动 `MiuiService` 前台服务
  - 领克 App 主进程、`:dkservice` 进程启动
  - 领克 App 自己启动 `DigitalKeyBgService` 前台服务
  - 约 22 秒（冷启动）后，`:dkservice` 开始 BLE 扫描：
    `com.geely.snc.digitalkey.sysble.scan.SysBleScanImpl`
  - 扫描周期约：20 秒扫描 → 停 7 秒 → 再扫
  - 过程中尝试绑定 OPPO 系统数字钥匙服务 `com.oplus.cardigitalkey`，并出现 `Register config to mi failure!`（OPPO 上非小米路径，未阻止 BLE 扫描）
- 后台服务的启动日志显示：当调用方处于 `FGS` 状态时，系统允许启动该前台服务（`code:PROC_STATE_FGS`）。本 App 的 `WakeService` 现已改为普通 Service（无前台通知），从后台（含 1×1 悬浮窗 `floatWindow` 状态）启动领克 FGS 是否被 Android 12+ 放行，需实车验证。

### 3.3 车机 BLE 名称

- 数字钥匙广播名格式：`Lynk&CoVehicle[数字]`，例如 `Lynk&CoVehicle123`
- 同一辆车可能因蓝牙地址轮换（RPA）出现多个 MAC，但名称不变
- 经典蓝牙 `LYNK&CO` 是车机主机（可能是通话/媒体），**不是数字钥匙**，不要选
- 手机上扫描历史还出现过 `其他 `Lynk&CoVehicle*``、大量 `GeelyVehicle*`，不一定是本车

参考项目 `pocket-car-control` 的选择方式：

- 不扫描所有 BLE 设备让用户猜
- 读取系统 `BluetoothManager.getConnectedDevices(GATT / GATT_SERVER)`
- 过滤 `^Lynk&CoVehicle[0-9]+$`（case-insensitive），排除 `DEVICE_TYPE_CLASSIC`
- 必须恰好 1 个候选；0 个提示先打开领克 App 连钥匙，多个提示只连本车
- 保存名称 + 地址，并对 RPA 地址轮换做历史记录处理


## 3.4 OPPO ColorOS 的关联启动限制（真机已复现）

在本机 OPPO `PHY110` 上，用普通第三方 App（`io.github.zcteo.lynkwake`）调用：

```kotlin
startForegroundService(Intent("com.geely.geometry.miuiservice.action").setPackage("com.lynkco.customer"))
```

结果：

- ActivityManager 层允许（`Background started FGS: Allowed ... uidState: TOP`）
- 但 OPPO `OplusAppStartupManager` 拦截：

```text
OplusAppStartupManager: prevent start com.lynkco.customers.name ComponentInfo{com.lynkco.customer/com.ecarx.blekey.thirdadapter.service.MiuiService}, Intent { act=com.geely.geometry.miuiservice.action } by io.github.zcteo.lynkwake callingUid 10452, Type ss, scenePriority 0
OplusAppStartupManager: isAllowStartFromStartService: prevent start com.lynkco.customer ... by io.github.zcteo.lynkwake
```

- 结果：`MiuiService` 只有 `ServiceRecord`，`app=null`，领克进程没有启动。
- `bindService` 也被拦截（日志 `Type bs`）。
- 如果领克 App 已经在后台运行（非 force-stop），再次从本 App 触发同一 action 是**允许**的：`MiuiService` 变前台，`DigitalKeyBgService` 正常运行。

**结论：在 OPPO/ColorOS 上，若领克 App 被强停/未运行，需要在手机系统设置的「关联启动」页面把「领克」打开。**

- 正确页面：`com.oplus.battery/com.oplus.startupapp.view.AssociateStartActivity`（标题「关联启动」）
- 页面上分「允许 N 个应用关联启动 / 禁止 M 个应用关联启动」
- **打开列表里的「领克」即可**，不是领克 App 内部设置，也不需要打开「领克唤醒」
- 「领克唤醒」本身在“禁止关联启动”列表里是正常的（那表示它不允许被别的 App 关联启动，与本 App 主动唤醒领克无关）
- 该页面受系统权限 `oplus.permission.OPLUS_COMPONENT_SAFE` 保护，adb shell 和第三方 App 都不能直接打开；需要用户手动在系统设置中进入
- 该页面无法由第三方 App 打开（OPPO 权限限制），需要用户手动在系统设置中进入
- 打开「领克」后，如仍有拦截，再看「自启动 / 后台活动 / 电池优化」等设置

**已验证（2026-12-19，本机 OPPO PHY110）**：在「关联启动」页把「领克」设为开启后，`am force-stop com.lynkco.customer` 再点本应用“手动唤醒领克 App（测试）”，成功拉起：

```text
com.lynkco.customer
com.lynkco.customer:dkservice
MiuiService         isForeground=true types=0x10
DigitalKeyBgService isForeground=true types=0x10
```

日志无 `OplusAppStartupManager: prevent start`。说明“关联启动”放行后，第三方 App 冷启动领克 `MiuiService` 可行。

## 4. 当前实现说明

### 文件

| 文件 | 作用 |
| --- | --- |
| `MainActivity.kt` | 授权、选择车机、显示状态、启动/停止检测、保活设置与最近任务隐藏 |
| `WakeService.kt` | 普通 Service（`START_STICKY`，无前台通知）：BLE 扫描 → 唤醒领克 App；运行期间挂载 1×1 悬浮窗 |
| `WakeLauncher.kt` | 共用唤醒链路：`startForegroundService` 启动领克 `MiuiService` |
| `KeepAliveOverlay.kt` | 1×1 透明悬浮窗保活（无障碍 overlay 优先，普通 `SYSTEM_ALERT_WINDOW` 备用） |
| `KeepAliveA11yService.kt` | 可选无障碍服务：仅挂载 `TYPE_ACCESSIBILITY_OVERLAY`，不读取屏幕内容 |
| `BootReceiver.kt` | 开机广播恢复（仅 `monitoring == true`） |
| `WakeTileService.kt` | 快捷设置磁贴开关 |
| `Prefs.kt` | `car_name`、`car_address`、`monitoring`（后台检测状态记录）、`exclude_from_recents` |
| `WakeState.kt` | 运行状态、最近信号、最近唤醒结果；SharedPreferences 持久化最近 100 条信号/唤醒日志（点击界面可查看） |

### 选择车机

1. **检测已连接车机（推荐）**
   - 读取 GATT / GATT_SERVER 已连接设备
   - 只接受名称匹配 `^Lynk&CoVehicle[0-9]+$` 且非 classic 的设备
   - 0 个：提示先打开领克 App 连接本车钥匙
   - 1 个：保存 `car_name` + `car_address`
   - 多个：提示只连接本车后重试
2. **扫描附近车机（10 秒）**
   - `SCAN_MODE_LOW_LATENCY` 扫 10 秒
   - 只显示名称匹配 `Lynk&CoVehicle[0-9]+` 的结果
   - 按名称聚合（RPA 多地址只显示一条，取最强 RSSI）
   - 点击保存名称 + 地址

### 后台检测 / 唤醒

- `WakeService` 是普通 Service（`START_STICKY`，无前台通知）；Android 8+ 后台执行限制可能停止它，需客户端/保活手段配合
- 扫描使用 `SCAN_MODE_BALANCED`
- `ScanFilter` 同时加入：
  - 名称过滤：`setDeviceName(car_name)`（用于地址轮换）
  - 地址过滤：`setDeviceAddress(car_address)`（兼容旧地址）
- 唤醒结果确认：`WakeLauncher` 在 `startForegroundService` 后对 `MiuiService` 做一次 5 秒 `bindService` 探测；`onServiceConnected`/`onNullBinding` 视为“成功”，超时或异常视为“失败”；界面和 toast 只显示最终“唤醒成功 / 唤醒失败”，不显示中间“确认中”提示
- 匹配到车机广播后：
  - 更新 `lastSeenAt` / `lastRssi`
  - 调用：

```kotlin
Intent("com.geely.geometry.miuiservice.action")
    .setPackage("com.lynkco.customer")
startForegroundService(intent)
```

  - 失败时回退一次 `startService(intent)`，结果写入 UI
  - 暂停扫描 2 分钟（`WAKE_COOLDOWN_MS = 120_000L`），降低耗电和重复唤醒
  - 2 分钟后自动恢复扫描
- 扫描回调发现新地址时会把保存的 `car_address` 更新为新地址（兼容 RPA）
- 后台检测状态记录（持久化）：
  - `WakeService` 进入运行后写 `monitoring = true`；用户停止、未选车机、缺蓝牙权限、启动失败时写 `false`
  - 系统回收/销毁 Service 时**不**改写记录，保持“运行中”以便下次恢复（`START_STICKY` 重建或 `MainActivity.onResume()` 拉起）
  - 记录为已停止，或没有该记录（从未开启过）→ 不自动启用

### 保活与最近任务

- 后台检测状态记录：`Prefs.monitoring`（`true`/`false`/无记录），只有 `true` 才自动恢复；
- 1×1 透明悬浮窗：`KeepAliveOverlay` 在 `WakeService` 运行期间挂载（1×1、`alpha=0`、不可触摸/焦点），服务销毁时移除；
  - 无障碍服务 `KeepAliveA11yService` 已开启时优先用 `TYPE_ACCESSIBILITY_OVERLAY`，不会触发系统 `AlertWindowNotification`（不读取屏幕内容、不处理无障碍事件）；
  - 无障碍未开启或断开时保持普通 `TYPE_APPLICATION_OVERLAY`（需 `SYSTEM_ALERT_WINDOW`），自动回退；
- 开机恢复：`BootReceiver` 监听 `BOOT_COMPLETED`，仅在 `monitoring == true` 且已选车机时尝试启动 `WakeService`；
- 快捷设置磁贴：`WakeTileService`，点击切换后台检测；无 BLE 权限或未选车机时打开主界面；
- 保活设置引导：界面提供悬浮窗授权、忽略电池优化、允许自启动（打开应用详情）、最近任务锁定说明；
- 最近任务隐藏：`exclude_from_recents`，对 `ActivityManager.appTasks` 调用 `setExcludeFromRecents(true/false)`；提示先锁定最近任务再隐藏；
- 无障碍仅用于保活悬浮窗，不读屏、不自动化；
- 注意：使用普通 `TYPE_APPLICATION_OVERLAY` 时，1×1 悬浮窗会触发 Android 系统（`com.android.server.wm.AlertWindowNotification`）显示“正在其他应用的上层显示内容”提示，这不是本 App 的常驻通知，可在系统通知设置中单独关闭。

### 权限

`AndroidManifest.xml` 已声明：

- `BLUETOOTH_SCAN`（`usesPermissionFlags="neverForLocation"`）
- `BLUETOOTH_CONNECT`
- `RECEIVE_BOOT_COMPLETED`（开机恢复）
- `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`（忽略电池优化引导）
- `SYSTEM_ALERT_WINDOW`（1×1 悬浮窗保活，需用户手动授权）
- `<queries><package android:name="com.lynkco.customer" /></queries>`

## 5. 构建与安装

### 5.1 环境要点（本次踩过的坑）

- 本机 WSL 的 `/mnt/d/App/AndroidSdk` 是 **Windows 版 Android SDK**（只有 `.exe` 工具），Linux Gradle 不能用，会报：
  - `Build-tools ... missing AAPT`
  - `Installed Build Tools revision ... is corrupted`
- 本机 WSL 的 `java` 指向 `/usr/lib/jvm/java-21-openjdk-amd64`，缺少 `javac`，会报：
  - `Toolchain installation ... does not provide the required capabilities: [JAVA_COMPILER]`
- 可用 JDK 17：`/usr/lib/jvm/java-17-openjdk-amd64`（WSL）或 `D:\App\jdk-17.0.8`（Windows）
- `dl.google.com` 从 WSL Gradle 访问曾出现 TLS 握手失败；构建时临时用了阿里云镜像，构建完成后源码 `settings.gradle.kts` 已恢复为标准 `google()` / `mavenCentral()`。
- 构建在 Windows 侧完成：把项目复制到 `C:\temp\lynk-wake-build`，写 `local.properties`：
  ```properties
  sdk.dir=D\:\\App\\AndroidSdk
  ```
  然后用 Windows JDK 17 运行 `gradlew.bat`。

### 5.1.1 2026-12-19 本机（Windows `C:\Users\hy`）环境与 debug 签名

- JDK 17：`C:\Users\hy\tools\jdk-17.0.21.1+2`（Temurin 17.0.21.1）
- Android SDK：`C:\Users\hy\Android\Sdk`（cmdline-tools 19.0、platforms;android-36、build-tools;36.0.0 与 35.0.0、platform-tools）
- `local.properties`：`sdk.dir=C\:\\Users\\hy\\Android\\Sdk`（不入库）
- `adb`：WinGet 安装的 platform-tools，在 PATH 中
- debug 签名：仓库内 `keystore/lynk-wake-debug.jks`（alias `androiddebugkey`，store/key 密码 `android`），由 `app/build.gradle.kts` 的 debug signingConfig 指定；随仓库提交，任何机器 debug 构建签名一致，可互相覆盖安装
- 与旧机器 `~/.android/debug.keystore` 签名的旧包不兼容，首次切换需卸载旧版一次
- sdkmanager 在 Windows 上下载卡住时，设置 `JAVA_TOOL_OPTIONS=-Djava.net.preferIPv4Stack=true` 后重试即可

### 5.2 Windows 侧构建（推荐）

PowerShell：

```powershell
$env:JAVA_HOME = 'D:\App\jdk-17.0.8'
$env:ANDROID_HOME = 'D:\App\AndroidSdk'
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:lintDebug
```

如果 `dl.google.com` TLS 失败，可在 `settings.gradle.kts` 临时将阿里云镜像放到 `google()` 前面，或使用可用的代理/Maven 镜像。

### 5.3 WSL 侧注意

```bash
# adb 必须用 Windows 的 adb.exe
ADB=/mnt/d/App/AndroidSdk/platform-tools/adb.exe
"$ADB" devices -l
```

不要用 Linux 版 `adb` 连 USB 真机；它通常看不到 Windows 侧通过 USB 连接的手机。
如果要在 WSL 内直接跑 Linux Gradle，需另装一套 Linux Android SDK（platforms + build-tools 的 Linux 二进制）。

### 5.4 安装

```bash
ADB=/mnt/d/App/AndroidSdk/platform-tools/adb.exe
# adb.exe 是 Windows 程序，APK 路径要转成 Windows 路径
cp app/build/outputs/apk/debug/app-debug.apk /mnt/c/temp/lynk-wake-app-debug.apk
"$ADB" install -r 'C:\temp\lynk-wake-app-debug.apk'
```

启动：

```bash
"$ADB" shell am start -W -n io.github.zcteo.lynkwake.debug/io.github.zcteo.lynkwake.MainActivity
```

## 6. 车边调试步骤（按顺序）

### 第 0 步：基线与设备状态

确认：

- 手机已安装领克 App 并登录
- 领克 App 数字钥匙已绑定，App 内“接近解锁/远离上锁”已开启
- 领克 App 有附近设备、定位、后台位置、通知权限；OPPO 电池/自启动已允许（实测需要时再改）
- 手机蓝牙开启

先只验证**领克 App 自身**：站在车旁确认它自己的接近解锁/远离上锁工作正常，记录车型、手机型号、系统版本、领克 App 版本。

### 第 1 步：确认领克 App 可被强制停止后由我们唤醒

```bash
ADB=/mnt/d/App/AndroidSdk/platform-tools/adb.exe
"$ADB" shell am force-stop com.lynkco.customer
"$ADB" shell 'ps -A | grep -i lynkco'   # 应为空
```

打开 `领克唤醒`：

1. 授予“附近设备”权限；通知权限可选；
2. 点“检测已连接车机（推荐）”——此时领克 App 被强停，可能检测不到；
3. 靠近车机，点“扫描附近车机（10 秒）”，确认只出现 `Lynk&CoVehiclexxxx`；选中你的车（例如 `Lynk&CoVehicle123`，注意不要选 `LYNK&CO` 经典蓝牙）。

### 第 2 步：触发探测与唤醒

点“开始后台检测”。也可以先点“手动唤醒领克 App（测试）”确认“直接唤醒 → 领克 App 起服务/扫描”这一段链路，再测试自动探测。

观察手机：

```bash
"$ADB" logcat -c
# 拿着手机靠近/远离车机；或在 App 内看“最近车机信号 / 最近唤醒”
"$ADB" logcat -d -v time | grep -iE 'lynkwake|MiuiService|DigitalKey|SysBleScan|BluetoothLeScanner|Background started FGS|ForegroundService' | tail -120
```

期望：

1. 我们的 `WakeService` 收到车机广播；
2. 日志出现我们启动领克 action / 领克 App 进程启动；
3. 领克 App 出现：

```bash
"$ADB" shell 'ps -A | grep -i lynkco'
"$ADB" shell 'dumpsys activity services com.lynkco.customer' | grep -E 'MiuiService|DigitalKeyBgService|isForeground'
```

4. 约 20 秒内 `:dkservice` 出现 `BluetoothLeScanner ... startScan`。

### 第 3 步：验证官方接近解锁/远离上锁

- 保持手机在车旁，等领克 App 自己连接并解锁；
- 记录从“本 App 唤醒”到“车锁实际变化”的时间；
- 离开车辆，等领克 App 断开/远离并上锁；
- 回到车旁、息屏状态下重复一次；
- 先在手机刷一次领克 App 再测一次（热启动，对比冷启动 22 秒）。

### 第 4 步：需要记录的数据

每次测试记录：

- 手机 / 系统 / 领克 App 版本
- 车机名称（`Lynk&CoVehiclexxx`）、地址尾号、RSSI 时间线
- 强停领克 App 后：
  - 第一次车机广播时间
  - App 唤醒请求时间（`WakeState.lastWakeAt` / 日志）
  - 领克 `:dkservice` 首次 `startScan` 时间
  - 车锁实际变化时间
  - 官方 App 是接近解锁还是手动/未解锁
- 离开时：最后一次车机信号时间、官方上锁时间、是否出现断连/未上锁
- 屏幕状态：亮屏 / 息屏
- 电量/是否被系统限流

## 7. 常见排障

### 7.1 扫描不到车机

- 确认靠近车机，车机在广播；
- 确认名称是 `Lynk&CoVehicle` + 数字（不是 `LYNK&CO`）；
- 先打开领克 App 连接钥匙，再用“检测已连接车机（推荐）”；
- 确认 `BLUETOOTH_SCAN` 权限已授予：

```bash
"$ADB" shell dumpsys package io.github.zcteo.lynkwake.debug | grep -E 'BLUETOOTH_SCAN|BLUETOOTH_CONNECT|granted='
```

- 如果 `ScanFilter` 按名称/地址过滤导致收不到（某些 ROM 对 scan response 过滤不一致），可改为空 filter 扫描并在回调里按 `scanRecord.deviceName` 匹配；这是下一步可改点。

### 7.2 扫描到了但没有唤醒领克

看日志：

```bash
"$ADB" logcat -d -v time | grep -iE 'ForegroundServiceStartNotAllowed|SecurityException|Background start|lynkwake|MiuiService' | tail -100
```

- 若是 `ForegroundServiceStartNotAllowedException`：本 App 的 `WakeService` 已改为普通 Service（无前台通知）；从后台启动领克 FGS 可能被 Android 12+ 限制，先看 1×1 悬浮窗是否让进程处于 `floatWindow` 状态并放行，必要时实车验证/调整方案；
- 若是 `SecurityException` / `Permission Denial`：检查领克 `MiuiService` 是否仍为 exported、是否新增了权限；
- 如果 `startForegroundService` 失败但 `startService` 也失败，考虑：
  - 让用户手动打开一次领克 App；
  - 检查领克版本是否改变（重新解析 Manifest）。

### 7.3 领克 App 启动了但没解锁/没上锁

- 先看领克 App 自己是否已开启“接近解锁/远离上锁”；
- 看 `:dkservice` 是否在扫描：

```bash
"$ADB" logcat -d -v time | grep -iE 'BluetoothLeScanner|SysBleScan|connectVehicleBle|matchScanResult|onVehicleFind' | tail -100
```

- 看官方 App 是否在 `:dkservice` 里连接了车机：

```bash
"$ADB" shell 'dumpsys bluetooth_manager' | grep -iE 'Lynk|CoVehicle|Gatt|Scan' | head -80
```

- 如果领克 App 被系统省电杀掉，检查 OPPO 电池优化/自启动/后台运行设置；本 App 的 `bindService`/`startForegroundService` 只能唤醒，不能绕过系统强杀。

### 7.4 RPA 地址变化

- 现象：`Lynk&CoVehicle123` 的 MAC 地址变了；
- 当前实现同时使用名称与地址过滤，并会在新广播出现时更新地址；
- 如果名称过滤在目标 ROM 上无效（只收到旧地址过滤的结果），需要改为“空 filter + 回调按名称匹配”或维护已核对地址历史（参考 `pocket-car-control` 的 `LynkKeyLink`/`GalaxyKeyAddresses`）。

## 8. 已知风险与待验证清单

- [x] 普通第三方 UID 在 Activity 前台时调用 `startForegroundService`：ActivityManager 允许；但 OPPO `OplusAppStartupManager` 会阻止“关联启动”未放行的冷启动（见 §3.4）
- [x] 在 OPPO「关联启动」页面打开「领克」后，冷启动手动唤醒成功（2026-12-19 本机验证）
- [ ] 唤醒后领克 App 是否实际建立车机连接并执行接近解锁
- [ ] 远离时官方 App 是否仍存活并执行上锁（如果 App 被回收，需要保持绑定或改为本 App 兜底上锁，但本项目目前不做车控）
- [ ] 冷启动约 22 秒是否导致到车门前才解锁；是否需要在更早阶段唤醒（当前首次广播即唤醒）
- [ ] `ScanFilter.setDeviceName` 在 OPPO 上对 `Lynk&CoVehiclexxx` 广告是否稳定命中（特别息屏时）
- [ ] 多辆领克车同时在场时的误唤醒
- [ ] 领克 App 升级后 `MiuiService` 包名/类名/action/exported 是否变化
- [ ] 不同手机 ROM（小米/华为/OPPO/vivo/三星）后台 FGS 限制
- [ ] 电量与 `WAKE_COOLDOWN_MS` 的平衡（当前 120 秒）
- [ ] 开机后自动恢复（依赖 ColorOS 自启动开关；Android 15 对 `BOOT_COMPLETED` 启动 FGS 有额外限制，需真机验证）
- [ ] 1×1 悬浮窗实际保活收益（PHY110 已确认窗口存在：`ty=APPLICATION_OVERLAY`、1×1、`alpha=0.0`；长时间息屏待验证）
- [ ] 快捷设置磁贴（PHY110 已用 `adb shell cmd statusbar click-tile` 验证可切换后台检测）
- [ ] 最近任务隐藏与锁定并存（隐藏后 ColorOS 是否还能锁定卡片；当前默认关闭）
- [ ] `WakeService` 改为普通 Service 后更长时间/息屏后台是否存活（PHY110 已测后台约 95 秒存活、悬浮窗正常、无本应用常驻通知）
- [ ] `BootReceiver` 用 `startService` 能否在开机后恢复（未重启手机验证；Android 8+ 后台执行限制/ColorOS 自启动需实测）
- [ ] `WakeTileService` 用 `startService` 能否恢复（PHY110 后台存活时 `cmd statusbar click-tile` 成功；进程被杀/force-stop 场景未验证）
- [ ] 后台命中车机时从普通 Service 启动领克 `MiuiService` FGS 是否被 Android 12+ 拦截（未实车验证）
- [ ] 1×1 悬浮窗触发系统「正在其他应用的上层显示内容」提示（已在本机确认，非本应用通知）

### 8.1 GitHub Release 自动发布

- 工作流 `.github/workflows/release.yml`：tag 触发（`v*`），校验 `^v[0-9]+\.[0-9]+\.[0-9]+$`；
- 去掉 `v` 的版本必须等于 `app/build.gradle.kts` 的 `baseVersionName`，不一致即失败、不发布；
- Secrets：`RELEASE_KEYSTORE_BASE64`、`RELEASE_KEYSTORE_PASSWORD`、`RELEASE_KEY_ALIAS`、`RELEASE_KEY_PASSWORD`；
- release 本地/CI 签名环境变量：`RELEASE_KEYSTORE_PATH`、`RELEASE_KEYSTORE_PASSWORD`、`RELEASE_KEY_ALIAS`、`RELEASE_KEY_PASSWORD`；未设置时为 unsigned；
- 发布资产：`lynkwake-<versionName>.apk`（如 `lynkwake-0.1.0_<shortCommitId>_<yyMMDD>.apk`，GitHub Release）。

## 9. 下一步可调参数/代码点

- `WakeService.WAKE_COOLDOWN_MS`：当前 `120_000L`（2 分钟）
- 扫描模式：当前 `SCAN_MODE_BALANCED`；必要时短时 `LOW_LATENCY`
- 若名称过滤不可靠：改为空 `ScanFilter` + 回调里按 `scanRecord.deviceName`/`device.name` 匹配
- 若 FGS 启动失败：记录失败原因并考虑 `bindService` 探测（注意 `MiuiService` 实际工作在 `onStartCommand`，纯 bind 可能不够）
- 若官方 App 被回收：可在访问期间保持 `bindService` 或周期唤醒（会牺牲低功耗）
- 若 RPA 导致旧地址失效：保存最近看到的新地址，并考虑维护已核对地址历史

## 10. 版本管理

- **未正式发布前保持 `versionCode = 1` / 基础 `versionName = "0.1.0"`**（`versionName` 自动追加 `_shortCommitId_yyMMDD`，debug 再追加 `_debug`）
- 每次车边调试若需覆盖安装，用：
  ```bash
  adb.exe install -r 'C:\temp\lynk-wake-app-debug.apk'
  ```
- 正式发布或需要区分迭代时再递增版本号。
