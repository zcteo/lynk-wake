# 开发交接

开发规则、架构、技术约束及构建/安装命令见 [AGENTS.md](../AGENTS.md)；技术证据见 [BACKGROUND.md](BACKGROUND.md)。本文只维护当前状态和待验证项，不记录变更过程；工作区是否有未提交改动以 `git status` 为准。

## 当前状态

- 功能：BLE 发现数字钥匙后唤醒领克官方服务；卡片锁态与车机主机蓝牙用于暂停唤醒；新增默认关闭的「离车补锁」（数字钥匙信号从有到无且卡片仍解锁时点击官方卡片锁定按钮）。界面和行为约定见 `AGENTS.md` 第 6 节。
- 后台扫描改为 PendingIntent 版 `startScan(filters, settings, PendingIntent)` + 动态 `RECEIVER_NOT_EXPORTED` 接收器（结果/错误），息屏 FGS 提升保留；已通过 `:app:assembleDebug` / `:app:lintDebug`。真机（debug，OPPO PHY110 / Android 17，领克 App 4.3.3）：息屏 2 分钟 `Suspended +0`（改前 `ScanCallback` 同条件 `Suspended +120s`）；用匹配全部广播的临时过滤器验证过结果投递（11 条结果 → 信号记录 + 自动唤醒成功，WakeLauncher 成功）；停止检测可清理 PendingIntent 扫描；临时过滤器已还原；未在实车验证接近解锁/远离上锁。
- 新增 `AppLog` 文件日志（`/sdcard/Android/data/<包名>/files/lynkwake.log`，512 KB 轮转 `.1`），已覆盖服务/屏幕/FGS/扫描/信号/唤醒/主机/卡片事件；debug 实测文件写入、亮灭屏事件与轮转正常。
- 真机环境：OPPO `PHY110` / Android 17，领克 App `4.3.3`。当前 debug 已覆盖安装并成功启动，已有配置保留。
- **当前代码未完成真机唤醒回归，未在实车验证完整链路。** 安装成功不等于扫描、唤醒或解锁已验证。

## 维护注意

- 页面与共用布局在 `res/layout`，文案在 `strings.xml` / `strings_help.xml`，固定颜色在 `values/colors.xml`，状态色在 `res/color`，样式及共享语义尺寸集中在 `appearance.xml`；自定义控件改动后先构建、同步项目再检查预览。
- 卡片界面与后台监听复用同一个 Host/View；重复确认同一绑定 ID 必须幂等，避免预览停在旧视图。
- 保留四字段旧唤醒日志读取及 `WakeLog.result` 回退显示，旧记录可能只有该字段保存失败原因。
- `monitoring` 只有保存为 `true` 才恢复检测；`tileAdded` 仍需区分未记录与明确未添加。
- OPPO 冷启动唤醒需用户在系统「关联启动」放行**领克**；电池优化豁免与「完全允许后台行为」是独立设置。

## 待验证

- 真机回归：数字钥匙检测/扫描、卡片绑定与锁态读取、主机选择、手动唤醒；核对领克主进程、`:dkservice`、`MiuiService`、`DigitalKeyBgService`。
- 实车：接近解锁/远离上锁完整链路、冷启动与息屏耗时；后台命中广播时启动领克前台服务是否受限。
- 新扫描方式：实车息屏接近解锁/远离上锁；长期息屏扫描耗电（PendingIntent 扫描在息屏保持 Active）；未选 PendingIntent 扫描过滤为空（必须保留名称/地址过滤）。
- 暂停恢复：卡片锁态切换、BLE 信号消失 60 秒、主机连接/断开；主机连接时应优先暂停。
- 离车补锁：开启开关后，解锁期间收到数字钥匙广播 → 离开 10 秒无广播 → 卡片仍显示已解锁 → 自动点击 `fr_unlock` 内的锁定按钮 → 官方确认弹窗标题匹配上锁并点击 `tv_verify` → 卡片变为已锁定；同时验证开关关闭不变、主机连接不触发、确认标题不匹配不点击、失败/15 秒超时后恢复唤醒。
- 保活：开机恢复、无障碍悬浮窗下息屏前台提升与亮屏撤销、长期耗电和发现延迟、其他机型。
- 运行日志：实车/长时间运行后检查 `lynkwake.log` 内容是否足够定位问题（屏幕、FGS、扫描、唤醒）。
- 构建环境：WSL 下调用 Windows 版 JDK/SDK 构建时，Gradle 不能直接在 `\\wsl.localhost` UNC 路径运行（FileHasher「句柄无效」），需先把仓库复制到 Windows 本地盘（如 `D:\tmp\...`）再 `gradlew.bat`。
- 发布：GitHub Actions 签名发布流程。
