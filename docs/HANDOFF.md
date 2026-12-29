# 开发交接

开发规则、架构、技术约束及构建/安装命令见 [AGENTS.md](../AGENTS.md)；技术证据见 [BACKGROUND.md](BACKGROUND.md)。本文只维护当前状态和待验证项，不记录变更过程；工作区是否有未提交改动以 `git status` 为准。

## 当前状态

- 功能：BLE 发现数字钥匙后唤醒领克官方服务；卡片锁态与车机主机蓝牙用于暂停唤醒；新增默认关闭的「离车补锁」（数字钥匙信号从有到无且卡片仍解锁时点击官方卡片锁定按钮）。界面和行为约定见 `AGENTS.md` 第 6 节。
- 后台扫描改为 PendingIntent 版 `startScan(filters, settings, PendingIntent)` + 动态 `RECEIVER_NOT_EXPORTED` 接收器（结果/错误），息屏 FGS 提升保留；已通过 `:app:assembleDebug` / `:app:lintDebug`。真机（debug，OPPO PHY110 / Android 17，领克 App 4.3.3）：息屏 2 分钟 `Suspended +0`（改前 `ScanCallback` 同条件 `Suspended +120s`）；用匹配全部广播的临时过滤器验证过结果投递（11 条结果 → 信号记录 + 自动唤醒成功，WakeLauncher 成功）；停止检测可清理 PendingIntent 扫描；临时过滤器已还原；未在实车验证接近解锁/远离上锁。
- 新增 `AppLog` 文件日志（`/sdcard/Android/data/<包名>/files/lynkwake.log`，512 KB 轮转 `.1`），已覆盖服务/屏幕/FGS/扫描/信号/唤醒/主机/卡片事件；debug 实测文件写入、亮灭屏事件与轮转正常。
- 后台扫描已改为 `SCAN_MODE_LOW_LATENCY`，每次 `startScan` 后 3 分钟自动 stop/start 一次（`scan refresh`，实测系统 scan timeout 为 5 分钟，5 分钟刷新会被标 `(Forced)`），避免长时间扫描被系统 `scan timeout` 强制降级（dumpsys 显示 `(Forced)`），并在重启时刷新 RPA 地址过滤。已通过 debug/release 构建与 lint；20:35–21:00 实测新鲜扫描在息屏下能持续收到广播（每分钟 20–40 条）；3 分钟重启后的 `(Forced)` 清除效果与实车表现待在真机确认。
- 新增 CompanionDeviceManager（系统关联，Android 13+）：「数字钥匙」页提供「系统关联（息屏检测）」，用 `AssociateRequest` + `BluetoothDeviceFilter`（名称 `Lynk&CoVehicle[0-9]+`）关联数字钥匙，`CompanionDeviceService` 接收 `onDeviceAppeared/onDeviceDisappeared`（API 36+ 走 `onDevicePresenceEvent`），出现时按现有暂停/冷却逻辑唤醒领克服务；`WakeService`/`BootReceiver`/`MainActivity` 会重新注册 `startObservingDevicePresence`。已用 `cmd companiondevice associate` + `simulate-device-appeared/disappeared` 在 debug 包验证：系统绑定 `KeyCompanionDeviceService`，应用收到 `companion appeared/disappeared`（验证后已清理临时关联与测试 prefs）。
- 2026-12-29 20:32 车边实测：息屏自动唤醒收到广播（`rssi=-92`）但 `bindService 返回 false`，重试 6 次失败；系统 `usagestats` 在同时段没有领克 `MiuiService` 的 `FOREGROUND_SERVICE_START` 记录；亮屏后手动/自动唤醒均成功（08:52、20:33、21:06）。判断为 ColorOS 在息屏状态下拦截本应用启动/绑定领克服务（`OplusAppStartupManager`），与扫描无关。
- 真机环境：OPPO `PHY110` / Android 17，领克 App `4.3.3`。当前 release 已覆盖安装（`0.3.3_621080f_261229`）；debug 仅用于 CDM 模拟验证，验证后已恢复其原 prefs 并强制停止。
- **当前代码未完成实车接近解锁/远离上锁回归，未在实车验证完整链路。** 安装成功不等于扫描、唤醒或解锁已验证。

## 维护注意

- 页面与共用布局在 `res/layout`，文案在 `strings.xml` / `strings_help.xml`，固定颜色在 `values/colors.xml`，状态色在 `res/color`，样式及共享语义尺寸集中在 `appearance.xml`；自定义控件改动后先构建、同步项目再检查预览。
- 卡片界面与后台监听复用同一个 Host/View；重复确认同一绑定 ID 必须幂等，避免预览停在旧视图。
- 保留四字段旧唤醒日志读取及 `WakeLog.result` 回退显示，旧记录可能只有该字段保存失败原因。
- `monitoring` 只有保存为 `true` 才恢复检测；`tileAdded` 仍需区分未记录与明确未添加。
- OPPO 冷启动唤醒需用户在系统「关联启动」放行**领克**；电池优化豁免与「完全允许后台行为」是独立设置。实测息屏状态下 ColorOS 仍会拦截本应用启动/绑定领克服务（`bindService 返回 false`、无 `MiuiService` 启动记录），亮屏时正常。
- CompanionDeviceManager 关联要求系统支持 `android.software.companion_device_setup`（本机 Android 17 支持）；设备需已与手机配对以便系统解析 RPA；取消关联/卸载后 `ensureObserving` 会清理本地记录；`onDevicePresenceEvent` 与旧回调可能同发，`handleAppeared` 内有 2 秒去重。

## 待验证

- 真机回归：数字钥匙检测/扫描、卡片绑定与锁态读取、主机选择、手动唤醒；核对领克主进程、`:dkservice`、`MiuiService`、`DigitalKeyBgService`。
- 实车：接近解锁/远离上锁完整链路、冷启动与息屏耗时；后台命中广播时启动领克前台服务是否受限。
- 新扫描方式：实车息屏接近解锁/远离上锁；长期息屏扫描耗电（PendingIntent 扫描在息屏保持 Active）；未选 PendingIntent 扫描过滤为空（必须保留名称/地址过滤）。
- 3 分钟扫描重启：确认 `dumpsys bluetooth_manager` 中长期不再出现 `(Forced)`；确认重启不会打断解锁暂停/离车补锁的信号消失计时；测量耗电与重启瞬间丢广播的概率。
- CompanionDeviceManager 实车验证：在「数字钥匙 → 系统关联（息屏检测）」完成关联（系统选择器只显示 `Lynk&CoVehicle*`）；确认息屏/锁屏下 `CompanionDeviceService` 能被系统拉起并显示 `companion appeared`，以及出现时能否在 ColorOS 下成功启动领克服务；验证 `onDeviceDisappeared` 延迟、重启后 `startObservingDevicePresence` 重新生效、取消关联清理；对照“息屏自动唤醒因 ColorOS 拦截后台启动领克而失败”的场景。
- 暂停恢复：卡片锁态切换、BLE 信号消失 60 秒、主机连接/断开；主机连接时应优先暂停。
- 离车补锁：开启开关后，解锁期间收到数字钥匙广播 → 离开 10 秒无广播 → 卡片仍显示已解锁 → 自动点击 `fr_unlock` 内的锁定按钮 → 官方确认弹窗标题匹配上锁并点击 `tv_verify` → 卡片变为已锁定；同时验证开关关闭不变、主机连接不触发、确认标题不匹配不点击、失败/15 秒超时后恢复唤醒。
- 保活：开机恢复、无障碍悬浮窗下息屏前台提升与亮屏撤销、长期耗电和发现延迟、其他机型。
- 运行日志：实车/长时间运行后检查 `lynkwake.log` 内容是否足够定位问题（屏幕、FGS、扫描、唤醒）。
- 构建环境：WSL 下调用 Windows 版 JDK/SDK 构建时，Gradle 不能直接在 `\\wsl.localhost` UNC 路径运行（FileHasher「句柄无效」），需先把仓库复制到 Windows 本地盘（如 `D:\tmp\...`）再 `gradlew.bat`。
- 发布：GitHub Actions 签名发布流程。
