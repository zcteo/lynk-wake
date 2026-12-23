# AGENTS.md

本项目是独立的 Android 极简工具 **领克唤醒（lynk-wake）**。开始工作前先读本文件和 `docs/HANDOFF.md`；需要核对技术依据时再读 `docs/BACKGROUND.md`。

## 1. 语言与回复

- 默认用**简体中文**回复；代码、命令、路径、标识符、错误信息保持原文。
- git commit message 必须用**中文**。

## 2. 项目定位（必须遵守）

本应用只做一件事：

> 在后台发现已绑定车机的 BLE 广播 → 唤醒领克官方 App 的数字钥匙服务，让领克 App 自己执行接近解锁 / 远离上锁。

明确不做、不要主动扩 scope：

- 除「车辆状态」页中的锁态检测外，不托管官方小组件、不读取车况、不点官方卡片、不处理官方确认弹窗；锁态检测只读托管领克官方中型卡片的车锁状态（用于已解锁时暂停唤醒），不点击/修改卡片、不读取其他车况；
- 不做穿戴/语音/米家/自动解锁/自动锁车逻辑；
- 不主动连接车机 GATT，只扫描 BLE 广播；
- 不使用无障碍读屏/自动化、不后台静默拉起 Activity；允许 1×1 透明悬浮窗保活（可选：开启无障碍服务时用 `TYPE_ACCESSIBILITY_OVERLAY`，不读取屏幕内容、不处理无障碍事件；未开启时回退 `TYPE_APPLICATION_OVERLAY`，需用户授权「显示在其他应用上层」）；
- 不修改、反编译、注入领克 App，不绕过系统权限；
- 不修改参考项目 `pocket-car-control` 或其他仓库；
- 保持简单、低功耗，新增功能前先确认是否属于上述唯一目标。

## 3. 包名、版本与依赖

- 项目目录：`/home/zzc/open/lynk-wake`
- 语言：Kotlin
- `namespace` / `applicationId`：`io.github.zcteo.lynkwake`（debug 构建 `applicationIdSuffix = ".debug"` → 实际包名 `io.github.zcteo.lynkwake.debug`；debug 同时追加 `versionName` 后缀 `_debug`）
- 应用名：`领克唤醒`（debug 构建显示 `领克唤醒Debug`，并使用橙色启动图标，`app/src/debug/res/drawable/ic_launcher.xml` 覆盖主图标）
- minSdk 31 / targetSdk 35 / compileSdk 36
- Gradle 8.13 / AGP 8.13.2 / Kotlin 2.2.20
- 版本号仅在用户明确要求时修改。
- 依赖保持最小；当前没有 AndroidX 依赖，不要无故引入。

## 4. 开发与提交流程（重要）

### 4.1 默认不提交（硬性规则）

- **没有用户在当次对话中的明确提交指令时，不要执行任何 git 写操作**：不要 `git commit`，也不要顺手 `git add` / `git reset` / `git push`。改代码、改文档、构建、安装、验证都不等于提交。
- 只有用户直接给出提交祈使句时才算明确指令，例如“提交”“commit”“提交代码”“把这些改动提交一下”。指令只对当次有效，一次指令最多 commit 一次。
- 以下说法**不算**提交指令，绝不能据此执行 `git commit`：
  - “随仓库提交”“放到仓库里”“纳入版本管理”“入库” → 只表示把文件放进仓库目录、确保不被 `.gitignore` 忽略，**不是现在 commit**；
  - “以后要发布 / 推到 GitHub”“等会提交”“准备提交” → 计划或背景说明，不是指令；
  - 只是描述改动该归到哪一类、或让在文档/README 里说明以后怎么提交。
- **有歧义就默认不提交**：拿不准对方是不是要提交时，先问“要我现在提交吗？”，不要自行解读。
- 未经明确要求，也不要 `git push`、不要改远程、不要 `--amend`、不要改写历史。
- 跑完任务后在回复里最多提示一句“改动未提交，需要的话我来提交”，不能多做。

### 4.2 收到明确提交指令后才做的事

- 提交前先 `git status --short` 和 `git diff --stat`，确认改动都属于本次任务；
- 工作区有与本任务无关的改动时，不要混入本次 commit；
- 不要提交 `build/`、`.gradle/`、`local.properties`、APK 等被忽略文件；
- commit message 用**一句简短的中文**说明改动内容，例如：`新增唤醒结果确认`；不要写“更新版本号 / 升级版本”这类废话，版本变化无需体现在提交信息中；
- 默认提交作者与上一次提交的作者保持一致；提交前读取 `git log -1 --format="%an <%ae>"`，并用 `git config --local user.name` / `git config --local user.email` 设置仓库本地默认身份，不修改全局配置；用户明确指定其他作者时，以用户指令为准。
- 文档和代码一起改时，一起提交；
- 若报 `Author identity unknown`（本机未配置 git 身份），用 `git config --local user.name` / `user.email` 配置仓库本地身份（与历史提交作者一致）后再提交，并在回复中说明；
- 提交完成后回复 commit hash；除非用户明确要求，不要 push。

## 5. 构建、验证与安装

### 5.1 环境注意（已踩坑）

- Windows 侧 Android SDK 在 `D:\App\AndroidSdk`，`adb.exe` 在 `D:\App\AndroidSdk\platform-tools\adb.exe`。
- **WSL 中 `/mnt/d/App/AndroidSdk` 是 Windows 版 SDK（只有 `.exe` 工具）**，Linux Gradle 不能直接用于构建，会报 `missing AAPT` / `Installed Build Tools revision ... is corrupted`。
- 当前机器 WSL 的默认 `java`（JDK 21 运行时）没有 `javac`，会报 `Toolchain ... does not provide ... [JAVA_COMPILER]`；构建使用 JDK 17：
  - WSL：`/usr/lib/jvm/java-17-openjdk-amd64`
  - Windows：`D:\App\jdk-17.0.8`
- 在 WSL 中运行 adb 必须使用 Windows 的 `adb.exe`，不要用 Linux 版 adb 连 USB 真机。
- Windows 侧已有一套可构建副本（如存在）：`C:\temp\lynk-wake-build`，其中 `local.properties` 写：
  ```properties
  sdk.dir=D\:\\App\\AndroidSdk
  ```
- 若 `dl.google.com` 从 WSL Gradle 访问 TLS 失败，可临时使用阿里云镜像完成构建；**提交前 `settings.gradle.kts` 要恢复为标准 `google()` / `mavenCentral()`**。

### 5.2 构建命令

Windows PowerShell（推荐）：

```powershell
$env:JAVA_HOME = 'D:\App\jdk-17.0.8'
$env:ANDROID_HOME = 'D:\App\AndroidSdk'
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:lintDebug
```

WSL 中若从 Windows 侧调用，可用：

```bash
cmd.exe /c "set \"JAVA_HOME=D:\App\jdk-17.0.8\" && gradlew.bat :app:lintDebug :app:assembleDebug --console=plain --no-daemon"
```

（需在 Windows 可访问的项目副本中运行，WSL 路径需先复制到如 `C:\temp\lynk-wake-build`。）

APK 输出：

```text
app/build/outputs/apk/debug/app-debug.apk
```

### 5.3 安装与启动

```bash
ADB=/mnt/d/App/AndroidSdk/platform-tools/adb.exe
cp app/build/outputs/apk/debug/app-debug.apk /mnt/c/temp/lynk-wake-app-debug.apk
"$ADB" install -r 'C:\temp\lynk-wake-app-debug.apk'
"$ADB" shell am start -W -n io.github.zcteo.lynkwake.debug/io.github.zcteo.lynkwake.MainActivity
```

### 5.4 真机验收要求

- 每次功能改动至少通过 `:app:assembleDebug` 和 `:app:lintDebug`。
- 涉及唤醒链路的改动，必须在真机上验证并记录结果：
  - 领克 App 版本、手机型号/系统版本；
  - 手动唤醒结果：`唤醒结果：成功` / `失败`；
  - 领克主进程、`:dkservice`、`MiuiService`、`DigitalKeyBgService` 的启动情况；
  - 车边验证要单独记录（接近解锁、远离上锁、耗时、屏幕状态）。
- 只有编译/日志而没有实车结果时，要明确写“未在实车验证”。

### 5.5 签名（debug / release）

- debug 构建固定使用仓库内 `keystore/lynk-wake-debug.jks`（`app/build.gradle.kts` 已配置），不要改回 `~/.android/debug.keystore`，否则后续无法覆盖安装；
- 该共享 debug key 随仓库提交，仅用于调试，**不得用于正式发布**；release 签名材料（keystore、密码）不提交。
- release 签名由环境变量提供：`RELEASE_KEYSTORE_PATH`、`RELEASE_KEYSTORE_PASSWORD`、`RELEASE_KEY_ALIAS`、`RELEASE_KEY_PASSWORD`；未设置时 release 产物保持 unsigned。

### 5.6 GitHub Actions 自动发布

- 工作流：`.github/workflows/release.yml`
- 触发：推送 tag（`v*`）；工作流内再严格校验 tag 必须匹配 `vX.Y.Z`；
- 校验：去掉 `v` 后必须与 `app/build.gradle.kts` 的 `baseVersionName` 完全一致，否则工作流失败，不构建、不发布；
- 构建：JDK 17 + Android SDK 36，执行 `:app:lintRelease :app:assembleRelease`，用 `RELEASE_KEYSTORE_BASE64` 解码出的 release keystore 签名；
- 发布：创建 GitHub Release 并上传 `lynkwake-<versionName>.apk`；
- 必需 Secrets：`RELEASE_KEYSTORE_BASE64`、`RELEASE_KEYSTORE_PASSWORD`、`RELEASE_KEY_ALIAS`、`RELEASE_KEY_PASSWORD`（均不提交到仓库）。

## 6. 已确认的关键技术事实（2026-12-19，领克 4.3.3 / OPPO PHY110 Android 17）

### 6.1 领克官方 App 唤醒入口

- 包名：`com.lynkco.customer`
- 导出服务：

```text
com.lynkco.customer/com.ecarx.blekey.thirdadapter.service.MiuiService
```

  - `exported=true`，无自定义权限
  - action：`com.geely.geometry.miuiservice.action`
  - `foregroundServiceType=0x10`（connectedDevice）
- 内部服务：

```text
com.lynkco.customer/com.geely.snc.digitalkey.base.service.DigitalKeyBgService
```

  - `exported=false`，运行在 `:dkservice`，由领克 App 自己启动，第三方不能直接绑定。
- 正确调用方式（已验证）：
  ```kotlin
  Intent("com.geely.geometry.miuiservice.action")
      .setPackage("com.lynkco.customer")
  startForegroundService(intent)
  ```
- 普通 `startService` 在 Android 12+ 后台会被 `Background start not allowed` 拒绝。
- 领克 App 冷启动后约 22 秒开始 BLE 扫描（`SysBleScanImpl`，约 20 秒扫描 / 7 秒间隔）。

### 6.2 唤醒结果判定

- `WakeLauncher` 在 `startForegroundService` 后对 `MiuiService` 做一次 5 秒 `bindService` 探测；
- `onServiceConnected` / `onNullBinding` → 显示 `唤醒结果：成功` / toast `唤醒成功`；
- 超时或异常 → 显示 `唤醒结果：失败` / toast `唤醒失败`；
- 不显示中间“确认中”提示；
- 该结果只表示**领克服务被系统创建**，不表示车辆已解锁。

### 6.3 车机 BLE 名称

- 数字钥匙广播名格式：`Lynk&CoVehicle[数字]`，例如 `Lynk&CoVehicle123`；
- 同一辆车可能有多个 MAC（RPA 地址轮换），名称不变；
- 经典蓝牙 `LYNK&CO` 是车机主机，**不是数字钥匙**；
- 车机选择有两种方式：
  - **检测已连接车机（推荐）**：读系统 `BluetoothManager.getConnectedDevices(GATT / GATT_SERVER)`，按名称正则 `^Lynk&CoVehicle[0-9]+$` 过滤、排除 classic，恰好一个才接受；
  - **扫描附近车机（10 秒）**：只显示名称匹配的设备，按名称聚合取最强 RSSI。
- 后台扫描保存 `car_name` + `car_address`，同时使用名称过滤和地址过滤，并在发现新地址时更新地址以兼容 RPA。
- 参考项目 `pocket-car-control` 的做法见 `docs/BACKGROUND.md`；本项目不复制其小组件/车控逻辑。

### 6.4 OPPO / ColorOS 关联启动限制

- 若领克 App 被强停/未运行，OPPO `OplusAppStartupManager` 默认会阻止来自本 App 的 `startForegroundService` 和 `bindService`（日志 `Type ss` / `Type bs`）。
- 解决方式：用户手动进入 OPPO 系统设置的 **「关联启动」** 页面，打开列表中的 **「领克」**。
  - 页面：`com.oplus.battery/com.oplus.startupapp.view.AssociateStartActivity`
  - 该页面受 `oplus.permission.OPLUS_COMPONENT_SAFE` 保护，普通 App 和 adb shell 都不能直接打开。
  - **不是**在领克 App 内部设置里，也**不要**去打开「领克唤醒」。
- 已验证：在关联启动页打开「领克」后，强制停止领克 App，再从本 App 手动唤醒可以成功启动领克主进程、`:dkservice`、`MiuiService`、`DigitalKeyBgService`。
- 若领克 App 已经在后台存活，再次触发 action 是允许的。
- 不要尝试用无障碍/悬浮窗/签名权限绕过该限制（1×1 透明悬浮窗/无障碍服务仅用于保活，不用于绕过关联启动限制）。

### 6.5 保活策略（无障碍仅用于保活悬浮窗）

- 后台服务：`WakeService` 为普通 Service（`START_STICKY`，亮屏无常驻通知）；息屏时临时提升为 `connectedDevice` 前台服务（静默通知，亮屏时 `stopForeground(STOP_FOREGROUND_REMOVE)` 撤销），以避免后台扫描降级；提升失败时捕获异常并退回普通 Service，但回退不保证继续扫描或存活。扫描参数由系统决定，AOSP 默认 `SCREEN_OFF_BALANCED` 为 183 ms / 730 ms，PHY110 实测控制器最终调整为 160 ms / 3200 ms，不要把默认值当作保证；
  - 息屏后台提升可使用用户授权的「忽略电池优化」豁免（本机三轮记录为 `SYSTEM_ALLOW_LISTED`）。不要只依赖悬浮窗豁免：Android 15+ 要求实际可见的 `TYPE_APPLICATION_OVERLAY`，无障碍 overlay 不计入该条件；
  - OPPO / ColorOS 还需将本应用「应用详情 → 耗电管理」设为「完全允许后台行为」（部分版本叫「允许后台活动」）。这与 Android 电池优化豁免是两项设置；仅后者不能阻止 `OplusHansManager` 冻结应用、代理暂停 BLE。两项均开启后本机三轮息屏/亮屏通过，详见 `docs/HANDOFF.md` §2.5；
  - 用户明确要求没有前台服务常驻通知：保留息屏临时提升、亮屏撤销，不替换为检测期间持续前台服务；
  - 由于普通 Service 受 Android 8+ 后台执行限制，开机广播/磁贴里 `startService` 可能被系统拒绝；真机已确认后台约 95 秒仍存活、悬浮窗正常，Boot 未实测
- 后台检测状态记录：`Prefs.monitoring`；只有记录为 `true` 才自动恢复，无记录/已停止不恢复；
- 1×1 透明悬浮窗保活：`KeepAliveOverlay`，`WakeService` 运行期间挂载、销毁时移除（1×1、`alpha=0`、不可触摸/焦点）：
  - 无障碍服务 `KeepAliveA11yService` 已开启并连接时，优先用 `TYPE_ACCESSIBILITY_OVERLAY`，不触发系统「正在其他应用的上层显示内容」提示（不读取屏幕内容、不配置无障碍事件类型）；
  - 无障碍未开启/断开时，保持原方案 `TYPE_APPLICATION_OVERLAY`（需 `SYSTEM_ALERT_WINDOW`）；
  - 两者通过 `KeepAliveOverlay.sync()` 自动切换，`onUnbind/onDestroy` 时回退普通悬浮窗；
- 开机恢复：`BootReceiver`（`RECEIVE_BOOT_COMPLETED`），仅在 `monitoring == true` 且已选车机时启动 `WakeService`；
- 快捷设置磁贴：`WakeTileService`（`BIND_QUICK_SETTINGS_TILE`），点击切换后台检测；无权限/未选车机时打开 App；
- 保活引导：界面提供悬浮窗授权、电池优化豁免（`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`，明确后台运行仍需单独确认，说明弹窗可打开系统应用详情）、允许自启动和最近任务锁定说明；
- 最近任务隐藏：`Prefs.exclude_from_recents`，开启后对所有 `ActivityManager.appTasks` 调用 `setExcludeFromRecents(true)`；提示用户先锁定再隐藏；
- 明确不做：无障碍读屏/自动化、特殊权限/Shizuku、后台静默拉起。

### 6.6 车辆锁态检测（2026-12-23）

- 目的：车辆已解锁时不要每 2 分钟持续唤醒领克 App（耗电）。用户可在首页「车辆状态」页绑定领克官方桌面中型卡片（`com.lynkco.vehicle.widget.ListWidgetProvider`）。
- 实现：`LynkCardMonitor` 使用 `AppWidgetHost`（`HOST_ID = 0x4c57`）只读托管已授权的 card，`createView` 后 `startListening`；除「车辆状态」页只读展示外不把视图加入其他窗口，不点击、不修改卡片。
- 锁态解析：遍历 `fr_unlock` / `fr_window` / `fr_kjck` / `fr_ccqk` 槽位，优先用官方锁图标（`ic_ck_js_off*`/`ic_ck_js_on*`、`icon_usp_car_control_lock_close/open`）的 96×96 像素与当前图标比对，其次用 contentDescription（「车门已解锁」等）；冲突或无法识别为 `UNKNOWN`，不猜测。
- 暂停规则：卡片显示 `UNLOCKED` 时 `WakeService` 暂停自动唤醒（仍保持低功耗 BLE 扫描，不停止扫描）；卡片显示 `LOCKED` 时恢复；解锁暂停期间车机蓝牙信号持续 `UNLOCK_SIGNAL_LOST_MS = 60_000L` 消失后恢复。未绑定卡片或锁态未知时保持原唤醒逻辑。
- 绑定流程：`AppWidgetManager.bindAppWidgetIdIfAllowed` 失败时启动 `ACTION_APPWIDGET_BIND` 系统授权页；Manifest 声明 `BIND_APPWIDGET`（`tools:ignore="ProtectedPermissions"`）；绑定/解绑后通过 `WakeService.ACTION_RELOAD_CARD` 通知运行中的服务重建卡片会话。
- 界面展示：仅「车辆状态」页面只读展示同一个 `AppWidgetHostView`（155dp 高，拦截触摸不转发给官方按钮），位置在绑定/移除按钮之后、说明之前；`LynkCardMonitor` 进程内单实例，Activity 与 WakeService 共用同一 host。
- 首页与「车辆状态」页：首页只有一个「车辆状态」入口（原「选择车机」与「车辆锁态检测」合并）；首页锁态只显示「已锁定 / 已解锁」；已绑定时只显示「移除卡片绑定」，未绑定时只显示「绑定领克官方卡片」；「扫描附近车机」结果用弹窗显示。
- 2026-12-23 本机 debug 验证：`AllowBindAppWidgetActivity` 授权弹窗、`dumpsys appwidget` 绑定到 hostId `0x4c57`、`LynkCard: card lock state -> LOCKED`、页面只读展示官方卡片均正常；`WakeService` 测试后已关闭。解锁/锁定切换与暂停/恢复时序尚未在实车验证。

## 7. 代码结构

| 文件 | 职责 |
| --- | --- |
| `app/src/main/java/io/github/zcteo/lynkwake/MainActivity.kt` | 权限、车辆状态（车机选择 / 扫描结果弹窗 / 锁态检测与卡片预览）、后台检测开关、保活设置、手动唤醒、唤醒结果展示 |
| `WakeService.kt` | 普通 Service（`START_STICKY`）：按名称+地址扫描 BLE；息屏时临时提升为 `connectedDevice` 前台服务（亮屏撤销）；发现车机广播后调用 `WakeLauncher`；唤醒后暂停扫描 2 分钟；车辆已解锁时暂停唤醒（卡片锁定或信号消失 1 分钟后恢复）；运行期间挂载 1×1 悬浮窗 |
| `LynkCardMonitor.kt` | 只读托管领克官方中型卡片（`AppWidgetHost`），绑定/解绑与锁态解析（图标像素 + contentDescription） |
| `WakeLauncher.kt` | 共用唤醒链路：`startForegroundService` + 5 秒 `bindService` 成功确认 |
| `KeepAliveOverlay.kt` | 1×1 透明悬浮窗保活（无障碍 overlay 优先，普通 `SYSTEM_ALERT_WINDOW` 备用） |
| `KeepAliveA11yService.kt` | 可选无障碍服务：仅挂载 `TYPE_ACCESSIBILITY_OVERLAY`，不读屏 |
| `BootReceiver.kt` | 开机广播恢复（仅 `monitoring == true`） |
| `WakeTileService.kt` | 快捷设置磁贴开关 |
| `Prefs.kt` | `car_name`、`car_address`、`monitoring`（后台检测状态记录）、`widget_id`（领克卡片绑定 id）、`exclude_from_recents` |
| `WakeState.kt` | 运行状态、最近信号、最近唤醒结果（`lastWakeSuccess` 为空/成功/失败）、卡片锁态与解锁暂停标记、持久化最近 100 条信号/唤醒日志（SharedPreferences） |
| `AndroidManifest.xml` | BLE/前台服务（connectedDevice）/开机/电池优化/悬浮窗/BIND_APPWIDGET 权限、`<queries>` 包可见性、`WakeService`、`BootReceiver`、`WakeTileService` |
| `.github/workflows/release.yml` | tag 触发自动发布（校验 tag 与 `baseVersionName`，签名、lint、创建 GitHub Release） |
| `docs/HANDOFF.md` | 交接、构建环境、车边调试步骤、排障、待验证清单 |
| `docs/BACKGROUND.md` | 参考项目与真机 adb 证据 |

## 8. 常用 adb 验证命令

```bash
ADB=/mnt/d/App/AndroidSdk/platform-tools/adb.exe

# 设备
"$ADB" devices -l

# 本应用版本
"$ADB" shell dumpsys package io.github.zcteo.lynkwake.debug | grep -E 'versionName|versionCode'

# 领克进程/服务
"$ADB" shell 'ps -A | grep -i lynkco'
"$ADB" shell 'dumpsys activity services com.lynkco.customer' | grep -E 'MiuiService|DigitalKeyBgService|isForeground'

# 领克 BLE 扫描是否启动（等待约 22 秒）
"$ADB" logcat -d -v time | grep -iE 'BluetoothLeScanner|SysBleScan|MiuiService|DigitalKeyBgService|OplusAppStartupManager' | tail -80

# 领克车机蓝牙名称线索
"$ADB" shell dumpsys bluetooth_manager | grep -iE 'Lynk|CoVehicle' | head -40
```

## 9. 安全与隐私

- 日志、截图、文档中移除 VIN、车牌、位置、设备地址、密钥等敏感信息；示例名称用 `Lynk&CoVehicle123` 之类占位，不要写真实尾号或 MAC。
- 不提交 release 签名材料（release keystore、密码等）、本地诊断原件、厂商 APK 等；`local.properties`、APK、build 输出不入库。`keystore/lynk-wake-debug.jks` 是例外（公开的共享 debug key，见 5.5）。
- 不要未经用户要求执行 `am force-stop`、`pm clear`、卸载等影响用户手机数据的操作；调试需要时先说明。

## 10. 开工前检查清单

1. `git status -sb` 与 `git log --oneline -3`，确认当前分支（`master`）和工作区状态；
2. 阅读 `docs/HANDOFF.md` 的相关章节；
3. 确认需求没有超出第 2 节的极简定位；
4. 改动完成后统一构建 + lint + 真机验证；**是否提交以用户明确指令为准，不要私自提交**。
