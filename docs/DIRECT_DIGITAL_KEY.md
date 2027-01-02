# 方案二：独立数字钥匙接管（Root 研究 → 非 Root 使用）

本文是下一阶段开发交接文档。目标不是继续“唤醒领克 App”，而是在本项目内实现独立的数字钥匙能力：在 root 开发机上完成协议/密钥/登录链路研究，最终让普通未 root 手机安装本项目后也能直接使用数字钥匙控车。

> 2027-01-02 用户明确授权修改 `AGENTS.md` 的范围限制，并要求按方案二推进：先在有 root 的设备上破解协议与登录路线，后续普通手机不依赖 root。

## 0. 当前结论与边界

- 已有功能（BLE 唤醒官方 App、官方卡片锁态、自动锁车等）先保留，作为回退方案。
- 已验证：**不 root 时无法直接接管**，原因：
  1. 领克官方 App 的数字钥匙密钥/证书在官方 App 私有沙箱（`GeelySecurityManager` / `SecuritySuiteSDK` / `libkeyvault` / `libwhitebox` / `svkd`），跨应用不可读；`DigitalKeyBgService` 为 `exported=false`。
  2. OPPO 系统数字钥匙服务 `com.oplus.cardigitalkey/.IccoaDigitalKeyService` 有白名单校验：调用方必须为 `com.lynkco.customer` 且签名匹配（或系统签名权限 `com.oppo.permission.safe.BLUETOOTH`）。测试 App 调用返回 `20021 无此接口访问权限`。
- 本阶段新增目标：
  - Root 机上提取数字钥匙数据、观察 BLE 握手/鉴权/控车，确定完整协议与本地加密数据格式；
  - 研究 GitHub 上可行的领克/吉利登录路线，解决新手机重新登录、申请/下载数字钥匙的问题；
  - 把协议与密钥使用逻辑移植到本项目，最终普通手机只安装本项目即可使用（不再依赖 root、官方 App 或系统数字钥匙白名单）。
- 安全与隐私：真机包、反编译源码、密钥、证书、VIN、设备地址、账号 token **一律不提交仓库**；本地研究产物放 `/tmp/opencode/` 或仓库外目录。

## 1. 已有研究资产（当前这台机器，换机后需重建）

当前机器上的临时产物（不随仓库迁移）：

- 原 APK：`/tmp/opencode/lynk-apk/lynkco-4.3.3-base.apk`（`com.lynkco.customer`，versionName 4.3.3，versionCode 403222140）
- 转储后的原始分片 DEX：`/tmp/opencode/dump2/dex/dex_*.bin`（15 个原始 DEX + 2 个壳 DEX）
- jadx 反编译源码：`/tmp/opencode/jadx-out/{dfad,e177,f911,15aff}/sources/...`
- OPPO 系统数字钥匙 APK 分析：`/tmp/opencode/oplusdk/cardigitalkey.apk`、白名单 `whitelist.xml`、反编译 `jadx-out/oplusdk`
- Root 机/换机后这些都可重新生成，步骤见第 2 节。

### 1.1 保护壳与 DEX 还原方法

APK 的 `classes.dex` 是 KiwiSec 保护壳（`com.kiwivm.security.StubApplication`、`libKwProtectSDK.so`、`libkadp.so`、`libkwsdataenc.so`）：

- Manifest 里 application 是 `com.kiwivm.security.StubApplication`，并带 meta-data：
  - `KWS_MAIN_APP = com.geely.lynkco.main.DevHostAppLike`
  - 缺这个 meta-data 时保护壳会因空 Bundle 崩溃，或只加载空 `mini.dex`、不加载真实业务类。
- 运行时解密后的原始 DEX 被映射到 `/dev/zero` 的 `rw-p` 区域（大小约 145–150 MB，对应 base.apk 的 `classes.dex` 布局），按分片还原为 15 个有效 DEX；DEX 版本是 **037**（不是 035）。
- 内存中的 DEX 头部存在两处需要修复：
  1. `map_off`（DEX header 偏移 52）被改成 `file_size - 1`；
  2. `checksum` / `signature` 与内容不匹配。
- 修复方法（对每个分片 DEX）：
  - 文件最后 12 字节是 `TYPE_MAP_LIST`（type=0x1000）条目，读取其中的 `offset`，写回 header 偏移 52；
  - 重新计算 `signature = SHA1(file[32:])` 写到偏移 12–31；
  - 重新计算 `checksum = Adler32(file[12:])` 写到偏移 8–11；
  - 之后 jadx / dexdump 可正常加载。

**有 root 时推荐直接 dump 官方进程：**

```bash
ADB=adb
$ADB devices -l
$ADB shell 'su -c id'                 # 确认 root 可用
$ADB shell 'pidof com.lynkco.customer'
# 先启动并运行领克 App，确保数字钥匙相关类已加载（进入首页/数字钥匙页面）
$ADB shell 'su -c "cat /proc/<pid>/maps" > /tmp/opencode/lynk-maps.txt'
# 找 /dev/zero 的 rw-p 大映射：
grep '/dev/zero' /tmp/opencode/lynk-maps.txt
# 用 root 读取 /proc/<pid>/mem 对应区间到本地，然后扫描 "dex\n037\0" 并校验
# header_size=0x70、endian_tag=0x12345678
```

无 root 时的回退方法（本次已验证）：用最小克隆 APK 加载原 `classes.dex` 与 `libKwProtectSDK.so` / `libkadp.so` / `libkwsdataenc.so`，Manifest 中 `KWS_MAIN_APP` 指向 `com.geely.lynkco.main.DevHostAppLike`，在 `ContentProvider` 中通过反射 `Class.forName(..., false, cl)` 加载 `DevHostAppLike`、`com.ecarx.blekey.thirdadapter.service.MiuiService`、`com.geely.dk.icce.impl.ICCESDKServiceImpl`，触发保护壳解密后扫描 `/proc/self/mem` 的 `/dev/zero` 映射即可得到 15 个分片 DEX。有 root 后不需要再绕这一套。

### 1.2 DEX 与模块对应关系

| 原始分片 DEX（sha256 前 12 位） | 主要模块 |
| --- | --- |
| `dex_dfad3b586101.bin` | **核心数字钥匙框架**：`com.geely.snc.digitalkey.*`（`base`、`framework`、`iccoa`、`sysble`）、`DkBusinessCenter`、`DigitalKeyRepository`、`GeelySecurityImpl`、`GlDkManagerPriImpl*` |
| `dex_e177ecfdeb42.bin` | **ICCE/Geely 云与 BLE 协议**：`com.geely.dk.icce.*`、`DevHostAppLike` |
| `dex_f91198c55143.bin` | `com.boxing.digitalkey.*`（CCC/系统数字钥匙适配）、`com.ecarx.blekey.thirdadapter.*`（`MiuiService` 等第三方适配） |
| `dex_15aff9cd78a2.bin` | `org.iccoa.android.digitalkey.*`（OPPO 系统数字钥匙 SDK 客户端） |
| `dex_047d810b9acf.bin`、`dex_87c5e0c1656a.bin` | 车辆端 UI/ICCOA 创建/分享、`UspICCOA*`、`ICCEControlChannel`、`EdgeDigitalKeyPlugin` |
| `dex_05a5efe93cfb.bin` | RPA / 蓝牙钥匙相关界面与接口 |
| `dex_f911...` + `dex_cf53...` | `com.boxing.digitalkey` 的 CCC DigitalKeyFramework/JNI |

## 2. Root 设备上的第一阶段工作

### 2.1 环境确认与备份（先做）

```bash
ADB=adb
$ADB devices -l
$ADB shell 'su -c id'
$ADB shell 'getprop ro.product.model; getprop ro.build.version.release; getprop ro.product.cpu.page_size'
$ADB shell 'dumpsys package com.lynkco.customer | grep -E "versionName|versionCode|codePath"'
$ADB shell 'pm path com.lynkco.customer'
```

先备份官方 App 数据与 APK（研究副本，不提交仓库）：

```bash
OUT=/tmp/opencode/root-backup
mkdir -p "$OUT"
$ADB shell 'su -c "tar -cpf /data/local/tmp/lynk-data.tar -C /data/user/0 com.lynkco.customer 2>/dev/null"'
$ADB pull /data/local/tmp/lynk-data.tar "$OUT/"
$ADB shell 'su -c "rm -f /data/local/tmp/lynk-data.tar"'
$ADB shell 'su -c "find /data/app -path \"*com.lynkco.customer*/base.apk\" -print"'
# 拉取 base.apk 到 $OUT/ 并记录路径
```

需要检查的重点目录/文件：

- `/data/user/0/com.lynkco.customer/files/`
  - `svkd/`：`GeelySecurityImpl.initSecuritySdk` 传入 `SecuritySuiteSDK` 的目录（证书/密钥库/用户密钥文件）；
  - `files/.jiagu/`：保护壳 `mini.dex`；
  - 其他数字钥匙相关文件（`userId+vin` JSON、`iccoadk`、`deviceidcache`、`deviceidcache15`、校准数据、备份配置）。
- `/data/user/0/com.lynkco.customer/shared_prefs/`、`databases/`、`no_backup/`、`app_*`：
  - MMKV 存储（map id `ble_sdk`，文件通常在 `files/mmkv/` 或 `shared_prefs` 附近）；
  - 官方账号登录 token / 用户信息 / 车辆信息 / 证书。
- `/data/user/0/com.oplus.cardigitalkey/`：若本机数字钥匙实际存放在 OPPO 系统服务里，备份其 DB/SP，确认是否存在 Lynk 的 ICCOA key；注意这不是最终方案，仅用于对照/提取。
- `/data/misc/bluedroid/`、`/data/misc/bluetooth/`（root）：BLE 配对/bond 信息，只观察，不写仓库。

### 2.2 需要确认的关键问题

1. 当前车钥匙走哪条路径：
   - 本地 `com.geely.snc.digitalkey` BLE 栈（`DigitalKeyBgService` / `DkBusinessCenter`）；
   - 还是 `org.iccoa.android.digitalkey` → OPPO `com.oplus.cardigitalkey`（`IccoaDigitalKeyService`）。
   - 通过日志/文件确认：`DigitalKeySdk` 初始化版本（DK20 还是 DK15，`VehiclePlatform`）、`iccoadk` 文件是否存在、是否有 `cmacKeyCert`、`DigitalKeyEntityGeely` 数据。
2. 用户账号和数字钥匙是如何下发的：
   - 登录 token、车控接口、创建/下载数字钥匙的云 API；
   - 是否与设备指纹（`deviceId`、`deviceId15`、Android Keystore/白盒）强绑定；
   - 换手机后是重新签发新钥匙还是可导入旧钥匙。
3. 数字钥匙协议版本：
   - 默认 `DigitalKeyVersion.VERSION_20`（DK20）或 `VERSION_15`（`GEELY_DK15`）；
   - 当前车辆的广播版本 `dkScanResult.version`、`isGeelyOne`（version>=22）、是否走 `com.geely.dk.icce`（ICCE/ICCOA 新链路）。

### 2.3 动态观察 BLE 与密钥使用

优先使用 root + Frida（或 Xposed/LSPosed）hook 关键方法，同时抓 logcat 与 HCI snoop：

- 关键类与方法：
  - `com.geely.snc.digitalkey.base.DigitalKeySdk`（`init`、`bindService`、`getDkBleService`）；
  - `com.geely.snc.digitalkey.base.dk.business.DkBusinessCenter`（`connectVehicle`、`connectVehicleBle`、`doFeatureActionData`、`doFeatureActionBytesData`、`startScan`/`stopScan`）；
  - `com.geely.snc.digitalkey.base.dk.repository.DigitalKeyRepository`（`updateDigitalKey`、`genConnectKey`、`getDk`、`getDk15`）；
  - `com.geely.snc.digitalkey.base.dk.security.DkSecurityCrypto`（`readFile`/`writeFile`、`sign`、`asymmDecryptByCert`、`cmacCompute`、`ecdh`、`symmEncrypt`/`Decrypt`、`aes128`）；
  - `com.geely.snc.digitalkey.base.dk.business.protocol.dk20.auth.DkBleAuthImpl`、`dk15.auth.DkBleAuthImpl15`；
  - `com.geely.snc.digitalkey.base.dk.business.engin.DkBleProtocolEngineImpl`（`sendCmd`、`parseCmd`、通道选择）；
  - `com.geely.snc.digitalkey.base.dk.business.protocol.utils.DkCryptoUtil`；
  - `com.geely.snc.digitalkey.base.dk.business.feature.impl.DkBleFastControlImpl`（`fastControl`）；
  - `com.geely.snc.digitalkey.base.dk.business.blematcher.DkBleMatcher20`（广播解析/匹配）；
  - `com.geely.snc.digitalkey.iccoa.*` 与 `com.geely.dk.icce.*`（如走 ICCOA/ICCE 云或系统服务）；
  - `com.geely.snc.security.api.GeelySecurityImpl` 与 `com.iwall.security.*`（白盒/证书接口）。
- 观察目标：
  - 完整 BLE GATT 流程：扫描过滤 → 连接 → 服务发现 → 写/通知/指示 → 鉴权 → 控制 → 断开；
  - 每条命令原始字节、明文/密文、CMAC、序列号、随机数、会话密钥来源；
  - 离线重放是否可行（大概率不行，必须实现鉴权与会话派生）；
  - 自动接近解锁/远离上锁触发的广播与连接时机（与现有项目的 BLE 唤醒链路区分）。

参考 UUID（来自 `DkBleConstantKt`）：

- `SERVICE_UUID = 02362AFF-CF3A-11E1-EFDE-0002A5D5C51B`（DK20）
- `SERVICE_UUID_15 = 02362AF7-CF3A-11E1-EFDE-0002A5D5C51B`（DK15）
- `WRITE_UUID = 02362A10-CF3A-11E1-EFDE-0002A5D5C51B`
- `WRITE_UUID_2 = 02362A12-CF3A-11E1-EFDE-0002A5D5C51B`
- `INDICATE_UUID = 02362A11-CF3A-11E1-EFDE-0002A5D5C51B`
- `INDICATE_UUID_2 = 02362A13-CF3A-11E1-EFDE-0002A5D5C51B`
- `DESCRIPTOR_UUID = 00002902-0000-1000-8000-00805f9b34fb`

控制动作编号（DK20 `DkControlType`，也是 `com.geely.dk.icce.ControlType` 的基础）：

- Unlock = 1，Lock = 2，CarLocator = 3，TrunkUnlock = 6，TrunkLock = 7，WindowUp = 12，WindowDown = 13，RoofOpen = 14，RoofClose = 15，Ventilation = 18 等。
- DK15 `DkControlType15` 映射到 `DkCmdType15`：Unlock=`CMD_OPEN_DOOR15(2)`、Lock=`CMD_CLOSE_DOOR15(1)`、CarLocator=7、TrunkUnlock=6、TrunkLock=5、WindowUp=3、WindowDown=4 等。
- DK20 命令号：`CMD_A2V_CONTROL = 272`，`CMD_V2A_CMD_RECEIVED = 273`，鉴权/证书命令如 `CMD_A2V_SEND_APP_CERT = 259`、`CMD_A2V_SEND_APP_FACTOR = 262`、`CMD_A2V_DK_PRE_SYNC = 265`、`CMD_A2V_SEND_DKEY = 267`、`CMD_V2A_DK_VERIFY_STATUS = 268`、`CMD_A2V_RPA_REQ = 275`、`CMD_A2V_BIND_RPA = 282` 等（完整枚举在 `DkCmdType.java`）。
- ICCOA/OPPO 系统服务侧 `IccoaFastControlImpl.transIccoaRkeBean`：Unlock 对应 `requestRkeAction(keyId, funId=1, actId=1)`，Lock 对应 `(1, 2)`；但这是系统服务路径，方案二只作为协议参考，不作为最终依赖。

### 2.4 密钥/证书数据点（需要逐一记录）

反编译已确认的位置与格式：

- `DigitalKeyRepository.getDk(userId + vin)`：从 `DigitalKeySdk` / `GeelySecurityManager.readFile` 读取 JSON（`DigitalKeyEntityGeely`）：
  - `id`（dkId）、`phoneId`（deviceId）、`status`、`phoneCoef`、`cmacKeyCert`、`digitalKey`、`cmacKeyEncryptType`。
- `cmacKeyCert` 解密（`DigitalKeyRepository.updateDigitalKey`）：
  - 若 `cmacKeyEncryptType == 1`（`GEELY_GTSP`）：`ivStr` 为代码内固定 Base64（PROD 常量），`decryptPreEncData` 后取 UTF-8 字符串作为 `iv` 十六进制；用 VIN 最后 16 字节作为 `key`，AES-128 解密 `cmacKeyCert`，得到 `DkRpaParam.cmacKeyDecrypt`。
  - 否则走 `asymmDecryptByCert(userCertUrl + certIdCache, cmacKeyCert)`；证书/私钥在 `svkd` / `GeelySecurityManager` 中，依赖设备证书与安全芯片/白盒。
- DK15（`DigitalKeyRepository15`）：`userId + vin` JSON 内 `dkid`、`digitalkey`、`communicationKey`、`identityKey`、`deviceid`。
- ICCOA 路径：`DigitalKeyIccoaSdk.updateContextInfo` 读取 `userId + vin + "iccoadk"` JSON（`IccoaDigitalkeyBean`，字段 `keyId`、`cmacKeyCert`、`cmacKeyEncryptType`），同样通过固定 IV/AES 或 `asymmDecryptByCert` 得到 CMAC key；`DigitalKeyIccoaSdk` 把它交给 OPPO 系统服务使用。
- `GeelySecurityImpl.initSecuritySdk`：
  - `sdk.registerLicense(context, license)`；
  - `new File(context.getFilesDir(), "svkd")`；
  - `sdk.initSDK(context, svkdPath, deviceId)`；
  - `GlDkCommonUtil` 相关 deviceId/white-box：`SecuritySuiteSDK` + `WhiteBoxApi`（`libkeyvault`/`libwhitebox`/`libEncryptorP?`）。
- 需要判断哪些密钥/证书是“设备绑定不可导出”，哪些是普通文件可复制；这决定换机后是否需要重新向云端申请数字钥匙。

## 3. 登录/云端下发路线（GitHub 参考调研）

用户提到 GitHub 上已有可搞定登录的路线。下一会话需要：

1. 在 GitHub 上调研已有领克/吉利登录与车控实现（重点看它们如何完成登录、获取 token、绑定车辆、调用数字钥匙/车控接口），记录仓库地址、许可证、最后更新时间、是否仍可用。
2. 对照本 APK 中已反编译的登录/网络代码进行验证：
   - `com.geely.snc.login.GLLoginServiceImpl`（登录、扫码登录、refreshToken、getAccessToken/getUserId）
   - `com.geely.rxhttp.*` / `GLSignInterceptor` / `ApiSignatureCore`（请求签名、网关、keyvault 场景）
   - `com.lynkco.user.*` / `LynkCoTabMainActivityKt`（clientId/secret/scope 等登录配置）
   - `com.geely.dk.icce.impl.ICCECloudApiCombineService`、`ICCESDKServiceImpl`、`PhoneSDKApi`、`GlDkManagerPriImpl*`（钥匙申请/下载/证书/状态）
   - `com.geely.snc.sdk.dkmanager.*`（数字钥匙管理、钥匙列表、绑定、share 等）
3. 明确目标：在**新手机**上不依赖 root 和官方 App，也能通过本项目完成账号登录/授权并拿到可用数字钥匙材料（或让用户导入/重新下发钥匙）。
4. 若 GitHub 路线涉及官方 App 的 clientSecret/签名算法/风控，评估：
   - 能否纯协议复现；
   - 是否需要用户每台手机单独扫码确认/绑定；
   - 是否触发风控/设备绑定，需在 root 机先做小流量验证，不要频繁请求生产接口。
5. 不允许把账号密码/token/密钥写进仓库或日志。

## 4. 目标架构（本项目）

建议新增模块（名称后续可调整），与现有唤醒功能并存：

```text
app/src/main/java/io/github/zcteo/lynkwake/dk/
  DigitalKeyStore.kt        # 密钥/证书/车辆信息本地安全存储（优先 EncryptedSharedPrefs/Keystore 包装，不迁移明文到日志）
  DigitalKeyProtocol.kt     # 广播解析、帧编解码、TLV/命令封装（参考 DkBleMatcher20 / DkCmdType / DkBleProtocolEngineImpl）
  DigitalKeyCrypto.kt       # AES/CMAC/ECDH/ECDSA/白盒依赖剥离后的纯 Kotlin/JVM 实现（先对照抓包验证）
  DigitalKeyBleClient.kt    # 扫描、GATT 连接、MTU、写/通知/指示、超时重试、断线重连
  DigitalKeyAuth.kt         # DK20/DK15 握手、证书校验、会话密钥派生
  DigitalKeyController.kt   # unlock/lock/接近解锁/远离上锁、状态回调、与 WakeService 协调
  DigitalKeyLogin.kt        # 账号登录/refresh token/车辆绑定/钥匙下发（来自 GitHub 路线与云 API）
```

UI 保持极简，不扩成完整车控 App：

- 数字钥匙页：现有“当前数字钥匙/检测/扫描/系统关联”基础上，增加“独立数字钥匙（实验）”状态、启用开关、手动解锁/上锁按钮（仅开发验证期，后续按用户需求收敛）；
- 车辆状态页：保留现有卡片锁态/主机蓝牙/暂停唤醒/自动锁车；
- 文档与 UI 明确区分“独立数字钥匙”和“唤醒官方 App”，避免两个链路互相干扰。

最终体验目标：

- 新手机安装本项目 → 登录领克账号（按 GitHub 路线/扫码授权）→ 下载/绑定数字钥匙 → 靠近车辆自动解锁、远离自动上锁（或先实现手动解锁/上锁）→ 不需要安装/启动领克官方 App、不需要 root、不需要 OPPO 白名单/系统数字钥匙服务。
- 现有 BLE 唤醒/卡片逻辑作为降级/兼容保留；如果独立数字钥匙未能拿到钥匙或初始化失败，回退到现有行为并给出日志。

## 5. 分阶段执行清单

### Phase 0：环境与基线（root 机）

- [ ] 确认 root、机型、Android 版本、页面大小（`ro.product.cpu.page_size`）。
- [ ] 备份官方 App 数据 + APK + 当前 `lynkwake.log`/logcat 基线；不要修改用户数据前不备份。
- [ ] 确认领克 App 已登录、车辆已绑定、数字钥匙可用；记录官方 App 版本。
- [ ] 在车边实测一次官方 App 解锁/上锁，保留 logcat + HCI/协议抓包作为基线。

### Phase 1：密钥与数据提取/理解

- [ ] 从 `/data/user/0/com.lynkco.customer` 找出 `svkd`、`files`、MMKV、`DigitalKeyEntityGeely` JSON、`iccoadk`、证书/私钥文件。
- [ ] Hook `GeelySecurityImpl.readFile` / `DkSecurityCrypto.readFile` / `SecuritySuiteSDK`，记录实际文件名与内容（脱敏后存档）。
- [ ] 确认 `cmacKeyCert` 解密路径（固定 IV/AES 或证书非对称解密）以及 `deviceId` / `deviceId15` 是否设备绑定。
- [ ] 判断换机是否必须重新申请钥匙；若可导入，梳理导出/导入格式；若必须重新申请，进入 Phase 4/5。

### Phase 2：BLE 协议与鉴权还原

- [ ] Frida hook `DkBusinessCenter`、`DkBleAuthImpl`、`DkBleProtocolEngineImpl`、`DkBleFastControlImpl`，抓完整解锁/上锁字节流。
- [ ] 用抓包验证广播解析（`DkBleMatcher20`：`15FF`、20 字节、VIN 后 2/4 字节、随机数与 RSSI 过滤）和 `genConnectKey`。
- [ ] 整理 DK20/DK15 鉴权状态机、证书交换、会话密钥、CMAC 校验、命令 ACK、错误码。
- [ ] 先写一个 PC/单测级协议脚本或 Kotlin 单元测试，用离线抓包回放验证加解密与帧格式；不要只靠真车试错。

### Phase 3：本项目内实现独立 BLE 客户端

- [ ] 增加 BLE 权限、扫描过滤（按名称 `Lynk&CoVehicle[0-9]+` + 地址历史/RPA 轮换）、GATT 客户端与超时重试。
- [ ] 实现解锁/上锁、连接保持、断开、状态回调；先在 root 机上用本项目 debug 包验证与官方 App 不冲突（测试时避免同时运行两个数字钥匙）。
- [ ] 真车验收：解锁/上锁成功率、耗时、息屏/锁屏、冷启动、断开重连、RPA 轮换；记录手机型号/系统/领克版本/BLE 日志。
- [ ] 与现有 `WakeService`/`LynkCardMonitor` 解耦，避免重复 BLE 扫描/连接冲突；独立数字钥匙失败时回退旧唤醒。

### Phase 4：登录与钥匙获取（非 Root 手机）

- [ ] 调研并验证 GitHub 登录路线；实现 `DigitalKeyLogin`（登录、token 刷新、车辆列表、绑定/钥匙下发）。
- [ ] 解决证书/密钥在非 root 手机上的安全保存（Android Keystore + 本地加密；不要依赖 root 文件读取）。
- [ ] 新手机（未 root、未装官方 App 或已停用官方 App）完整走通：登录 → 下载钥匙 → 解锁/上锁 → 接近解锁/远离上锁。
- [ ] 评估并处理官方风控/设备绑定/账号安全确认；失败时明确日志与用户提示，不静默重试轰炸。

### Phase 5：收尾与文档

- [ ] 更新 `AGENTS.md` 中项目定位/技术事实/构建验收要求，保留原有唤醒功能说明。
- [ ] 更新 `docs/BACKGROUND.md`、`docs/HANDOFF.md`、`README.md` 用户使用说明。
- [ ] 隐私清理：日志/文档不含 VIN、设备地址、token、密钥、车牌、位置。
- [ ] 确认 release 构建无 native 库或 native 库满足 16 KB 页对齐（本机页面 4096；若引入 `.so` 需按 16 KB ELF/`zipalign -P 16` 处理）。

## 6. 验收标准（最终）

1. 普通未 root 手机安装本项目，不安装/不启动领克官方 App，能完成账号登录并获取数字钥匙。
2. 车边实测：本项目独立 BLE 解锁成功、上锁成功；接近自动解锁/远离自动上锁可用（按实际实现范围）。
3. 原有 BLE 唤醒官方 App、卡片锁态、暂停唤醒、自动锁车功能不回归。
4. 日志不泄露 VIN/设备地址/密钥/token；构建通过 `:app:assembleDebug` / `:app:lintDebug`。
5. 明确记录未在实车验证的项目，不把编译通过当实车通过。

## 7. 已知风险/待确认

- 官方数字钥匙可能依赖设备证书/白盒/TEE；跨设备复制密钥可能不可用，最终可能必须走云端重新签发。
- GitHub 登录路线可能过期或需要验证码/扫码/风控；需要真机验证并遵守账号安全，避免频繁重试。
- DK20/DK15/ICCE/ICCOA 多套协议并存；先确认当前车辆/App 实际使用哪一套，避免同时实现两套。
- OPPO 系统数字钥匙白名单/系统服务仅作为 root 研究参考，不作为最终依赖（否则每台新手机都要 root）。
- 16 KB 对齐：当前 PHY110 页面大小为 4096；之前临时测试包触发“16 KB 未对齐”提示是因为包含了原始 4 KB 对齐的 native 库，测试包已卸载。最终项目如不引入 native 库则无此问题；如引入需保证 16 KB 对齐。
