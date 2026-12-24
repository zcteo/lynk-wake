# 交接与车边调试文档

开发/提交规则、构建环境、关键技术事实见 [AGENTS.md](../AGENTS.md)；技术证据见 [BACKGROUND.md](BACKGROUND.md)。本文只保留当前功能状态、真机调试步骤与待验证项。

## 1. 当前状态（2026-12-24）

- 已通过 `:app:assembleDebug`、`:app:lintDebug`；debug 已在 OPPO `PHY110` / Android 17（领克 App `4.3.3`）安装验证界面与手动唤醒/锁态相关路径。
- 本轮界面调整：已通过 `:app:assembleDebug`、`:app:lintDebug`，并在 OPPO `PHY110` 安装 debug 验证「车机蓝牙」入口、单选列表及当前选中标记；卡片操作文案统一为「绑定卡片 / 移除卡片」，已确认未绑定时真机显示「绑定卡片」，未为测试执行绑定或移除操作；已去掉卡片预览占位，并在真机确认未绑定时不显示占位卡片。未改变绑定、蓝牙检测或唤醒逻辑。
- 修复首次绑定卡片后预览停在初始画面：`WakeService.reloadCardSession()` 不再重复释放界面刚挂载的 Host，改为订阅并复用同一实例；`LynkCardMonitor.acceptBound()` 对同一 ID 重复确认保持幂等。修复前真机确认重新进入页面才显示完整卡片；修复后已通过 debug 构建与 lint，并在 OPPO `PHY110` / Android 17、领克 App `4.3.3` 上移除后重新绑定验证：停留原页面即可加载完整卡片和锁态槽位，不再依赖退出重进。未单独重测首次系统授权弹窗，未测试手动唤醒或实车锁态切换。
- **未在实车验证**：接近解锁/远离上锁完整链路；卡片解锁/锁定切换与暂停恢复时序；解锁暂停后信号消失 1 分钟恢复；主机蓝牙断开/重连的广播链路；release 构建。
- 功能定位：发现已选数字钥匙的 BLE 广播 → `startForegroundService` 唤醒领克 `MiuiService`；支持卡片锁态与车机蓝牙连接检测，用于已解锁时暂停唤醒。

## 2. 当前界面

- **首页**：服务状态（总开关；副标题 `未开启 / 运行中 / 暂停中`）、数字钥匙（副标题为已选数字钥匙名称或 `未选择`）、车辆状态（五态锁态文案）、扫描记录 / 唤醒记录（标题与图标同行）、保活设置、使用说明。
- **数字钥匙页**：当前数字钥匙、检测已连接数字钥匙、扫描附近数字钥匙（10 秒，扫描中显示 `正在扫描 · N 秒（点击停止）`；结果名称与 RSSI 内联显示在下方，点击选择；10 秒无结果显示 `附近未发现领克数字钥匙`，无弹窗）。
- **车辆状态页**：当前状态、车机蓝牙（已选显示主机名，连接时显示 `名称 · 已连接`）、绑定卡片（已绑定时显示「移除卡片」）、只读卡片预览（仅有实际卡片时显示，不显示占位提示）、一条极短的「说明」卡片。车机主机选择使用单选按钮列表标记当前选择，点击设备即保存并关闭弹窗，不使用详情入口箭头；保留「取消选择」。只列已配对经典/双模设备，排除数字钥匙与 MAC。
- **使用说明页**：如何使用 → 如何识别数字钥匙 → 工作原理 → 车辆状态 → OPPO / ColorOS 关联启动 → 记录与手动唤醒 → 后台运行；文案与界面标签一致。
- **车辆状态五态**：`蓝牙已连接，已解锁`（主机已连接且卡片解锁）/ `蓝牙已连接`（主机已连接）/ `已解锁`（仅卡片解锁）/ `已锁定`（卡片锁定且主机未连接）/ `未知`（其余，含未选主机且未添加卡片）。主机连接优先级最高，卡片显示锁定时仍保持暂停。

## 3. 行为摘要

- 后台扫描按名称 + 最近地址过滤；发现广播后调用 `WakeLauncher`，成功后暂停扫描 2 分钟；自动唤醒失败间隔 1 秒重试最多 5 次，每次单独记录。
- 解锁暂停：主机蓝牙连接或卡片显示已解锁时暂停唤醒（仍低功耗扫描）；信号持续 60 秒消失可解除卡片暂停（主机连接期间不解除）；主机断开后回落到卡片判定。
- 保活：`WakeService` 普通 Service，息屏临时提升 `connectedDevice` 前台服务；1×1 悬浮窗（无障碍 overlay 优先）；后台检测状态 `monitoring` 持久化；`BootReceiver` 仅 `monitoring == true` 恢复；快捷设置磁贴切换检测。
- 记录：扫描/唤醒各保留最近 100 条；进入「唤醒记录」可手动唤醒测试。

## 4. 构建与安装

先按本机环境设置 JDK 17 与 Android SDK（`JAVA_HOME` / `ANDROID_HOME`，或在未提交的 `local.properties` 中设置 `sdk.dir`）；Windows 用 `gradlew.bat`，macOS/Linux 用 `./gradlew`。

```bash
./gradlew :app:assembleDebug :app:lintDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -W -n io.github.zcteo.lynkwake.debug/io.github.zcteo.lynkwake.MainActivity
```

- Android Studio 终端可直接使用其自带 JDK/JBR 与已配置的 SDK。
- WSL 中若使用 Windows 版 SDK，Linux Gradle 不能直接使用；需在 Linux 侧安装 JDK 17 + Linux 版 SDK，或改在 Windows 构建；连真机时使用能访问 USB 的 `adb`。
- APK：`app/build/outputs/apk/debug/app-debug.apk`；debug 签名固定用 `keystore/lynk-wake-debug.jks`，可覆盖安装。

## 5. 车边调试步骤

1. 确认领克 App 已绑定数字钥匙并开启接近解锁/远离上锁；手机蓝牙开启；OPPO 需在系统「关联启动」打开「领克」。
2. 打开本应用 → 「数字钥匙」：先连领克 App 后点「检测已连接数字钥匙」，或靠近车辆点「扫描附近数字钥匙」选择 `Lynk&CoVehicle*`（不要选 `LYNK&CO` 主机）。
3. 按需进入「车辆状态」：绑定领克官方卡片，或选择已配对的车机蓝牙（如 `LYNK&CO`，不是数字钥匙）。
4. 打开首页「服务状态」开关；可先在「唤醒记录」手动唤醒确认链路，再测试自动探测。
5. 记录每次测试：手机型号/系统、领克 App 版本、车机名称占位、RSSI 时间线、首次广播/唤醒请求/`SysBleScanImpl` 启动/车锁变化时间、屏幕状态、电量/后台限制。

## 6. 排障

- 扫描不到：确认靠近车辆、名称为 `Lynk&CoVehicle[数字]`；确认 `BLUETOOTH_SCAN`/`BLUETOOTH_CONNECT` 已授予；`ScanFilter.setDeviceName` 若在车边不稳定，可改空 filter + 回调按名称匹配。
- 扫到但没唤醒：查看「唤醒记录」失败详情（失败原因与上下文）；必要时看 `logcat` 中 `ForegroundServiceStartNotAllowed` / `SecurityException` / `OplusAppStartupManager`。
- 领克未解锁/上锁：先确认领克 App 自身接近解锁/远离上锁正常；检查系统后台/省电设置；本应用只负责唤醒，不绕过系统强杀。
- 锁态异常：确认卡片已绑定且桌面卡片能正常显示锁态；主机蓝牙在系统蓝牙中已连接且在应用内选中；`logcat` 过滤 `LynkCard` / `LynkWake`（含 `host connected=`、`host profile=`）。
- 息屏扫描降级：确认息屏前台提升成功（`dumpsys activity services io.github.zcteo.lynkwake.debug` 中 `isForeground=true`）；OPPO 需同时开启电池优化豁免与「完全允许后台行为」。

## 7. 待验证清单

- [ ] 实车：唤醒 → 领克 App 接近解锁 / 远离上锁完整链路及耗时（含息屏、冷启动）。
- [ ] 实车：卡片解锁/锁定切换的暂停/恢复时序、信号消失 1 分钟恢复。
- [ ] 实车：主机蓝牙连接/断开（含运行中广播）的暂停与恢复；主机已连接时卡片 `LOCKED` 仍暂停。
- [ ] 实车：后台命中车机时从普通 Service 启动领克 FGS 是否被 Android 12+ 拦截。
- [ ] `BootReceiver` 开机恢复（普通 Service 后台启动限制/ColorOS 自启动）。
- [ ] 无障碍 `TYPE_ACCESSIBILITY_OVERLAY` 场景下息屏前台提升是否成功；亮屏撤销无残留。
- [ ] 息屏长期耗电、发现延迟、其他机型参数。
- [ ] release 构建（GitHub Actions 签名发布流程）。

## 8. 可调参数

- `WakeService.WAKE_COOLDOWN_MS = 120_000L`：唤醒成功后的扫描冷却。
- `WakeService.UNLOCK_SIGNAL_LOST_MS = 60_000L`：解锁暂停期间信号消失后恢复等待时间。
- `WakeService.WAKE_RETRY_DELAY_MS = 1_000L`、`WAKE_MAX_RETRIES = 5`：自动唤醒失败重试。
- 扫描模式 `SCAN_MODE_BALANCED`；选择页扫描 `SCAN_MODE_LOW_LATENCY` 10 秒。
