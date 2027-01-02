# AGENTS.md

本项目是独立的 Android 极简工具 **领克唤醒（lynk-wake）**。开工前先读本文件和 `docs/HANDOFF.md`；核对技术依据见 `docs/BACKGROUND.md`；当前新方向（方案二：独立数字钥匙接管）见 `docs/DIRECT_DIGITAL_KEY.md`。

## 1. 语言与回复

- 默认用**简体中文**回复；代码、命令、路径、标识符、错误信息保持原文。
- git commit message 必须用**中文**。

## 2. 项目定位（必须遵守）

### 2.1 当前新方向：方案二 独立数字钥匙（2027-01-02 用户明确授权，优先推进）

- 用户已明确授权修改本文件中的范围限制，并要求按方案二推进：先在 **有 root 的设备**上反编译/分析/调试领克 App 与相关系统服务，提取数字钥匙协议、密钥/证书与登录链路；最终由本项目自己实现独立数字钥匙，让后续未 root 手机不依赖官方 App、OPPO 系统数字钥匙白名单或 root 即可使用。
- 本方向允许在开发/研究阶段反编译、注入、hook、备份官方 App 数据、修改测试机系统组件/白名单；允许连接车机 GATT、实现解锁/上锁/接近解锁等车控逻辑。具体计划、已有反编译结论和 root 机执行步骤见 `docs/DIRECT_DIGITAL_KEY.md`。
- 既有「唤醒官方 App + 官方卡片 + 自动锁车」链路保留，作为独立数字钥匙未完成/失败时的回退；最终实现后按新方案更新第 6 节技术事实与验收要求。
- 隐私与提交限制仍适用：不得提交厂商 APK、反编译产物、密钥/证书、账号 token、真实 VIN、设备地址等敏感信息；未收到明确提交指令仍不执行 git 写操作。

### 2.2 既有唤醒功能的边界（仅适用于旧的「唤醒官方 App」链路）

旧功能只做一件事：

> 在后台发现已绑定车机的 BLE 广播 → 唤醒领克官方 App 的数字钥匙服务，让领克 App 自己执行接近解锁 / 远离上锁。

旧功能不做、不扩 scope（以下限制仅约束旧唤醒链路，**不限制 2.1 的方案二新方向**）：

- 除「车辆状态」页的锁态检测与默认关闭的「自动锁车」外，不托管官方小组件、不读取车况、不点官方卡片、不处理官方确认弹窗；锁态检测读取领克官方中型卡片车锁状态，以及用户手选的车机主机经典蓝牙连接状态，默认开启的「暂停唤醒」开关用于控制已解锁或主机连接时是否暂停唤醒。「自动锁车」必须由用户显式开启（默认关闭），仅在数字钥匙广播从有到无、卡片仍显示已解锁且主机未连接时，程序化点击官方卡片锁定按钮，并只确认标题匹配上锁的官方弹窗；其他情况下不点击/修改卡片。
- 不做穿戴/语音/米家/自动解锁逻辑；不做脱离官方卡片的手动车控，自动锁车只点击官方卡片已有的锁定按钮。
- 不主动连接车机 GATT，只扫描 BLE 广播。
- 不使用无障碍读屏/自动化、不后台静默拉起 Activity；仅允许 1×1 透明悬浮窗保活（无障碍开启时用 `TYPE_ACCESSIBILITY_OVERLAY`，否则 `TYPE_APPLICATION_OVERLAY`）。
- 不修改/反编译/注入领克 App，不绕过系统权限，不修改参考项目 [`pocket-car-control`](https://github.com/zjs215/pocket-car-control) 或其他仓库。（方案二已由用户另行授权突破这些限制，见 2.1）
- 保持简单、低功耗，新增功能前先确认是否属于当前目标。

## 3. 包名、版本与依赖

- 语言：Kotlin。
- `namespace` / `applicationId`：`io.github.zcteo.lynkwake`；debug 追加 `.debug` 包名与 `_debug` 版本后缀，应用名「领克唤醒Debug」。
- 应用名：`领克唤醒`；minSdk 31 / targetSdk 35 / compileSdk 36。
- Gradle 8.13 / AGP 8.13.2 / Kotlin 2.2.20。
- 无 AndroidX 依赖，保持最小依赖；版本号仅在用户明确要求时修改。

## 4. 开发与提交流程

### 4.1 默认不提交（硬性规则）

- **没有用户在当次对话中的明确提交指令时，不执行任何 git 写操作**：不要 `git commit`、`git add`、`git reset`、`git push`。改代码、改文档、构建、安装、验证都不等于提交。
- 只有“提交”“commit”“提交代码”“把这些改动提交一下”等直接祈使句才算指令；一次指令最多 commit 一次。
- “随仓库提交”“放到仓库里”“纳入版本管理”“以后发布”“等会提交”等不算提交指令；“随仓库提交/放仓库”只表示文件放进仓库且不被 `.gitignore` 忽略。
- 有歧义先问“要我现在提交吗？”，不要自行解读。
- 未经明确要求，不 push、不改远程、不 `--amend`、不改写历史。
- 任务结束后最多提示一句“改动未提交，需要的话我来提交”。

### 4.2 收到明确提交指令后

- 先 `git status --short`、`git diff --stat`，只提交本任务改动；不提交 `build/`、`.gradle/`、`local.properties`、APK。
- commit message 用一句简短中文，如 `新增唤醒结果确认`；不写“更新版本号”之类废话，版本变化无需体现在提交信息中。
- 作者与历史提交一致：读取 `git log -1 --format="%an <%ae>"`，用 `git config --local user.name/email` 设置仓库本地身份（不改全局）。报 `Author identity unknown` 时同样配置并在回复中说明。
- 文档与代码一起提交；完成后回复 commit hash，默认不 push。

## 5. 构建、验证与安装

### 5.1 环境

- 各机器环境不同，不写死路径：使用本机 JDK 17 的 `JAVA_HOME` 与 Android SDK 的 `ANDROID_HOME`，或在未提交的 `local.properties` 中设置 `sdk.dir`。
- Android Studio 终端可直接使用其自带 JDK/JBR 与已配置的 SDK；命令行构建使用 Gradle wrapper（Windows `gradlew.bat`，macOS/Linux `./gradlew`）。
- `adb` 使用本机 Android SDK 的 `platform-tools/adb`（加入 `PATH` 或按本机路径调用）。
- WSL 中如果 Android SDK 是 Windows 版（只有 `.exe` 工具），Linux Gradle 不能使用（`missing AAPT` / build-tools corrupted），且 WSL 默认 `java` 可能缺 `javac`；需在 Linux 侧安装 JDK 17 + Linux 版 SDK，或改在 Windows / Android Studio 终端构建。WSL 连接真机时使用能访问 USB 设备的 `adb`（Windows 侧构建则用 Windows 的 `adb.exe`）。
- 若下载依赖出现 TLS 失败，可临时使用可用镜像，**提交前 `settings.gradle.kts` 恢复为标准 `google()` / `mavenCentral()`**。

### 5.2 构建与安装

先按本机环境设置 JDK 与 SDK（占位符请替换为本机实际路径）：

Windows PowerShell：

```powershell
$env:JAVA_HOME = '<JDK 17 路径>'
$env:ANDROID_HOME = '<Android SDK 路径>'
.\gradlew.bat :app:assembleDebug :app:lintDebug
```

macOS / Linux：

```bash
export JAVA_HOME='<JDK 17 路径>'
export ANDROID_HOME='<Android SDK 路径>'
./gradlew :app:assembleDebug :app:lintDebug
```

（已在 `local.properties` 配置 `sdk.dir` 时可不设 `ANDROID_HOME`。）

APK 输出：`app/build/outputs/apk/debug/app-debug.apk`

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -W -n io.github.zcteo.lynkwake.debug/io.github.zcteo.lynkwake.MainActivity
```

### 5.3 真机验收要求

- 每次功能改动至少通过 `:app:assembleDebug` 和 `:app:lintDebug`。
- 涉及唤醒链路的改动需在真机验证并记录：领克 App 版本、手机型号/系统版本、手动唤醒结果（`成功/失败`）、领克主进程 `:dkservice` `MiuiService` `DigitalKeyBgService` 启动情况；车边验证单独记录（接近解锁、远离上锁、耗时、屏幕状态）。
- 只有编译/日志而无实车结果时，明确写“未在实车验证”。

### 5.4 签名与发布

- debug 固定使用仓库内 `keystore/lynk-wake-debug.jks`（不得用于正式发布）；release 签名材料不提交。
- release 签名由环境变量 `RELEASE_KEYSTORE_PATH`、`RELEASE_KEYSTORE_PASSWORD`、`RELEASE_KEY_ALIAS`、`RELEASE_KEY_PASSWORD` 提供；未设置时保持 unsigned。
- `.github/workflows/release.yml`：push `vX.Y.Z` tag 触发，去掉 `v` 后必须等于 `app/build.gradle.kts` 的 `baseVersionName`；执行 `:app:lintRelease :app:assembleRelease`，用 `RELEASE_KEYSTORE_BASE64` 等 Secrets 签名，发布 `lynkwake-<versionName>.apk`。

## 6. 关键技术事实（领克 4.3.3 / OPPO PHY110 Android 17）

### 6.1 唤醒入口与结果判定

- 包名 `com.lynkco.customer`；导出服务 `com.ecarx.blekey.thirdadapter.service.MiuiService`（`exported=true`、无自定义权限、action `com.geely.geometry.miuiservice.action`、`foregroundServiceType=0x10`）。
- 正确调用：`Intent("com.geely.geometry.miuiservice.action").setPackage("com.lynkco.customer")` + `startForegroundService`；普通 `startService` 后台会被 Android 12+ 拒绝。
- 内部 `com.geely.snc.digitalkey.base.service.DigitalKeyBgService`（`exported=false`，`:dkservice`，由领克 App 自己启动）；冷启动约 22 秒后开始 BLE 扫描（约 20 秒扫描 / 7 秒间隔）。
- `WakeLauncher`：`startForegroundService` 后对 `MiuiService` 做一次 5 秒 `bindService` 探测；`onServiceConnected`/`onNullBinding` = `唤醒结果：成功`，超时/异常 = `失败`；无中间“确认中”。结果只表示领克服务被系统创建，不代表车辆已解锁。

### 6.2 数字钥匙与车机主机

- 数字钥匙：LE 广播名 `Lynk&CoVehicle[数字]`（如 `Lynk&CoVehicle123`），同一辆车可能有多个 RPA MAC，名称不变。
- 车机主机：经典/双模蓝牙 `LYNK&CO`，**不是数字钥匙**。
- 「数字钥匙」页选择方式：**检测已连接数字钥匙**（`BluetoothManager.getConnectedDevices(GATT/GATT_SERVER)`，正则 `^Lynk&CoVehicle[0-9]+$` 过滤、排除 classic，恰好一个才接受）；**扫描附近数字钥匙**（10 秒，按名称聚合取最强 RSSI；扫描时副标题倒计时 `正在扫描 · N 秒（点击停止）`，结果名称与 RSSI 直接显示在扫描项下方并可点击选择；10 秒无结果显示「附近未发现领克数字钥匙」；不弹窗）。
- 「数字钥匙」页第一项「当前数字钥匙」保持不可点击；第二项「系统关联（息屏检测）」保留且可点击，但只允许关联第一项已选择的钥匙：未选第一项时只提示，未关联时点击发起系统关联（系统选择器仍需用户确认一次），已关联时点击弹确认解除；换第一项钥匙时替换旧关联。选择第一项钥匙后，Android 13+ 且支持 `FEATURE_COMPANION_DEVICE_SETUP` 的系统自动发起关联；不支持或取消失败不影响 BLE 扫描。**关联必须在车辆附近进行**：系统选择器需要现场扫描到数字钥匙广播，界面副标题、弹窗说明与使用说明必须写明；关联请求只按第一项当前钥匙名称精确过滤（不按易轮换的 RPA 地址过滤；第一项无名称时才退回 `Lynk&CoVehicle[0-9]+` 通用名称），返回后用当前第一项名称校验，不一致则回滚并提示。
- 后台扫描保存 `car_name` + `car_address`，同时使用名称和地址过滤，发现新地址时更新地址以兼容 RPA。

### 6.3 OPPO / ColorOS 关联启动限制

- 领克 App 被强停/未运行时，OPPO `OplusAppStartupManager` 默认拦截本 App 的 `startForegroundService` / `bindService`。
- 解决：用户手动进系统设置「关联启动」（`com.oplus.battery/com.oplus.startupapp.view.AssociateStartActivity`，受 `oplus.permission.OPLUS_COMPONENT_SAFE` 保护，App/adb 无法直接打开）打开 **「领克」**；不是领克 App 内设置，也不要打开「领克唤醒」。
- 放行后冷启动可成功拉起领克主进程、`:dkservice`、`MiuiService`、`DigitalKeyBgService`；领克已在后台时再次触发允许。不要用无障碍/悬浮窗绕过该限制。

### 6.4 保活与扫描

- `WakeService` 是普通 Service（`START_STICKY`，亮屏无常驻通知）；息屏临时提升为 `connectedDevice` 前台服务（静默通知），亮屏 `stopForeground(STOP_FOREGROUND_REMOVE)` 撤销；提升失败捕获异常退回普通 Service（不保证继续扫描/存活）。
- BLE 扫描使用 PendingIntent 版 `BluetoothLeScanner.startScan(filters, settings, PendingIntent)`（`SCAN_MODE_BALANCED`，名称/地址过滤），结果与错误由 `WakeService` 动态注册的 `RECEIVER_NOT_EXPORTED` 接收器处理（`EXTRA_LIST_SCAN_RESULT` / `EXTRA_ERROR_CODE`）；`stopScan` 用同一 `PendingIntent`，每次 `startScan` 前先 `stopScan` 清理进程被杀后可能残留的扫描。原因：本机 ColorOS 息屏会挂起回调式 `ScanCallback` 扫描（即使 FGS 已提升），实测 PendingIntent 扫描 + 息屏 FGS 组合息屏 4 分钟 `Suspended` 不增长；空 filter 会被系统拒绝息屏扫描（`Cannot start unfiltered scan in screen-off`），必须保留名称/地址过滤。
- 息屏后台提升需用户授权「忽略电池优化」；ColorOS 还需在应用详情「耗电管理」设为「完全允许后台行为」。两项独立。本机实测息屏扫描参数会由控制器调整（约 160 ms / 3200 ms），不要把 AOSP 默认值当保证。
- 后台检测状态记录 `Prefs.monitoring`：只有 `true` 才自动恢复；`BootReceiver` 仅在 `monitoring == true` 且已选车机时启动；`WakeTileService` 切换检测。
- 1×1 透明悬浮窗 `KeepAliveOverlay`：无障碍 `KeepAliveA11yService` 已连接时优先 `TYPE_ACCESSIBILITY_OVERLAY`，否则 `TYPE_APPLICATION_OVERLAY`（需 `SYSTEM_ALERT_WINDOW`）；`KeepAliveOverlay.sync()` 自动切换；不读屏、不处理无障碍事件。
- 保活引导含悬浮窗、电池优化豁免、允许自启动、最近任务锁定、快捷开关唤起、最近任务隐藏（`Prefs.exclude_from_recents`）；后台运行/自启动/锁定需手动确认。明确不做无障碍读屏、特殊权限/Shizuku、后台静默拉起。

### 6.5 车辆状态（卡片锁态 + 主机蓝牙）

- **卡片锁态**：`LynkCardMonitor` 用 `AppWidgetHost`（`HOST_ID = 0x4c57`）托管领克中型卡片 `com.lynkco.vehicle.widget.ListWidgetProvider`；`createView` 后 `startListening`；仅「车辆状态」页展示同一 `AppWidgetHostView`（155dp，`dispatchTouchEvent` 拦截真实触摸，默认只读）。解析 `fr_unlock` / `fr_window` / `fr_kjck` / `fr_ccqk` 槽位：优先官方锁图标（`ic_ck_js_off*`/`ic_ck_js_on*`、`icon_usp_car_control_lock_close/open`）96×96 像素比对，其次 contentDescription；冲突/无法识别为 `UNKNOWN`。绑定失败走 `ACTION_APPWIDGET_BIND`（Manifest `BIND_APPWIDGET`）；绑定/解绑用 `WakeService.ACTION_RELOAD_CARD`。
  - **自动锁车（默认关闭）**：`Prefs.departure_lock` 默认 `false`，在「车辆状态」页开关开启。解锁暂停后先至少见过一次出现信号（`pausedSignalSeen`；BLE 广播或系统关联 appeared，进入暂停时若系统关联最后状态为 appeared 则继承），随后：
    - 系统关联已建立且观察正常：严格等待系统关联 BLE `disappeared`（`WakeState.companionLostAt > 出现时间`）后连续 `DEPARTURE_SIGNAL_LOST_MS = 10_000L` 无任一出现信号（BLE/系统关联），期间任一路出现则取消/重置；`BT_DISCONNECTED` 不作为离车依据；
    - 系统关联未建立/观察不可用：退回应用 BLE 扫描 `10_000L` 无广播判定（`scanning == true`）。
    且主机蓝牙未连接（主机查询已完成）、卡片仍为 `UNLOCKED` 时，调用 `LynkCardMonitor.requestLock`：后台无窗口时先手动 measure/layout（参考 `pocket-car-control`），点击 `fr_unlock` 槽位内可点击目标（`performClick`），若出现 `verify` 弹窗仅标题匹配上锁（`确认上锁车辆`·`确认锁车`·`确认锁定车辆`·`确认上锁车门`·`确认上锁`·`确认闭锁车辆`·`确认闭锁`）才点击 `tv_verify`，等待卡片变为 `LOCKED` 最多 15 秒；失败/超时或完成记录到唤醒日志并恢复原唤醒逻辑。锁车计时不依赖 `scanning`，`stopScan()`/冷却不清除；系统关联 `disappeared` 持久化并尝试拉起 `WakeService`（`ACTION_COMPANION_LOST`），冷启动等待卡片/主机状态，未知或超时不触发锁车，`COMPANION_LOST_FRESH_MS = 120_000L` 过滤过期事件。开关关闭时行为不变。
- **主机蓝牙**：用户在「车辆状态 → 车机蓝牙」从已配对设备手动选择（只列经典/双模，排除 `DEVICE_TYPE_LE` 与 `Lynk&CoVehicle*`，不显示 MAC）。`Prefs.host_address/host_name` 保存；变化后发 `WakeService.ACTION_RELOAD_HOST`。`WakeService` 监听 `BluetoothDevice.ACTION_ACL_CONNECTED/DISCONNECTED`（地址匹配且非 LE），启动/重载用 `BluetoothAdapter.getProfileProxy(HEADSET/A2DP)` 查询已连接设备。
  - 注意：Android 14+ 蓝牙广播来自独立 `com.android.bluetooth` 进程，接收器必须 `Context.RECEIVER_EXPORTED`；Android 17 上 `BluetoothManager.getConnectedDevices(HEADSET/A2DP)` 抛 `IllegalArgumentException: Profile not supported`，需用 profile proxy。
- **暂停规则**：`Prefs.pause_on_unlock` 默认 `true`，在「车辆状态」页「自动锁车」之前的「暂停唤醒」开关控制；关闭后主机蓝牙已连接或卡片 `UNLOCKED` 均不暂停唤醒，保持原有自动唤醒逻辑。开关开启时：主机蓝牙已连接优先于卡片（即使卡片 `LOCKED` 也暂停，且不因 BLE 信号 60 秒消失恢复）；否则卡片 `UNLOCKED` 暂停，卡片 `LOCKED` 恢复；解锁暂停期间车机 BLE 信号持续 `UNLOCK_SIGNAL_LOST_MS = 60_000L` 消失后恢复自动唤醒；若自动锁车开启且卡片仍 `UNLOCKED`，则在 `DEPARTURE_SIGNAL_LOST_MS = 10_000L` 信号从有到无后先尝试点击官方卡片锁定；主机断开后回到卡片判定（卡片仍解锁则继续暂停并重新等待信号与计时）。暂停期间仍保持低功耗 BLE 扫描。开关变化发送 `WakeService.ACTION_RELOAD_PAUSE` 重新计算暂停状态：关闭时清除暂停状态与自动锁车计时并恢复扫描/唤醒，且自动锁车不触发。
- **界面**：首页依次为服务状态、数字钥匙、车辆状态、扫描记录/唤醒记录、保活设置、使用说明。扫描记录和唤醒记录使用 `ListView` 按 50 条游标分页懒加载；扫描记录用原卡片控件单行显示 `yyyy-MM-dd HH:mm:ss · 信号强度`；唤醒记录显示 `yyyy-MM-dd HH:mm:ss · 触发来源 · 亮屏/息屏`，标题只显示成功/失败或锁车成功/失败。服务状态三态：`未开启 / 运行中 / 暂停中`；数字钥匙副标题：已选名称或 `未选择`；车辆状态与车辆状态页「当前状态」五态：`蓝牙已连接，已解锁`（主机已连接且卡片解锁）/`蓝牙已连接`（主机已连接）/`已解锁`（仅卡片解锁）/`已锁定`（卡片锁定且主机未连接）/`未知`（其余，含未选主机且未加卡片）。
- 「数字钥匙」页：当前数字钥匙、检测已连接数字钥匙、扫描附近数字钥匙；「车辆状态」页：当前状态、车机蓝牙、暂停唤醒开关（默认开启）、自动锁车开关（仅绑定卡片后显示）、绑定/移除卡片、卡片预览、极短「说明」卡片。完整说明在「使用说明」（如何识别数字钥匙位于工作原理之前；车辆状态章节对齐界面文案）。数字钥匙文案用「数字钥匙」，「车机主机」仅指经典蓝牙主机。

### 6.6 运行日志

- `AppLog`：同时写 logcat（TAG `LynkWake`）和外部应用私有目录的滚动文件 `lynkwake.log`（`getExternalFilesDir(null)`，取不到时回退 `filesDir`），路径 `/sdcard/Android/data/<包名>/files/lynkwake.log`；超过 1 MB 轮转一份 `.1`（覆盖旧 `.1`）。
- 记录内容：服务启动/停止、屏幕亮灭、FGS 提升/撤销（及失败）、蓝牙开关、扫描开始/停止/失败及跳过原因、收到广播（`signal rssi=`）、系统关联 associated/observing/appeared/disappeared、触发唤醒与跳过原因、唤醒记录（`wake ...`，来源区分应用扫描/系统关联）、主机蓝牙连接与 profile 查询、卡片锁态变化与自动锁车动作（来源区分应用扫描/系统关联）等；唤醒记录和自动锁车记录同样显示来源。
- 查看：`adb shell cat /sdcard/Android/data/<包名>/files/lynkwake.log`，或 `adb pull`；debug 包可用 `run-as` 读取。
- 日志文件同样不得写入设备地址、VIN 等敏感信息。

## 7. 代码结构

| 文件 | 职责 |
| --- | --- |
| `MainActivity.kt` | 权限、首页、数字钥匙页、车辆状态页、记录页、保活设置、使用说明 |
| `DashboardUi.kt` / `DashboardViews.kt` | 动态内容绑定、弹窗交互、共用控件及 XML 属性绑定 |
| `res/layout/` / `res/values/` / `res/drawable/` | 页面与共用布局、文案及外观配置、图标与背景；一次性尺寸直接写在布局，不为数字建立占位资源 |
| `WakeService.kt` | BLE 扫描、唤醒与重试、解锁暂停（受暂停唤醒开关控制，主机蓝牙优先于卡片）、自动锁车触发、息屏前台提升、悬浮窗 |
| `LynkCardMonitor.kt` | 托管领克官方中型卡片、绑定/解绑、锁态解析、自动锁车点击与官方上锁确认 |
| `WakeLauncher.kt` | 唤醒链路与 5 秒 `bindService` 结果确认 |
| `KeepAliveOverlay.kt` / `KeepAliveA11yService.kt` | 1×1 透明悬浮窗保活（无障碍 overlay 优先，不读屏） |
| `BootReceiver.kt` / `WakeTileService.kt` | 开机恢复（仅 `monitoring == true`）/ 快捷设置磁贴 |
| `Prefs.kt` | `car_name`、`car_address`、`host_name`、`host_address`、`monitoring`、`widget_id`、`pause_on_unlock`、`departure_lock`、`exclude_from_recents`、系统关联 id/地址/名称/出现与消失时间、保活确认/磁贴/日志 |
| `WakeState.kt` | 运行/暂停/主机连接状态、BLE 最近信号与系统关联出现/消失时间、最近唤醒结果、记录查询入口（扫描记录默认间隔 5 秒，信号持续高于 -70 dBm 时 10 秒） |
| `WakeLogDb.kt` | SQLite 记录库 `lynkwake.db`：`signal_logs` / `wake_logs` 两张表各最多 10000 条，按主键裁剪旧记录，支持游标分页查询 |
| `LogListAdapters.kt` | 扫描记录/唤醒记录 `ListView` 适配器与唤醒记录展示格式 |
| `AppLog.kt` | 运行日志同时写 logcat 与 `lynkwake.log` 文件（1 MB 轮转 `.1`） |
| `.github/workflows/release.yml` | tag 触发自动发布 |

## 8. 常用 adb 验证命令

```bash
# ADB 指向本机 Android SDK platform-tools 下的 adb（已在 PATH 中则直接用 adb）
ADB='<Android SDK 路径>/platform-tools/adb'
"$ADB" devices -l
"$ADB" shell dumpsys package io.github.zcteo.lynkwake.debug | grep -E 'versionName|versionCode'
"$ADB" shell 'ps -A | grep -i lynkco'
"$ADB" shell 'dumpsys activity services com.lynkco.customer' | grep -E 'MiuiService|DigitalKeyBgService|isForeground'
"$ADB" logcat -d -v time | grep -iE 'LynkWake|LynkCard|BluetoothLeScanner|SysBleScan|MiuiService|DigitalKeyBgService|OplusAppStartupManager' | tail -80
"$ADB" shell dumpsys bluetooth_manager | grep -iE 'Lynk|CoVehicle' | head -40
"$ADB" shell cat /sdcard/Android/data/io.github.zcteo.lynkwake/files/lynkwake.log | tail -100
```

## 9. 安全与隐私

- 日志、截图、文档中移除 VIN、车牌、位置、设备地址、密钥等敏感信息；示例用 `Lynk&CoVehicle123` 占位，不写真实尾号或 MAC。
- 不提交 release 签名材料、本地诊断原件、厂商 APK；`local.properties`、APK、build 输出不入库；`keystore/lynk-wake-debug.jks` 是公开共享 debug key，例外。
- 不要未经用户要求执行 `am force-stop`、`pm clear`、卸载等影响手机数据的操作；调试需要先说明。

## 10. 开工前检查清单

1. `git status -sb` 与 `git log --oneline -3`，确认当前分支和工作区状态；
2. 阅读 `docs/HANDOFF.md`；
3. 确认需求未超出第 2 节定位；
4. 改动后统一构建、lint、真机验证；是否提交以用户明确指令为准。
