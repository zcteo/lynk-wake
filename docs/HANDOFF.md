# 开发交接

开发规则、架构、技术约束及构建/安装命令见 [AGENTS.md](../AGENTS.md)；技术证据见 [BACKGROUND.md](BACKGROUND.md)。本文只维护当前状态和待验证项，不记录变更过程；工作区是否有未提交改动以 `git status` 为准。

## 当前状态

- **新增方向（2027-01-02 用户明确授权）**：按方案二实现本项目独立数字钥匙（root 开发机研究协议/密钥/登录，最终非 root 手机使用）；完整研究结论、root 机步骤与分阶段计划见 [`DIRECT_DIGITAL_KEY.md`](DIRECT_DIGITAL_KEY.md)。现有唤醒/卡片/自动锁车链路保留为回退。
- 功能：BLE 发现数字钥匙后唤醒领克官方服务；卡片锁态与车机主机蓝牙配合默认开启的「暂停唤醒」开关控制是否暂停唤醒；默认关闭的「自动锁车」（数字钥匙信号从有到无且卡片仍解锁时点击官方卡片锁定按钮）。界面和行为约定见 `AGENTS.md` 第 6 节。
- 后台扫描改为 PendingIntent 版 `startScan(filters, settings, PendingIntent)` + 动态 `RECEIVER_NOT_EXPORTED` 接收器（结果/错误），息屏 FGS 提升保留；已通过 `:app:assembleDebug` / `:app:lintDebug`。真机（debug，OPPO PHY110 / Android 17，领克 App 4.3.3）：息屏 2 分钟 `Suspended +0`（改前 `ScanCallback` 同条件 `Suspended +120s`）；用匹配全部广播的临时过滤器验证过结果投递（11 条结果 → 信号记录 + 自动唤醒成功，WakeLauncher 成功）；停止检测可清理 PendingIntent 扫描；临时过滤器已还原；未在实车验证接近解锁/远离上锁。
- 新增 `AppLog` 文件日志（`/sdcard/Android/data/<包名>/files/lynkwake.log`，1 MB 轮转 `.1`），已覆盖服务/屏幕/FGS/扫描/信号/唤醒/主机/卡片事件；debug 实测文件写入、亮灭屏事件与轮转正常。
- 后台扫描已改为 `SCAN_MODE_LOW_LATENCY`，每次 `startScan` 后 3 分钟自动 stop/start 一次（`scan refresh`，实测系统 scan timeout 为 5 分钟，5 分钟刷新会被标 `(Forced)`），避免长时间扫描被系统 `scan timeout` 强制降级（dumpsys 显示 `(Forced)`），并在重启时刷新 RPA 地址过滤。已通过 debug/release 构建与 lint；20:35–21:00 实测新鲜扫描在息屏下能持续收到广播（每分钟 20–40 条）；3 分钟重启后的 `(Forced)` 清除效果与实车表现待在真机确认。
- CompanionDeviceManager（系统关联，Android 13+）：`数字钥匙` 页第二项「系统关联（息屏检测）」只在第一项当前数字钥匙已选择（且已有名称）时可点击，未选择时置灰不可点击；第一项保持不可点击。选择第一项钥匙不再自动发起系统关联，只允许用户手动点击第二项，先弹出应用内确认提醒（「关联当前数字钥匙」），确认后发起系统关联（已关联时点击可解除）；换钥匙会替换旧关联。发起后第二项副标题显示「正在扫描当前钥匙 · 等待系统确认」。`AssociationRequest` 必须使用 `BluetoothLeDeviceFilter`（数字钥匙只有 LE 广播；`BluetoothDeviceFilter` 在系统 CDM 中只会触发经典蓝牙发现，导致选择页空列表），并设置 `ScanFilter.setDeviceName` 与名称正则；只按当前钥匙名称精确过滤（RPA 地址会轮换，不能按地址过滤，也不回退到任意 `Lynk&CoVehicle[0-9]+`），系统返回后要求显示名称匹配当前钥匙，否则回滚并提示；界面副标题与使用说明写明「关联必须在车辆附近进行」。关联请求/回调/取消/失败日志已补充过滤器类型、系统回调耗时、系统关联数量、蓝牙开关、权限、应用最近 BLE 信号时间和应用扫描/服务状态，便于事后从 `lynkwake.log` 判断是过滤器、权限、蓝牙还是系统选择器超时/取消。`CompanionDeviceService` 接收 `onDeviceAppeared/onDeviceDisappeared`（API 36+ 走 `onDevicePresenceEvent`，只把 BLE appeared/disappeared 作为离车依据，BT 断开忽略）；出现时按现有暂停/冷却逻辑唤醒领克服务（2 分钟仅作为唤醒间隔，不暂停扫描）；`WakeService`/`BootReceiver`/`MainActivity` 会重新注册 `startObservingDevicePresence`。
- 2027-01-01 车边 debug 验证：OPPO `PHY110` / Android 17 上选中 `Lynk&CoVehicle842` 后，`BluetoothLeDeviceFilter` 使系统选择页成功发现设备并弹出允许确认；允许后创建系统关联（id=6）、`startObservingDevicePresence` 成功并收到 `companion appeared reason=ble`。该钥匙在系统蓝牙 `Bonded devices` 中并未配对，说明关联发现本身不依赖经典配对；RPA 轮换后的长期观察与息屏/离车 `disappeared` 仍待在实车验证。
- 自动锁车严格模式：系统关联已建立且观察正常时，必须收到系统关联 BLE `disappeared` 后再连续 10 秒无任一出现信号（BLE 广播/系统关联 appeared），且卡片仍 `UNLOCKED`、主机未连接、开关开启，才触发锁车；系统关联未建立/观察不可用时退回原有 BLE 10 秒无广播判定。进入解锁暂停时继承系统关联最后的 appeared 状态，避免车内解锁后直接离开漏锁。系统关联消失会持久化并尝试拉起 `WakeService`（`ACTION_COMPANION_LOST`），冷启动需等待卡片锁态和主机查询完成，未知/超时不触发锁车；锁车计时不再依赖 `scanning`，`stopScan()` 不清除。唤醒记录和自动锁车记录分别写入来源（应用扫描 / 系统关联），日志文件同步记录跳过原因。
- 2026-12-29 20:32 车边实测：息屏自动唤醒收到广播（`rssi=-92`）但 `bindService 返回 false`，重试 6 次失败；系统 `usagestats` 在同时段没有领克 `MiuiService` 的 `FOREGROUND_SERVICE_START` 记录；亮屏后手动/自动唤醒均成功（08:52、20:33、21:06）。判断为 ColorOS 在息屏状态下拦截本应用启动/绑定领克服务（`OplusAppStartupManager`），与扫描无关。
- 真机环境：OPPO `PHY110` / Android 17，领克 App `4.3.3`。当前 release 已覆盖安装（`0.3.3_621080f_261229`）；debug 仅用于 CDM 模拟验证，验证后已恢复其原 prefs 并强制停止。
- 2026-12-31 本轮改动：已通过 `:app:assembleDebug` + `:app:lintDebug`；debug 覆盖安装到 OPPO PHY110 验证「数字钥匙」页第一项只读、第二项可点击（已有钥匙显示“未关联 · 点击关联当前数字钥匙”），日志文件正常写入服务/扫描/卡片/主机事件。2027-01-01 起系统关联改为仅手动发起、未选择当前数字钥匙时不可点击，并严格按当前钥匙名称过滤/校验。**严格自动锁车与真实车边链路尚未在实车验证。**
- 记录持久化已迁移到 SQLite `lynkwake.db`（`signal_logs` / `wake_logs` 各最多 10000 条，按主键裁剪）且不迁移旧 `SharedPreferences` 记录；记录页改为独立全高 `ListView`，首次查询 50 条、滚动接近底部按主键游标加载下一页；扫描记录卡片单行显示 `yyyy-MM-dd HH:mm:ss · 信号强度`，唤醒记录标题为成功/失败或锁车成功/失败，摘要为 `时间 · 应用扫描/系统关联/手动 · 亮屏/息屏`。已在 OPPO PHY110 / Android 17 debug 包完成 SQLite 裁剪/分页、空状态、实时刷新及 10000 条压测（首屏约 54ms，全部 1 万条分页加载时列表仅保留约 8 个 View），并已恢复 debug 原始数据。
- **当前代码未完成实车接近解锁/远离上锁回归，未在实车验证完整链路。** 安装成功不等于扫描、唤醒或解锁已验证。

## 维护注意

- 页面与共用布局在 `res/layout`，文案在 `strings.xml` / `strings_help.xml`，固定颜色在 `values/colors.xml`，状态色在 `res/color`，样式及共享语义尺寸集中在 `appearance.xml`；自定义控件改动后先构建、同步项目再检查预览。
- 卡片界面与后台监听复用同一个 Host/View；重复确认同一绑定 ID 必须幂等，避免预览停在旧视图。
- `monitoring` 只有保存为 `true` 才恢复检测；`tileAdded` 仍需区分未记录与明确未添加。
- OPPO 冷启动唤醒需用户在系统「关联启动」放行**领克**；电池优化豁免与「完全允许后台行为」是独立设置。实测息屏状态下 ColorOS 仍会拦截本应用启动/绑定领克服务（`bindService 返回 false`、无 `MiuiService` 启动记录），亮屏时正常。
- CompanionDeviceManager 关联要求系统支持 `android.software.companion_device_setup`（本机 Android 17 支持）；设备需已与手机配对以便系统解析 RPA；取消关联/卸载后 `ensureObserving` 会清理本地记录；`onDevicePresenceEvent` 与旧回调可能同发，`handleAppeared`/`handleDisappeared` 内有 2 秒去重。系统关联只允许对应第一项钥匙，旧关联与第一项不一致时会被替换。
- 自动锁车严格判定依赖 `onDeviceDisappeared` 的时效与可靠性；系统关联失效时必须退回 BLE 扫描。`WakeState.lastSeenAt` 只记录应用 BLE 信号，系统关联使用 `companionSeenAt/companionLostAt`；唤醒/锁车来源写入唤醒记录与 `lynkwake.log`。

## 待验证

- 真机回归：数字钥匙检测/扫描、卡片绑定与锁态读取、主机选择、手动唤醒；核对领克主进程、`:dkservice`、`MiuiService`、`DigitalKeyBgService`。
- 实车：接近解锁/远离上锁完整链路、冷启动与息屏耗时；后台命中广播时启动领克前台服务是否受限。
- 新扫描方式：实车息屏接近解锁/远离上锁；长期息屏扫描耗电（PendingIntent 扫描在息屏保持 Active）；未选 PendingIntent 扫描过滤为空（必须保留名称/地址过滤）。
- 3 分钟扫描重启：确认 `dumpsys bluetooth_manager` 中长期不再出现 `(Forced)`；确认重启不会打断解锁暂停/自动锁车的信号消失计时；测量耗电与重启瞬间丢广播的概率。
- CompanionDeviceManager 实车验证：手动关联与 `appeared` 已在车边 debug 验证；待验证未选择钥匙时第二项不可点击、手动点击后仅关联第一项当前钥匙（换钥匙替换旧关联）、已关联点击第二项解除、取消/拒绝关联的日志与提示；确认息屏/锁屏下 `CompanionDeviceService` 能被系统拉起并显示 `companion appeared/disappeared`，以及出现时能否在 ColorOS 下成功启动领克服务；验证 `onDeviceDisappeared` 延迟、RPA 轮换后的长期观察、重启后 `startObservingDevicePresence` 重新生效、取消关联清理；对照“息屏自动唤醒因 ColorOS 拦截后台启动领克而失败”的场景。
- 自动锁车严格模式实车验证：系统关联已建立时，BLE 扫描被挂起/未运行，离开后依赖系统关联 `disappeared` + 10 秒无出现信号触发锁车；`disappeared` 与 BLE 广播冲突时不触发锁车；进程/服务被杀后 `disappeared` 能否拉起 `WakeService`（`REQUEST_COMPANION_*` 权限），以及等待卡片/主机查询期间不误锁车；核对唤醒记录和自动锁车记录的应用扫描/系统关联来源标识及日志文件内容。
- 暂停恢复：卡片锁态切换、BLE 信号消失 60 秒、主机连接/断开；主机连接时应优先暂停；关闭「暂停唤醒」后主机连接/卡片解锁不再暂停且不触发自动锁车，重新开启后按当前主机/卡片状态恢复暂停。
- 自动锁车：开启开关后，解锁期间收到数字钥匙广播 → 离开 10 秒无广播 → 卡片仍显示已解锁 → 自动点击 `fr_unlock` 内的锁定按钮 → 官方确认弹窗标题匹配上锁并点击 `tv_verify` → 卡片变为已锁定；同时验证开关关闭不变、主机连接不触发、确认标题不匹配不点击、失败/15 秒超时后恢复唤醒。
- 保活：开机恢复、无障碍悬浮窗下息屏前台提升与亮屏撤销、长期耗电和发现延迟、其他机型。
- 运行日志：实车/长时间运行后检查 `lynkwake.log` 内容是否足够定位问题（屏幕、FGS、扫描、唤醒）。
- 构建环境：WSL 下调用 Windows 版 JDK/SDK 构建时，Gradle 不能直接在 `\\wsl.localhost` UNC 路径运行（FileHasher「句柄无效」），需先把仓库复制到 Windows 本地盘（如 `D:\tmp\...`）再 `gradlew.bat`。
- 发布：GitHub Actions 签名发布流程。
