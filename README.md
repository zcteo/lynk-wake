# 领克唤醒（lynk-wake）

极简 Android 工具，只做一件事：

> 在后台发现已绑定车机的 BLE 广播 → 唤醒领克官方 App 的数字钥匙服务，让领克 App 自己执行接近解锁 / 远离上锁。

**本应用不做独立车控**：不主动连接车机 GATT，不做穿戴/语音/自动解锁逻辑。可选的「车辆状态」锁态检测托管领克官方中型卡片，用于判断车辆是否已解锁；默认只读、不响应触摸，只有手动开启「自动锁车」后，才会在离车且卡片仍显示已解锁时点击官方卡片已有的锁定按钮（并只确认标题匹配上锁的官方弹窗）。

## 原理

验证依据（领克 4.3.3 / `com.lynkco.customer`，OPPO Android 17 真机）：

- 导出服务：`com.ecarx.blekey.thirdadapter.service.MiuiService`
  - `android:exported="true"`，无自定义权限
  - action：`com.geely.geometry.miuiservice.action`
- 对该 action 调用 `startForegroundService` 后，领克 App 会自己启动 `DigitalKeyBgService` 并开始周期 BLE 扫描（冷启动约 22 秒）。
- `DigitalKeyBgService` 本身是 `exported=false`，不需要、也不能由第三方直接绑定。

因此本 App 只负责：

1. 按车机名称（如 `Lynk&CoVehicle123`）+ 最近地址做低功耗 BLE 广播扫描；
2. 发现车机广播后，调用 `startForegroundService` 启动上述 `MiuiService`；
3. 唤醒后 2 分钟内不重复触发唤醒（`WAKE_COOLDOWN_MS`），期间 BLE 扫描持续进行；
4. 可选：托管领克官方中型卡片，比对车锁图标/描述得到「已解锁 / 已锁定」；检测到已解锁时暂停自动唤醒，直到卡片显示已锁定或数字钥匙信号持续 1 分钟消失。默认只读；开启「自动锁车」后，信号从有到无且卡片仍显示已解锁时会自动点击卡片锁定按钮。

## 使用

首页采用圆角卡片，依次为服务总开关、数字钥匙、车辆状态、并排的扫描记录与唤醒记录、保活设置、使用说明。保活选项和详细说明进入各自的二级页面查看，手动唤醒位于「唤醒记录」页面。

1. 安装并打开应用，按提示授予必需的“附近设备”权限；拒绝后可重新授权或退出，系统不再弹框时按引导前往设置；
2. 打开手机蓝牙；
3. 点击首页「数字钥匙」，任选一种方式：
   - **推荐**：先在领克 App 里连接本车数字钥匙，再回到本应用点“检测已连接数字钥匙”。应用会读取 Android GATT 已连接设备，只接受名称匹配 `Lynk&CoVehicle[0-9]+` 的设备；如果检测到多台，会要求只连接本车。
   - **备选**：靠近车辆，点“扫描附近数字钥匙”（扫描 10 秒，过程中显示倒计时）。扫描到的名称与信号强度直接显示在下方（按名称聚合，同一辆车的轮换地址只显示一条），点击即可选择；10 秒未发现时显示“附近未发现领克数字钥匙”。
   - 注意：经典蓝牙名 `LYNK&CO` 是车机主机，不是数字钥匙；`Lynk&CoVehicle123` 这类才是数字钥匙（多个 MAC 可能是同一辆车的蓝牙地址轮换）。
   - Android 13+ 且系统支持 CompanionDeviceManager 时，选中当前数字钥匙后会自动发起系统关联（系统仍会弹一次确认选择器）；也可点击「系统关联（息屏检测）」手动关联，已关联时点击该项可解除关联。**关联必须在车辆附近进行**（系统要现场扫描到数字钥匙广播）；关联只针对第一项已选择的数字钥匙，换钥匙会替换旧关联。
4. 打开首页「服务状态」右侧的总开关；
   - 开启后会检查保活设置，提醒未授权、未开启或待确认的项目，可选「前往设置」或「稍后设置」；无障碍保活为可选项，不计入提醒；
   - 测试时可进入「唤醒记录」点“手动唤醒”，不依赖车机广播，直接触发同一条唤醒链路；
   - 操作后不弹中间提示，最终只显示“唤醒结果：成功 / 失败”（并通过 toast 提示最终结果）：通过绑定领克 `MiuiService` 的回调确认服务是否真的被系统创建；超时通常表示被 ROM 拦截；每轮唤醒都会在「唤醒记录」中单独显示成功或失败；失败时会记录原因及相关上下文；后台自动唤醒失败后等待 1 秒再发起一次独立唤醒，最多重试 5 次（含首次共 6 次尝试）；
   - OPPO/ColorOS 需要在系统设置的「关联启动」页面把「领克」打开（不是领克 App 内的设置，也不是打开「领克唤醒」），否则领克被强停时会被系统拦截；
5. （可选）车辆锁态检测：先在手机桌面添加领克官方中型卡片，再进入本应用首页「车辆状态」点击绑定，并在系统弹窗中允许访问领克卡片：
   - 绑定后会在「车辆状态」页面展示领克官方卡片（位于绑定/移除按钮之后、说明之前），方便直接查看锁态；卡片预览默认只读、不响应触摸；
   - 也可在「车辆状态 → 车机蓝牙」中，从已配对经典蓝牙里手动选择车机主机（如 `LYNK&CO`，不是数字钥匙 `Lynk&CoVehicle*`）；数字钥匙蓝牙不会出现在列表中；
   - 检测到车辆已解锁时暂停唤醒领克 App，直到卡片显示已锁定，或数字钥匙信号持续 1 分钟消失后恢复自动唤醒；
   - 「车辆状态 → 自动锁车」仅在绑定卡片后显示，移除卡片后会关闭并隐藏，默认关闭。开启后，在解锁暂停期间，数字钥匙信号从有到无且卡片仍显示已解锁、主机蓝牙未连接时，会自动点击卡片的锁定按钮；若出现官方确认弹窗，只在标题匹配上锁时点击确认，并等待卡片变为已锁定（最多 15 秒）。已建立系统关联时按系统关联的消失事件严格判断（消失后连续 10 秒无任何出现信号），系统关联不可用时按应用扫描 10 秒无广播判断。主机已连接时不触发；未绑定卡片、锁态未知或找不到按钮时不操作。开启该开关后，才算“点击官方卡片”，其他情况下不点击、不修改卡片；
   - 手机连接到已选车机蓝牙时，优先视为车辆已解锁并暂停唤醒（即使卡片显示已锁定）；主机断开后恢复按卡片锁态判断；
   - 未绑定卡片且未选主机、未授权或读不到锁态时保持原来的唤醒逻辑。
6. 在领克 App 内开启“接近解锁 / 远离上锁”，并确认领克 App 的通知/后台权限正常；
7. 需要停止时，关闭首页服务总开关，或在快捷设置磁贴里关闭。
8. 后台检测状态会持久化记录：退出或被杀时如果检测正在运行，下次打开会自动恢复；如果当时已停止，或没有该记录，则不会自动启用。
9. 保活设置：在应用内「保活设置」中依次完成“最近任务锁定 → 允许自启动 → 电池优化豁免 → 悬浮窗保活（1×1 透明窗口，备用）”；可选开启「无障碍保活」——开启后改用无障碍悬浮窗（不读取屏幕内容、不处理无障碍事件），不会出现系统“正在其他应用上层显示内容”提示，未开启时使用已授权的悬浮窗；OPPO / ColorOS 还需进入本应用的系统「应用详情 → 耗电管理」，选择「完全允许后台行为」（部分版本为「允许后台活动」），这与 Android 的「忽略电池优化」是两项设置；「电池优化豁免」仅显示该项实际豁免状态，后台运行需另行确认；已豁免时点击该项，可在说明弹窗中选择「打开应用详情」检查后台运行、自启动等系统设置；后台运行、自启动和最近任务锁定需要在对应引导中手动确认，修改系统设置后应更新确认状态；支持开机恢复（仅上次为运行中时）、快捷设置磁贴开关，以及“在最近任务隐藏本应用”（建议先锁定再隐藏）。
10. 「保活设置 → 快捷开关唤起」提供添加引导，Android 13 及以上可请求系统添加面板；添加后会同步状态，应用进程被系统回收时可点击磁贴打开应用并重新开启检测，再次点击停止。此操作需要用户主动点击，不会后台静默打开界面。
11. 后台检测在息屏时尝试临时启用 `connectedDevice` 前台服务，以保持扫描频率；亮屏后撤销前台状态和临时通知，不保留亮屏常驻通知。建议允许「忽略电池优化」以支持后台提升，并按系统要求允许后台运行；仅提升成功不能证明扫描未被厂商暂停。开启 1×1 悬浮窗后，Android 12+/ColorOS 可能显示系统级“正在其他应用的上层显示内容”提示，这是系统提示。

## 发布

- 推送形如 `vX.Y.Z` 的 tag 会触发 `.github/workflows/release.yml` 自动发布；
- 去掉 `v` 后的版本号必须与 `app/build.gradle.kts` 中的 `baseVersionName` 一致，否则工作流直接失败，不会发布；
- 需在 GitHub 仓库的 Actions secrets 中配置：`RELEASE_KEYSTORE_BASE64`、`RELEASE_KEYSTORE_PASSWORD`、`RELEASE_KEY_ALIAS`、`RELEASE_KEY_PASSWORD`；
- 发布产物：GitHub Release 上的 `lynkwake-<versionName>.apk`（已用 release keystore 签名）。

## 文档

- [AGENTS.md](AGENTS.md)：给后续 Agent 的项目边界、构建/提交规范、关键结论
- [交接与车边调试指南](docs/HANDOFF.md)：当前状态、构建环境、车边验证步骤、adb 命令、排障
- [背景调研与真机证据](docs/BACKGROUND.md)：参考项目 [`pocket-car-control`](https://github.com/zjs215/pocket-car-control) 的车机选择实现、领克 App 4.3.3 Manifest 与启动实验记录

## 关键参数

- `WakeService.WAKE_COOLDOWN_MS = 120_000L`：唤醒后 2 分钟内不重复触发唤醒（扫描不暂停）；
- `WakeService.UNLOCK_SIGNAL_LOST_MS = 60_000L`：车辆已解锁暂停唤醒期间，数字钥匙信号持续 1 分钟消失后恢复自动唤醒；
- `WakeService.DEPARTURE_SIGNAL_LOST_MS = 10_000L`：开启「自动锁车」且卡片仍已解锁时，数字钥匙信号从有到无持续 10 秒后先尝试点击官方卡片锁定按钮（`LynkCardMonitor` 等待确认与锁定结果最多 15 秒）；已建立系统关联时严格等待系统关联的 BLE 消失事件，再确认 10 秒无任何出现信号；`COMPANION_LOST_FRESH_MS = 120_000L` 用于冷启动时过滤过期的系统关联消失事件；
- `WakeService.WAKE_RETRY_DELAY_MS = 1_000L` / `WAKE_MAX_RETRIES = 5`：后台自动唤醒失败后等待 1 秒再发起下一次独立唤醒，最多重试 5 次；2 分钟内不重复触发自动唤醒，扫描持续进行；
- 每次独立唤醒无论成功或失败都会单独持久化为一条唤醒记录：成功只显示成功；失败记录原因（启动异常、`bindService` 返回/异常、绑定中断或 5 秒探测超时）以及屏幕/锁屏、`WakeService` 前台状态、悬浮窗类型等上下文；
- 后台扫描：PendingIntent 版 `BluetoothLeScanner.startScan(filters, settings, PendingIntent)`（`SCAN_MODE_BALANCED`），结果/错误通过动态注册的 `RECEIVER_NOT_EXPORTED` 广播接收（ColorOS 息屏下回调式扫描会被挂起）；车机选择页临时用 `SCAN_MODE_LOW_LATENCY` 扫 10 秒；
- 保存车机名称（如 `Lynk&CoVehicle123`）+ 最近地址；后台扫描优先按名称过滤，同时保留地址过滤，以兼容蓝牙地址轮换；
- 仅扫描广播，不发起 GATT 连接。
- 运行日志：`AppLog` 同时写 logcat 和 `/sdcard/Android/data/<包名>/files/lynkwake.log`（超过 1 MB 轮转 `.1`），可用 `adb shell cat` / `adb pull` 查看；扫描记录默认至少间隔 5 秒记录一次，信号持续高于 -70 dBm 时改为至少间隔 10 秒；唤醒和自动锁车记录会标明来源是「应用扫描」还是「系统关联」，日志文件记录跳过/失败原因（监控关闭、冷却、主机连接、暂停、未关联等）。

## 构建

需要 JDK 17 和 Android SDK（compileSdk 36，build-tools 36）。请按本机环境设置 `JAVA_HOME` / `ANDROID_HOME`，或在未提交的 `local.properties` 中设置 `sdk.dir`。

- **Windows（PowerShell）**：

```powershell
$env:JAVA_HOME = '<JDK 17 路径>'
$env:ANDROID_HOME = '<Android SDK 路径>'
.\gradlew.bat :app:assembleDebug
.\gradlew.bat :app:lintDebug
```

- **macOS / Linux**：

```bash
export JAVA_HOME='<JDK 17 路径>'
export ANDROID_HOME='<Android SDK 路径>'
./gradlew :app:assembleDebug :app:lintDebug
```

- **WSL**：若 SDK 是 Windows 版（只有 `.exe` 工具）或 JDK 缺少 `javac`，Linux Gradle 不能直接使用；请在 Windows / Android Studio 终端构建，或在 WSL 中另装一套 Linux Android SDK 与 JDK 17。

APK 输出：

```text
app/build/outputs/apk/debug/app-debug.apk
```

安装（使用本机 Android SDK 的 `adb`）：

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### debug 签名

- debug 构建固定使用仓库内的 `keystore/lynk-wake-debug.jks`（PKCS12，alias `androiddebugkey`，store/key 密码均为 `android`，RSA 2048，有效期 10000 天），`app/build.gradle.kts` 的 debug signingConfig 已指向它；
- 该 keystore 随仓库提交：任何机器 clone 后构建出的 debug APK 签名一致，可直接 `adb install -r` 覆盖安装；
- 这是公开的共享调试签名，**仅用于调试**；正式发布请自备 release keystore，并确保 keystore 与密码不入库。

## 已知限制

- 依赖领克 App 4.3.3 的导出服务 `MiuiService`；官方后续版本若修改组件或权限，会失效。
- 领克 App 被唤醒后是否能持续后台运行取决于系统/厂商省电策略；建议将两边的电池限制设为不受限。
- 尚未在实车旁验证“唤醒 → 官方接近解锁/远离上锁”的完整链路。
- 车辆锁态检测与自动锁车依赖领克官方中型卡片的车锁图标/描述及 `fr_unlock`、`verify`、`tv_verify` 等资源名；官方卡片布局或资源变化时可能读不到锁态或点击失败（自动回退为原唤醒逻辑）；绑定需要在系统弹窗中授权。本机 debug 已验证绑定授权、卡片只读展示和锁态回读；自动锁车的点击、官方确认和锁定回读尚未在实车验证。
