# lynk-wake 交接与车边调试文档

> 给换电脑后的新会话看。

## 0. 开发与提交流程（重要）

- **未得到用户明确指令时，禁止私自提交代码（不要自动执行 `git commit`）**；
- 用户明确要求提交时，在功能开发并验证完成后统一提交一次；
- 提交时 commit message 使用**一句简短的中文**；
- 版本号仅在用户明确要求时修改。

## 1. 项目目标（只做这一件事）

在后台探测已绑定车机的 BLE 广播，然后唤醒领克官方 App 的数字钥匙服务：

```
LynkKey 车机广播 → 本 App 后台服务扫描 → startForegroundService(领克 MiuiService)
                                                          ↓
                                           领克 App 自己完成接近解锁/远离上锁
```

明确不做：

- 不点官方卡片、不处理官方确认弹窗；可选的「车辆状态」锁态检测只读托管领克官方中型卡片的车锁状态（用于已解锁时暂停唤醒）
- 不读取车况、不点官方卡片、不处理官方确认弹窗
- 不做穿戴/语音/米家/自动锁车逻辑
- 不主动连接车机 GATT（只扫描广播）
- 不修改/反编译/注入领克 App，不绕过官方权限
- 不使用无障碍读屏/自动化、不后台静默拉起 Activity；允许 1×1 透明悬浮窗保活（可选开启无障碍服务改用 `TYPE_ACCESSIBILITY_OVERLAY`，不读取屏幕内容；未开启时回退普通 `SYSTEM_ALERT_WINDOW` 悬浮窗）

## 2. 当前状态（2026-12-19）

- 项目目录：`/home/zzc/open/lynk-wake`
- 包名 / applicationId：`io.github.zcteo.lynkwake`（debug 构建 `applicationIdSuffix = ".debug"` → `io.github.zcteo.lynkwake.debug`，可覆盖/共存 release；debug 追加 `versionName` 后缀 `_debug` 并使用带小虫调试角标的图标）
- 应用名：`领克唤醒`（debug 构建显示 `领克唤醒Debug`）
- Kotlin，minSdk 31，targetSdk 35，compileSdk 36
- Gradle 8.13 / AGP 8.13.2 / Kotlin 2.2.20
- 已通过：`:app:assembleDebug`、`:app:lintDebug`
- 已在 OPPO `PHY110`（Android 17 / SDK 37）真机安装并验证能冷启动
- **尚未在车旁验证完整链路**（等待本次去车边调试）
- 启动图标使用原生自适应格式，仅参考用户手机桌面「腕上车控」的圆润模型质感，采用独立的简约配色：中浅灰蓝渐变底（`#B7D0DF` → `#92B4CB` → `#7398B3`）、银白车身、深蓝玻璃、青色信号波纹和暖黄色车灯，在提亮背景的同时保留主体的明暗差，保留柔和高光与接触投影。保留现有车形和上方两道信号波纹，车子、波纹及接触投影以画布中心等比放大 15%，彩色和单色图标同步调整；debug 小虫维持放大后的尺寸，略向右下调整以留出间距。按用户要求去掉车下方「LYNK & CO」字样。正式版和 debug 使用相同配色，debug 右上使用小虫调试角标（身体、触角及六条腿），小虫宽高放大约 41%（缩放从 `0.44` 调为 `0.62`），位置略向内调整以留出裁切余量；红色（`#C62828`）小虫直接叠加在图标上，不带白色底框；单色主题图标同步使用相同大小和位置的小虫标识。本轮只调整图标资源，不改变功能或版本号；按用户要求仅构建和 lint，由用户在 Android Studio 查看效果，不安装到手机。

### 2.1 界面调整与真机复核（2026-12-21）

- 首页参考 GKD 的浅色圆角卡片样式，依次显示：服务总开关、选择车机、并排的扫描记录与唤醒记录、保活设置、使用说明；普通卡片最小高度 76dp，卡片间距 8dp。
- 车机检测/扫描、两类记录、保活设置、说明均使用二级页面；工具栏返回和系统返回可回到首页。手动唤醒入口移至「唤醒记录」，唤醒调用和结果确认逻辑保持原实现。
- `DashboardUi.kt` 集中管理卡片、图标、开关绘制和颜色；仍使用原生控件，没有新增依赖。
- 在 OPPO `PHY110` / Android 17 上完成：首页与全部二级页面、扫描开始/停止、未选车机时的开关校验、工具栏/系统返回、说明页滚动、最近任务锁定说明弹窗检查。
- 按用户要求，将手机上 release 页面可见的已选车机名称导入 debug 配置；release 私有数据不可调试读取，因此没有复制其地址、记录或保活设置。现有服务支持仅按名称扫描，收到广播后更新地址。用户配置未写入仓库。
- 导入名称后，真机验证总开关可以启动 `WakeService`、进入「等待车机信号」，并能够停止服务；验证后调试版保持关闭，release 的后台检测保持原运行状态。
- 手动唤醒结果：`唤醒结果：成功`；唤醒记录和首页摘要同步更新。领克 App `4.3.3`，主进程、`:dkservice`、`MiuiService`、`DigitalKeyBgService` 均存在，两个服务均为前台状态。本轮没有强停领克 App，不作为冷启动验证。
- `:app:assembleDebug`、`:app:lintDebug` 通过，已覆盖安装 debug 包。附近无车机，**未在实车验证**接近解锁、远离上锁或广播触发唤醒。

### 2.2 保活提醒、快捷开关与弹窗（2026-12-21）

- 用户打开服务总开关后，检测悬浮窗保活、电池优化豁免、自启动确认、最近任务锁定确认、快捷开关添加状态、最近任务隐藏；有未完成或待确认项时显示提醒，不阻止本次检测。无障碍为可选项，不计入提醒。自动恢复服务不重复弹出提醒。
- 悬浮窗、电池优化和最近任务隐藏读取实际授权/设置；自启动和最近任务锁定没有通用读取入口，界面明确显示「待手动确认 / 已手动确认」，由用户在说明弹窗中确认或撤销，不能将打开过系统设置视为已完成。
- 保活页新增「快捷开关唤起」，提供带磁贴图标的添加步骤；Android 13+ 可调用系统添加面板。`WakeTileService.onTileAdded/onTileRemoved/onStartListening` 和系统添加结果同步状态；旧数据无状态时显示「待检查」。
- 磁贴关闭检测仍在服务中完成；磁贴开启检测改为响应用户点击，打开 `MainActivity` 并由前台 Activity 启动普通 `WakeService`，兼容后台启动限制，同时执行保活提醒。没有后台静默拉起。
- 自有弹窗统一浅紫灰底、28dp 圆角、24sp 标题和无边框文字按钮；去掉系统按钮默认的阴影、描边及凸起动画。弹窗跟随页面切换和 Activity 销毁清理。
- 手动唤醒卡片保留点击操作，移除右侧箭头；唤醒历史使用不可点击的状态圆点、文字和细线列表，去掉重复的「手动：成功 / 失败」，保留时间、来源和已有的额外诊断文字。
- 真机已验证：六项提醒且不包含无障碍、「稍后设置」保留服务运行、「前往设置」跳转、自启动和锁定手动确认入口、隐藏取消后开关还原、系统添加磁贴及添加/移除状态同步。
- 真机已验证：停止检测后回收 debug 进程，点击系统磁贴能打开应用、启动检测并显示提醒；已添加的磁贴不再列入缺失提醒，再次点击可停止检测。本轮为验证临时添加的 debug 磁贴已移除，debug 检测已关闭，release 设置未修改。未测试系统「强行停止」后的恢复。
- 最新 debug 包已通过 `:app:assembleDebug`、`:app:lintDebug` 并覆盖安装；真机复核「悬浮窗保活」名称、保活提醒、无箭头的手动唤醒、只读历史列表及结果去重。手动唤醒成功，记录增加且仍能显示时间和来源。
- 本轮没有修改官方唤醒链路，领克 App 仍为 `4.3.3`，主进程、`:dkservice` 及两个数字钥匙服务均存在。附近无车机，**未在实车验证**。

### 2.3 蓝牙权限撤销与授权后继续操作（2026-12-21）

- 「蓝牙与权限」、服务总开关、已连接车机检测、附近扫描统一申请缺失的蓝牙权限。申请回调确认系统不再显示授权框时，展示「需要附近设备权限」说明及「去设置」入口；申请被中断的空回调不误判为永久拒绝，首次申请不直接跳设置。
- 授权前记录用户发起的开启检测、检测已连接车机或扫描操作，授权成功后继续执行一次，无需重复点击；从「去设置」进入系统权限页、授权后返回也继续原操作。待执行操作及等待设置返回状态随 Activity 保存，取消或拒绝不会开启服务。
- 撤销权限后刷新界面时，清除失效的后台检测开启记录、停止服务并同步运行状态；首页显示「未开启 · 缺少附近设备权限」，总开关关闭，避免服务已停而开关仍开启。
- OPPO PHY110 / Android 17 真机已验证：既有 `monitoring=true` 且权限被撤销时，首页开关关闭且记录清除；点击开启、在系统授权框选择允许后直接进入「等待车机信号」，无需第二次点击；拒绝且系统不再弹框时显示设置引导，取消保持关闭，再次点击仍可进入引导；通过「去设置 → 权限管理 → 附近的设备」授权并返回后自动开启检测。
- `:app:assembleDebug`、`:app:lintDebug` 通过，已覆盖安装 debug 包。验证结束后 debug 蓝牙权限为已允许、后台检测关闭。附近无车机，**未在实车验证**。

### 2.4 统一必需权限检查与精简车机页（2026-12-21）

- 删除「选择车机」页的「蓝牙与权限」卡片，保留当前车机、检测已连接车机、扫描附近车机和扫描结果。
- 进入应用时统一检查「附近设备」权限，缺少时自动申请一次；拒绝后显示「授权 / 退出」，系统不再弹出申请时显示「去设置 / 退出」。引导不能通过返回键或点击空白处关闭，不在定时刷新中反复弹系统授权框。
- 单纯进入应用并授权不启用后台检测；用户从快捷开关或具体功能发起的待执行操作仍在授权后继续一次，等待系统权限页/蓝牙设置页返回的状态随 Activity 保存；待执行操作使用持久化的一次性标记，执行前清除；磁贴每次点击携带独立请求标识，已处理的旧 Intent 不再次执行，防止系统恢复旧页面或覆盖安装后重复开启服务。撤销权限后仍清除失效运行记录、关闭开关。
- 开启服务、检测已连接车机、扫描附近车机时，若蓝牙关闭则显示「请先打开蓝牙」和系统设置入口；开启蓝牙并返回后继续原操作，取消则不执行。打开系统设置失败时保留权限引导或清理待执行状态。
- OPPO PHY110 / Android 17 真机已验证：授权状态进入应用不弹权限框且服务保持关闭；车机页已无权限按钮；手动撤销权限后重新进入会自动申请，允许后服务仍关闭；拒绝后显示必需权限引导，返回键及空白点击不能跳过，「退出」正常关闭应用；永久拒绝提供设置入口；快捷开关发起开启操作、在设置页授权并返回后进入「等待车机信号」，无需重复点击；关闭服务后覆盖安装并恢复页面，不会重放旧的开启请求，新的开启请求仍有效。
- 本轮未切换手机的全局蓝牙开关，蓝牙关闭引导及开启后恢复待后续验证。`:app:assembleDebug`、`:app:lintDebug` 通过，最新 debug 包已覆盖安装；验证结束后蓝牙权限已允许、debug 后台检测关闭。附近无车机，**未在实车验证**。

### 2.5 息屏临时前台服务提高扫描频率（2026-12-22）

- 背景：AOSP 蓝牙栈会将后台应用息屏扫描降为 `SCAN_MODE_SCREEN_OFF`（默认 512 ms 窗口 / 10240 ms 间隔）；前台服务的 `SCAN_MODE_BALANCED` 可对应 `SCREEN_OFF_BALANCED`（默认 183 ms / 730 ms）。厂商可进一步调整参数，本机控制器实测值见下文。
- `WakeService` 新增 `ACTION_SCREEN_ON` / `ACTION_SCREEN_OFF` 监听：息屏时调用 `startForeground(..., FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)` 临时提升为前台服务，通知渠道 `IMPORTANCE_MIN`（静默、不显示角标）；亮屏时调用 `stopForeground(STOP_FOREGROUND_REMOVE)` 撤销通知并退回普通 Service；服务销毁时同样撤销。
- Manifest 新增 `FOREGROUND_SERVICE`、`FOREGROUND_SERVICE_CONNECTED_DEVICE` 权限，`WakeService` 声明 `android:foregroundServiceType="connectedDevice"`；未申请 `POST_NOTIFICATIONS`。
- 后台提升若被 Android 12+/15+ 或厂商拦截（`ForegroundServiceStartNotAllowedException`、`SecurityException` 等），捕获后继续以普通 Service 按原 10 秒间隔扫描。Android 15+ 的 SAW 豁免要求进程实际显示 `TYPE_APPLICATION_OVERLAY` overlay；使用无障碍 `TYPE_ACCESSIBILITY_OVERLAY` 时不计入 `hasOverlayUi`，可能提升失败。
- 未新增依赖、未修改版本号；`:app:assembleDebug`、`:app:lintDebug` 通过。
- **2026-12-22 真机复核：不能判为稳定通过。** OPPO `PHY110` / Android 17 上，第一次息屏因 `ACTIVITY_VISIBILITY_GRACE_PERIOD` 放行、`isForeground=true`；但 debug 扫描仍出现 `Suspended`，后续再次息屏时前台提升被 `DENIED`，普通服务随后因应用空闲停止。手动唤醒成功，领克两项数字钥匙服务和 BLE 扫描均启动，**未在实车验证**。
- **2026-12-22 后续对照：保留临时前台方案。** 仅开启 Android「忽略电池优化」后，连续三轮息屏提升均以 `SYSTEM_ALLOW_LISTED` 放行，亮屏约 2 秒后退回普通服务，但 ColorOS `OplusHansManager` 仍代理暂停 debug 的 BLE 扫描。将本应用「应用详情 → 耗电管理」从「智能优化后台运行」改为「完全允许后台行为」后，再次三轮息屏/亮屏均成功，debug 扫描未再暂停。
- 手机控制器息屏扫描会短暂使用 `730 ms / 182.5 ms`，随后实际调整到 `3200 ms / 160 ms`；不能把 AOSP 默认参数当成本机的保证，也不能据此承诺发现车机的延迟。仍未测长期耗电和实车发现延迟。
- 用户要求亮屏没有前台服务常驻通知，因此不采用检测期间持续前台服务；保留「息屏临时提升、亮屏撤销」，补清应用内保活说明、自启动引导和 README 的两层后台设置。新版已通过构建与 lint 并覆盖安装，约 4 分钟持续锁屏观察中扫描未暂停，亮屏约 2 秒后已撤销前台状态。调试版检测当前保留开启；新引导的逐项亮屏点击检查仍待解锁后完成。

### 2.6 区分电池优化豁免与后台运行权限（2026-12-22）

- 保活设置将「忽略电池优化」改为「电池优化豁免」；状态明确为「已豁免 · 后台运行需另行确认」或「未豁免 · 点击申请」，只依据 Android 的实际豁免状态显示，不代表厂商后台限制已全部解除。
- 已豁免时再次点击会解释两项设置的区别，并提供「打开应用详情」；尚未豁免时继续调用原有系统申请入口。
- 系统应用详情入口保留在电池优化豁免说明弹窗中，不增加重复的独立按钮；使用标准系统入口，方便检查后台运行、自启动等设置，不自动修改或确认这些设置。
- 开启检测时的保活提醒同步说明两项设置独立。按用户要求删除独立验证文档，必要的结论保留在本文件。
- 按用户要求将 `baseVersionName` 从 `0.2.0` 升至 `0.2.1`，由现有计算规则自动得到 versionCode `201`。

### 2.7 唤醒失败原因记录、重试与待定方案（2026-12-23）

- 真机 release `0.2.1` 在 2026-12-23 20:32:54 出现一次自动唤醒失败：扫描记录为 `-60 dBm`，约 1 秒后记为失败；`dumpsys usagestats` 显示 20:32:53 刚亮屏并解除锁屏，同时 `WakeService` 撤销了息屏前台服务；领克 App 上一次服务活动在 17:05，当时需要冷启动。20:32:59 打开本应用，20:33:08 手动唤醒成功；20:34:56–20:51:18 的自动唤醒全部成功。20:32 没有领克 `FOREGROUND_SERVICE_START` 事件；logcat 已滚动，暂不能确定是 Android 15+ 后台 FGS 限制还是 ColorOS 启动管理拦截。
- `WakeLauncher.wake` 每次只执行一次独立唤醒，并把本次结果单独写入一条唤醒记录（`WakeLog.detail`，SharedPreferences `wake_logs` 第 5 列）：成功只记录成功，不写额外详情；失败记录原因（`startForegroundService` / `startService` 异常类型与 message、`bindService` 返回 `false` 或异常、`onBindingDied` / `onServiceDisconnected`、5 秒探测超时）以及当时的上下文（屏幕/锁屏状态、`WakeService` 前台或普通后台服务、悬浮窗类型、普通悬浮窗权限）。`WakeService` 在自动唤醒失败后等待 1 秒再发起下一次独立 `wake`，最多 5 次（首次 + 5 次重试，共 6 次尝试）；不合并多次原因、不标第几次，也不对结果做链式特殊处理；成功仍按原逻辑暂停扫描 2 分钟。
- 待定方案（方案 3，暂不实施）：把 1×1 保活悬浮窗改为在已授权「显示在其他应用上层」时优先使用 `TYPE_APPLICATION_OVERLAY`，而不是 `TYPE_ACCESSIBILITY_OVERLAY`，以利用 Android 15+ 对 `SYSTEM_ALERT_WINDOW` 且实际显示 `TYPE_APPLICATION_OVERLAY` 的后台 FGS 启动豁免（无障碍 overlay 不计入 `hasOverlayUi`）。代价是可能触发系统“正在其他应用的上层显示内容”提示；需等后续拿到确切的失败信息、确认是后台 FGS 启动限制后再真机验证决定是否实施。
- 2026-12-23 真机 debug 验证：`:app:assembleDebug`、`:app:lintDebug` 通过；手动唤醒成功，唤醒记录只显示“唤醒成功”，无额外详情；临时把目标包名改为不存在的 `com.lynkco.customer.nonexistent` 并在 `WakeService.onStartCommand` 主动触发一次自动唤醒，观察到 6 条独立 `自动：失败` 记录（初始 + 5 次重试，间隔约 1 秒），每条详情均为 `bindService 返回 false；WakeService：普通后台服务；尝试时屏幕：亮屏/未锁屏；尝试时悬浮窗：无（普通悬浮窗权限：未授权）`；测试后已恢复代码和 debug 数据。
- 按用户要求将 `baseVersionName` 从 `0.2.1` 升至 `0.2.2`，由现有计算规则自动得到 versionCode `202`；未在真实车机/锁屏冷启动场景复现失败，真实失败原因与方案 3 是否实施仍需实车验证。

### 2.8 车辆锁态检测（2026-12-23）

- 需求：车辆已解锁时不要再持续唤醒领克 App（非常耗电）；检测到已解锁暂停唤醒，直到检测到车辆锁定或车机蓝牙信号消失后恢复。
- 新增 `LynkCardMonitor.kt`：使用 `AppWidgetHost`（`HOST_ID = 0x4c57`，只创建 view、不加入窗口）只读托管用户授权的领克官方桌面中型卡片（`com.lynkco.vehicle.widget.ListWidgetProvider`）。`createView` 之后调用 `startListening`，才能拿到系统缓存的当前 RemoteViews；不点击、不修改卡片（卡片视图仅在「车辆状态」页只读展示）。
- 锁态解析沿用 `pocket-car-control` 的证据规则：遍历 `fr_unlock` / `fr_window` / `fr_kjck` / `fr_ccqk` 槽位；优先用领克官方锁图标（`ic_ck_js_off*` / `ic_ck_js_on*`、`icon_usp_car_control_lock_close/open`）的 96×96 归一化像素比对，其次用 contentDescription 文本（「车门已解锁」等）；两者冲突、处于加载/确认态或均无法识别时返回 `UNKNOWN`，不猜测、不改变暂停状态。
- `WakeService` 行为：卡片回调 `UNLOCKED` → `pausedForUnlock = true`，收到车机广播只更新信号记录、不唤醒领克 App（仍保持低功耗 BLE 扫描以观察信号是否消失）；卡片回调 `LOCKED` → 解除暂停；解锁暂停期间连续 `UNLOCK_SIGNAL_LOST_MS = 60_000L` 未收到车机广播 → 解除暂停；若之后再次唤醒时卡片仍显示已解锁，则本次唤醒后重新进入暂停，避免信号短暂消失导致反复唤醒。
- 绑定流程：首页「车辆状态」→ 绑定领克官方卡片；`AppWidgetManager.bindAppWidgetIdIfAllowed` 失败时启动 `ACTION_APPWIDGET_BIND` 系统授权页；Manifest 声明 `BIND_APPWIDGET`（`tools:ignore="ProtectedPermissions"`）。绑定/移除后通过 `WakeService.ACTION_RELOAD_CARD` 让运行中的服务重建卡片会话；`Prefs.widgetId` 保存 appWidgetId。
- 界面展示：仅「车辆状态」页面只读展示同一个 `AppWidgetHostView`（155dp 高，拦截触摸不转发给官方按钮），位于绑定/移除按钮之后、说明之前；`LynkCardMonitor` 为进程内单实例，Activity 与 `WakeService` 共用同一 host。
- 界面合并（2026-12-23）：首页「选择车机」与「车辆锁态检测」合并为「车辆状态」；「车辆状态」页包含当前车辆（车机名 · 锁态）、检测已连接车机、扫描附近车机、绑定/移除卡片、卡片只读预览和说明；扫描附近车机结果改为弹窗列表；“绑定领克官方卡片”与“移除卡片绑定”按是否已绑定互斥显示且使用同一图标；首页锁态只显示状态本身（如「已锁定」）。
- 界面调整（2026-12-24）：按用户要求将「车辆状态」页的「当前车机」「当前锁态」两张卡片合并为一张「当前车辆」卡片，副标题显示「车机名 · 锁态」（如 `Lynk&CoVehicle123 · 已锁定`）；首页「车辆状态」入口副标题逻辑保持不变。
- 未绑定卡片、未授权或读不到锁态时完全保持原有唤醒逻辑。
- 2026-12-23 本机（OPPO PHY110 / Android 17，领克 4.3.3）debug 验证：`:app:assembleDebug`、`:app:lintDebug` 通过；在「车辆状态」点击绑定后系统 `AllowBindAppWidgetActivity` 弹窗正常，确认后 `dumpsys appwidget` 显示卡片绑定到 hostId `0x4c57`（19543）；开启检测后日志出现 `LynkCard: card lock state -> LOCKED`，页面只读展示出官方卡片；验证后已关闭 debug 后台检测，卡片绑定保留在 debug 应用中。
- **未在实车验证**：车辆解锁/锁定切换时卡片回读与暂停/恢复时序、蓝牙信号消失 1 分钟恢复、release 构建。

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
| `MainActivity.kt` | 五行首页、各二级页面、授权与车机选择、服务开关、保活设置与最近任务隐藏 |
| `DashboardUi.kt` | 共用卡片、图标、开关与颜色，不依赖 AndroidX |
| `WakeService.kt` | 普通 Service（`START_STICKY`，无常驻通知）：BLE 扫描 → 唤醒领克 App；自动唤醒失败后 1 秒间隔独立重试最多 5 次；车辆已解锁时暂停唤醒（卡片锁定或信号消失 1 分钟后恢复）；运行期间挂载 1×1 悬浮窗；息屏时临时提升为 `connectedDevice` 前台服务，亮屏撤销（见 §2.5） |
| `LynkCardMonitor.kt` | 只读托管领克官方中型卡片（`AppWidgetHost`），绑定/解绑与锁态解析（图标像素 + contentDescription） |
| `WakeLauncher.kt` | 共用唤醒链路：`wake` 单次独立唤醒并单独记录成功/失败原因，不做重试或结果合并 |
| `KeepAliveOverlay.kt` | 1×1 透明悬浮窗保活（无障碍 overlay 优先，普通 `SYSTEM_ALERT_WINDOW` 备用） |
| `KeepAliveA11yService.kt` | 可选无障碍服务：仅挂载 `TYPE_ACCESSIBILITY_OVERLAY`，不读取屏幕内容 |
| `BootReceiver.kt` | 开机广播恢复（仅 `monitoring == true`） |
| `WakeTileService.kt` | 快捷设置磁贴开关 |
| `Prefs.kt` | 车机、后台检测、卡片绑定 id（`widget_id`）、最近任务隐藏、自启动/锁定手动确认、磁贴添加状态与持久化记录 |
| `WakeState.kt` | 运行状态、最近信号、最近唤醒结果、卡片锁态与解锁暂停标记；SharedPreferences 持久化最近 100 条信号/唤醒日志（含唤醒失败详情，点击界面可查看） |

### 车辆状态（车机选择与锁态检测）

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

- `WakeService` 是普通 Service（`START_STICKY`，无常驻通知）；Android 8+ 后台执行限制可能停止它，需客户端/保活手段配合
- 扫描使用 `SCAN_MODE_BALANCED`；息屏时临时提升为 `connectedDevice` 前台服务（见 §2.5），亮屏撤销通知并退回普通 Service
- `ScanFilter` 同时加入：
  - 名称过滤：`setDeviceName(car_name)`（用于地址轮换）
  - 地址过滤：`setDeviceAddress(car_address)`（兼容旧地址）
- 唤醒结果确认：`WakeLauncher` 在 `startForegroundService` 后对 `MiuiService` 做一次 5 秒 `bindService` 探测；`onServiceConnected`/`onNullBinding` 视为“成功”，超时或异常视为“失败”；自动唤醒失败后由 `WakeService` 等待 1 秒再发起新的独立 `wake` 调用，最多 5 次（含首次共 6 次尝试），每次调用无论成功/失败都单独写入一条唤醒记录，失败时附带原因和上下文；界面和 toast 只显示最终“唤醒成功 / 唤醒失败”，不显示中间“确认中”提示
- 匹配到车机广播后：
  - 更新 `lastSeenAt` / `lastRssi`
  - 调用：

```kotlin
Intent("com.geely.geometry.miuiservice.action")
    .setPackage("com.lynkco.customer")
startForegroundService(intent)
```

  - `startForegroundService` 抛异常时回退一次 `startService(intent)`；异常原因会随该次失败写入唤醒记录
  - 暂停扫描 2 分钟（`WAKE_COOLDOWN_MS = 120_000L`），降低耗电和重复唤醒
  - 车辆已解锁时暂停自动唤醒：卡片锁态为 `UNLOCKED` 时收到广播只记录信号、不唤醒；卡片变 `LOCKED` 或车机信号持续 `UNLOCK_SIGNAL_LOST_MS = 60_000L` 消失后恢复；未绑定卡片或锁态未知时保持原逻辑（见 §2.8）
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
- 快捷设置磁贴：`WakeTileService`，用户点击后切换后台检测；开启时打开主界面，由 Activity 检查 BLE 权限、车机及蓝牙后启动检测并检查保活设置；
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

打开首页服务总开关。也可以先进入「唤醒记录」点“手动唤醒”确认“直接唤醒 → 领克 App 起服务/扫描”这一段链路，再测试自动探测。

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

先在 App「唤醒记录」查看每次独立唤醒的失败原因（重试会按 1 秒间隔各记一条）；需要系统日志时再看：

```bash
"$ADB" logcat -d -v time | grep -iE 'ForegroundServiceStartNotAllowed|SecurityException|Background start|lynkwake|MiuiService' | tail -100
```

- 若是 `ForegroundServiceStartNotAllowedException`：亮屏时本 App 的 `WakeService` 为普通 Service（无前台通知），从后台启动领克 FGS 可能被 Android 12+ 限制；息屏时 `WakeService` 会临时提升为前台服务，可能更易放行。先看 1×1 悬浮窗是否让进程处于 `floatWindow` 状态并放行，必要时实车验证/调整方案；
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

### 7.5 息屏时扫描间隔仍约 10 秒

- 先确认 `WakeService` 是否成功提升为前台服务：

```bash
"$ADB" shell 'dumpsys activity services io.github.zcteo.lynkwake.debug' | grep -E 'WakeService|isForeground|foregroundServiceType'
"$ADB" logcat -d -v time | grep -iE 'LynkWake|ForegroundServiceStartNotAllowed|SecurityException|ScanManager' | tail -80
```

- 若日志出现 `息屏前台服务提升失败`：检查是否授予「显示在其他应用上层」且当前使用 `TYPE_APPLICATION_OVERLAY`（开启无障碍时会切换为 `TYPE_ACCESSIBILITY_OVERLAY`，Android 15+ 可能不满足 SAW 豁免）；也检查 OPPO 自启动/后台运行/电池优化设置。
- 若 `isForeground=true` 但系统仍按 10 秒扫描：确认系统没有额外的扫描限流设置，并通过 logcat `ScanManager` 的 `Scan mode update during screen off` 确认实际模式。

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
- [x] `WakeTileService` 响应用户点击并打开 Activity 启动检测，PHY110 已验证进程回收后的唤起与再次点击停止；系统「强行停止」后的行为仍未验证
- [ ] 后台命中车机时从普通 Service 启动领克 `MiuiService` FGS 是否被 Android 12+ 拦截（未实车验证）
- [x] OPPO PHY110 / Android 17：开启 Android 电池优化豁免与 ColorOS「完全允许后台行为」后，三轮息屏临时提升成功、扫描未暂停；缺少后者时前台服务仍可能被厂商冻结，失败回退也不能保证继续扫描
- [ ] 亮屏后前台通知是否立即撤销、无残留；无障碍 `TYPE_ACCESSIBILITY_OVERLAY` 场景下能否提升成功（未验证）
- [x] 本机息屏控制器扫描参数：短暂 `730 ms / 182.5 ms` 后调整为 `3200 ms / 160 ms`，不保证 AOSP 默认参数
- [ ] 息屏持续检测的长期耗电、实车发现延迟及其他机型参数
- [ ] 1×1 悬浮窗触发系统「正在其他应用的上层显示内容」提示（已在本机确认，非本应用通知）
- [x] 车辆锁态检测（本机 debug）：`ACTION_APPWIDGET_BIND` 授权页、`AppWidgetHost` 绑定 hostId `0x4c57`、后台 Service 收到领克卡片更新并解析 `LOCKED`、页面只读展示官方卡片
- [ ] 车辆锁态检测（实车待验证）：解锁/锁定切换时锁态回读、解锁暂停与锁定/信号消失 1 分钟恢复的时序、release 构建

### 8.1 GitHub Release 自动发布

- 工作流 `.github/workflows/release.yml`：tag 触发（`v*`），校验 `^v[0-9]+\.[0-9]+\.[0-9]+$`；
- 去掉 `v` 的版本必须等于 `app/build.gradle.kts` 的 `baseVersionName`，不一致即失败、不发布；
- Secrets：`RELEASE_KEYSTORE_BASE64`、`RELEASE_KEYSTORE_PASSWORD`、`RELEASE_KEY_ALIAS`、`RELEASE_KEY_PASSWORD`；
- release 本地/CI 签名环境变量：`RELEASE_KEYSTORE_PATH`、`RELEASE_KEYSTORE_PASSWORD`、`RELEASE_KEY_ALIAS`、`RELEASE_KEY_PASSWORD`；未设置时为 unsigned；
- 发布资产：`lynkwake-<versionName>.apk`（GitHub Release）。

## 9. 下一步可调参数/代码点

- `WakeService.WAKE_COOLDOWN_MS`：当前 `120_000L`（2 分钟）
- 扫描模式：当前 `SCAN_MODE_BALANCED`；息屏临时前台服务下对应 `SCREEN_OFF_BALANCED`（183 ms / 730 ms）；若需更灵敏可评估 `LOW_LATENCY`（100 ms / 100 ms，耗电高）
- 息屏前台提升：`WakeService.syncForegroundState()` / `promoteForeground()`；失败日志 tag `LynkWake`
- 若名称过滤不可靠：改为空 `ScanFilter` + 回调里按 `scanRecord.deviceName`/`device.name` 匹配
- 若 FGS 启动失败：记录失败原因并考虑 `bindService` 探测（注意 `MiuiService` 实际工作在 `onStartCommand`，纯 bind 可能不够）
- 若官方 App 被回收：可在访问期间保持 `bindService` 或周期唤醒（会牺牲低功耗）
- 若 RPA 导致旧地址失效：保存最近看到的新地址，并考虑维护已核对地址历史
