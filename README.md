# 信号锁频（SignalLock）

面向高通骁龙基带的 Android 蜂窝频段 / 频点锁定工具。通过 **KernelSU Root** 直接向基带发送 QMI 指令，把手机锁定到指定的 4G LTE / 5G NR 频段，或者锁定到指定的 EARFCN / NR-ARFCN（可带 PCI）。

v2.0.0 起全面借鉴开源项目 [BandPilot](https://github.com/budongdaimadejilao/BandPilot) 的产品思路、数据与界面：运营商自动识别、频段知识库（带宽 / 容量 / 覆盖）、峰值 / 均衡 / 覆盖三种锁定策略、组合推荐（主频段 + 备选频段 + 4G 配套频段）、设备与基带诊断、一键测速、实测数据持久化、测速后动态重排推荐、导出诊断报告，以及全新的浅色极光风格界面与底部导航。

- 目标设备：Redmi K80 Pro（骁龙 8 至尊版 SM8750 · HyperOS 2 · Android 15 · KernelSU）
- 包名：`com.signallock.app`　版本：`v2.0.0`（versionCode 5）
- 其他搭载高通基带且已 Root（KernelSU / Magisk / APatch，具备 `su`）的机型可尝试，但不保证。

> ⚠️ **风险提示**：锁定到不含当前所在区域信号的频段或频点时，手机会无服务（可能无法上网、通话甚至紧急呼叫）。请务必了解恢复方法（见下文“恢复默认”），风险自负。

---

## 功能一览

| 页面 | 能力 |
| --- | --- |
| 首页 | 浅色极光渐变背景 + 玻璃卡片。**当前服务小区**（运营商、制式、频段、频点、PCI、带宽、RSRP·RSRQ·SINR，NSA 附 LTE 锚点）；**当前推荐 hero**（推荐频段徽标、制式·带宽、★推荐 + 主/备选/4G配套角色、优先锁定频段、容量 / 覆盖 / 带宽、综合分、建议锁定 pill、选择依据与本机实测明细）；**策略芯片**（自动 / 峰值速度 / 均衡 / 覆盖优先，可切换并记忆）；**频段排行**（前 10 个频段：排名、带宽、容量分、覆盖分、实测分、综合分与进度条）；**小区明细**（ARFCN/EARFCN 换算为 MHz 频点、PCI、带宽、RSRP·RSRQ·SINR、频段角色）；**设备与诊断**（机型、Android、SoC、基带厂商、识别到的运营商、Root 状态、QMI 通道）；**上次锁定**记录；6 个行动块：频段锁定、频点锁定、一键测速、导出报告、恢复默认、运行日志；底部胶囊导航（首页 / 频段 / 频点 / 日志） |
| 频段锁定 | 3 列芯片网格（`bg_band_chip`），按基带硬件能力动态列出 LTE / NR 频段；全选 / 清空 / 当前值 / **按推荐方案勾选** / 恢复默认；显示策略与推荐说明；**所有锁定仅本次生效，重启手机后自动恢复默认** |
| 频点锁定 | 4G LTE：EARFCN + 一个或多个 PCI；5G NR：PCI + ARFCN + 频段号 + SCS，或仅锁 ARFCN；打开页面自动用当前服务小区预填；LTE 返回 `0x5A` 时自动开关飞行模式重试；成功后记录“上次锁定” |
| 运行日志 | 每次 QMI 调用与返回、复制 / 清空；新增 **打开系统 RadioInfo** 入口（`com.android.settings.RadioInfo` / `com.android.phone.settings.RadioInfo`），便于核对基带侧状态 |

### 借鉴 BandPilot 的核心能力

- **运营商识别（CarrierResolver）**：手动选择（31 家运营商，可点击首页运营商切换）> SIM PLMN > 网络 PLMN > 运营商名称 / SPN 匹配 > 中国大陆四大运营商名称兜底；含虚拟运营商品牌表。
- **频段知识库（carrier_bands.json，schema 3）**：来自 BandPilot 的 `assets/carrier_bands.json`，内置 31 个 LTE 频段、27 个 NR 频段（双工、下行/频率范围、EARFCN/NR-ARFCN 范围、最大带宽），31 家运营商的推荐排名 `rank[]`（含带宽、综合分、覆盖分、角色、说明）与 `hint{fastest,balanced,coverage}`，以及 `generic` 通用排名。
- **策略引擎（BandAdvisor）**：
  - 先验分：NR 峰值速度按带宽 0.93 / 覆盖 0.07，均衡 0.55 / 0.45，覆盖优先 0.20 / 0.80，毫米波扣 32 分；LTE 相应为 0.70 / 0.30、0.45 / 0.55、0.15 / 0.85。
  - 运营商 hint 命中 +8；本机实测加权 `先验 × 0.42 + 实测 × 0.58`（有测速 Mbps 用测速分，否则用本机该频段最强小区评分）；当前驻留频段 +2.5。
  - 组合推荐 `plan()`：NR 主频段 + 备选非毫米波且覆盖 ≥45（覆盖策略 ≥70）或峰值策略回退；LTE 前二；输出理由、优先锁定、角色与完整频段建议。
  - 自动策略 `autoStrategy()`：按当前驻留 NR/LTE 的 RSRP 与运营商 hint 自动选峰值 / 均衡 / 覆盖。
- **频点换算（Arfcn）**：NR 三频段公式（0–3000 MHz、3000–24250 MHz、24250–100000 MHz）与 LTE 下行公式；`lteBandOf` / `nrBandOf` 反查频段；小区与频点行显示 MHz。
- **设备诊断（DeviceInfo）**：读取 `Build.SOC_MODEL / HARDWARE / BOARD` 并映射 SoC（含 SM8750 → 骁龙 8 Elite），给出基带厂商与 QMI 通道说明。
- **测速（SpeedTest）**：Cloudflare / Cachefly / OVH 节点回退，延迟采样 + 10 秒 / 40 MB 下载测速，结果按 `RAT:band` 持久化（`measured`），并参与下一次推荐加权。
- **导出报告（ReportExporter）**：导出设备、运营商、推荐方案、频段排行、当前小区、基带 JSON 与运行日志到 `下载/SignalLock/SignalLock-report-<时间>.txt`（MediaStore，无需存储权限）。
- **上次锁定（lastLock）**：首页显示最近一次锁定 / 解除 / 恢复默认的时间与内容。

双 SIM：频段锁定页可切换 SIM 1 / SIM 2（通过 `NAS_BIND_SUBSCRIPTION` 绑定）。

---

## 环境要求

- Redmi K80 Pro（或其它高通骁龙机型），Android 10+（`minSdk 29`）
- 已安装 **KernelSU** 并授权本应用超级用户权限
- 安装 APK 时允许“安装未知来源应用”
- 可选权限：电话状态、精确位置（用于读取服务小区 / 邻区、推荐、预填频点）；网络（仅一键测速与导出用，不授权不影响锁频）

## 安装与首次使用

1. 安装 `dist/SignalLock-v2.0.0.apk`（本包使用自签证书签名，后续版本用同一 keystore 签名可覆盖升级）。
2. 打开 **信号锁频**，KernelSU 弹出超级用户请求时选择 **允许（永久）**。
3. 按提示授予“电话状态”和“位置”权限；若未弹出授权，可在系统设置 → 应用 → 信号锁频 → 权限中手动开启。
4. 首页顶部应显示设备与基带状态：推荐 hero 出现推荐频段，设备与诊断卡的 Root / 通道为正常颜色，即表示 QMI 通信正常。
5. 若显示“无法读取基带状态”，先到 **日志** 页查看具体错误码。

## 使用说明（简要）

- **选策略**：首页策略芯片选「自动 / 峰值速度 / 均衡 / 覆盖优先」，选择会被记住；自动模式按当前驻留信号的 RSRP 与运营商 hint 推断。
- **切运营商**：点首页「运营商」一行，弹窗选择“自动识别”或 31 家运营商中的任意一家。
- **看推荐**：首页推荐 hero 给出当前应优先锁定的频段与组合（主频段、备选、4G 配套），下方排行与小区明细列出各频段带宽 / 容量 / 覆盖 / 实测 / 测速 / 综合分、各小区 ARFCN↔MHz / PCI / 带宽 / 信号。点 hero 上的「按推荐去锁定」或行动块「频段锁定」→ 频段锁定页有「按推荐方案勾选」。
- **锁频段**：首页 →「频段锁定」；勾选想保留的频段 →「应用频段锁定」→ 确认。未勾选频段会被基带屏蔽。例如只保留 n41 / n78 / n79 即为锁定 5G 常用频段。频段锁定与频点锁定都**仅本次生效，不写入基带持久配置，重启手机后全部恢复默认**。
- **锁频点**：首页 →「频点锁定」；页面按当前服务小区预填 EARFCN / ARFCN / PCI / 频段号；「锁定」/「解除」。
- **一键测速**：首页行动块「一键测速」，在已锁定的频段上测延迟与下载速率，结果写入实测数据并立即刷新推荐（需网络可用）。
- **导出报告**：首页行动块「导出报告」，文本报告保存到 `下载/SignalLock/`。
- **恢复默认**：首页行动块「恢复默认」，恢复基带硬件支持的全部频段并恢复 SA + NSA 模式，同时清掉旧版本可能写入的持久限制；频点锁定可在频点锁定页「解除」或在首页「频点锁定」内解除。

推荐与排行规则（透明可查）：BandAdvisor 先验分来自频段带宽 / 频率（或运营商 rank 表），与实测加权；本机实测分取测速 Mbps 或该频段最强小区评分（RSRP 55% + SINR 30% + RSRQ 15%）。评估明细在 hero 的“依据 / 本机实测”中展示。更详细步骤见 [docs/USAGE.md](docs/USAGE.md)。

### 恢复与自救

- 频段锁错导致无服务：**重启手机**即可恢复默认；或点「恢复默认」立即恢复；或回频段页调回可用频段。
- 频点锁错导致无服务：重启手机自动解除，或在频点锁定页点对应的「解除 LTE / NR 锁定」。
- 若曾安装 v1.0.0 / v1.0.1 并开启过“重启后保留”，基带可能残留持久频段限制——升级后点一次「恢复默认」即可清除。
- 若应用内无法恢复：KernelSU 终端 `su -c '/data/local/tmp/signallock/signallock reset --persist 1'` 后重启。

## 构建

工具链：JDK 17、Android SDK（platform 35、build-tools 35.0.0）、NDK 26.1.10909125、Gradle 8.8、AGP 8.6.1、Kotlin 1.9.24。

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android-sdk
export GRADLE=/path/to/gradle-8.8/bin/gradle

scripts/build-native.sh     # NDK 交叉编译 arm64 原生组件 libsignallock.so
scripts/build.sh            # 构建签名 Release APK 并复制到 dist/SignalLock-v<version>.apk
```

- 签名：alias `signallock`，密钥库 `keystore/signallock.jks`，默认密码 `signallock`（可用环境变量 `SIGNALLOCK_STORE_PASS` / `SIGNALLOCK_KEY_PASS` 覆盖）。该密钥仅用于自用侧载，**不要用于应用商店发布**。
- 原生组件产物为 `app/src/main/jniLibs/arm64-v8a/libsignallock.so`（可执行 PIE，16 KB 页对齐）。

## 目录结构

```
SignalLock/
├── app/src/main/cpp/signallock.c        原生 QMI 工具源码（QMI over QRTR，单文件无依赖）
├── app/src/main/jniLibs/arm64-v8a/      编译产物 libsignallock.so
├── app/src/main/assets/carrier_bands.json  频段知识库 + 31 家运营商排名（来自 BandPilot，schema 3）
├── app/src/main/java/com/signallock/app/
│   ├── MainActivity.kt                  首页（推荐 hero / 策略 / 排行 / 小区 / 诊断 / 行动块）
│   ├── BandLockActivity.kt              频段锁定（3 列芯片 + 推荐方案勾选）
│   ├── CellLockActivity.kt              频点 / 小区锁定
│   ├── LogActivity.kt                   运行日志 + RadioInfo 入口
│   ├── BottomNav.kt                     底部胶囊导航
│   ├── BandData.kt                      频段 / 运营商 / 策略数据模型与 JSON 加载
│   ├── Arfcn.kt                         EARFCN / NR-ARFCN ↔ 频率与频段换算
│   ├── CarrierResolver.kt               运营商自动识别 / 手动选择
│   ├── BandAdvisor.kt                   先验分 / 实测加权 / 组合推荐 / 自动策略
│   ├── DeviceInfo.kt                    SoC / 基带 / QMI 通道诊断
│   ├── SpeedTest.kt                     延迟 + 下载测速
│   ├── ReportExporter.kt                导出文本报告到 下载/SignalLock
│   ├── RootShell.kt                     su 执行封装（nativeLibraryDir → /data/local/tmp 回退）
│   ├── Modem.kt                         原生 CLI 的 JSON 封装
│   ├── TelephonyReader.kt               TelephonyManager 读取服务小区与邻区
│   ├── CellAnalyzer.kt                  信号评分与频段聚合
│   ├── Models.kt / BandInfo.kt / Prefs.kt / LogStore.kt
├── app/src/main/res/                    布局、主题、drawable（浅色极光 + 玻璃卡片）
├── docs/                                架构、使用说明、文档索引
├── scripts/                             构建 / 原生编译 / 生成密钥脚本
├── keystore/signallock.jks              自用签名密钥
├── dist/                                构建产物（不纳入 git）
├── CHANGELOG.md
└── README.md
```

## 安全性：改了什么、不会改什么

- 本应用通过高通标准 QMI **NAS / DMS** 服务读写基带“网络选择偏好”（System Selection Preference：LTE / NR 频段掩码、5G 模式）以及 LTE / NR 小区锁定设置。请求由基带校验，参数不合法会被拒绝并返回错误码。
- **不会**刷写或修改基带固件、modem 分区、bootloader、IMEI / EFS，也不涉及内核或系统分区，不存在“把基带刷坏 / 变砖”的操作路径。
- 真正的风险是“配置层面”的：锁到当地没有信号的频段或频点会无服务。本版本所有锁定仅本次生效，重启手机即恢复；旧版本残留的持久限制点一次「恢复默认」即可清除。
- 「恢复默认」先用 `DMS_GET_BAND_CAPABILITIES` 读取基带硬件支持的全部频段再写回，并恢复 SA + NSA 模式；读取失败会取消，不会盲目写入。
- 「一键测速」仅访问 Cloudflare / Cachefly / OVH 的测速文件，不上传任何信息；「导出报告」仅写本地下载目录。
- 建议首次使用：首页能正常读出基带状态 → 做一次频段锁定 → 验证 → 点「恢复默认」确认回读 → 重启确认恢复默认。

## 工作原理（概要）

1. `su -c` 以 root 启动 APK 内的原生组件 `libsignallock.so`（若应用目录执行被 SELinux 拒绝，自动复制到 `/data/local/tmp/signallock/` 再执行）。
2. 原生组件创建 `AF_QIPCRTR`（family 42）socket，经 QRTR `NEW_LOOKUP` 找到基带 QMI 服务（NAS `0x03`、DMS `0x02`），发送 QMI TLV 请求。
3. 频段锁定用 `NAS_SET_SSP (0x0033)`；频点锁定用 `NAS_LTE_LOCK_SET (0x00D8)` / `NAS_NR_LOCK_SET (0x010E)`；硬件能力来自 `DMS_GET_BAND_CAPABILITIES (0x0045)`。
4. 原生组件 stdout 输出单行 JSON，Kotlin 侧解析后更新界面。

详细帧格式、消息号与 TLV 定义见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md)。

## 已知限制

- 本项目在无真机连接的环境中开发：宿主机自检、NDK 交叉编译、签名与 APK 结构校验均已通过，但 **尚未在 Redmi K80 Pro 真机上实际执行 QMI 读写**，v2.0.0 新增界面交互（运营商弹窗、策略芯片、测速、导出、底部导航）也待真机验证。
- 测速节点（Cloudflare / Cachefly / OVH）在部分网络下可能不可达或不稳定，失败会提示原因，不影响锁频。
- 依赖机型固件暴露 QMI over QRTR 服务；HyperOS / 基带固件升级后行为可能变化。
- 5G NR 频点锁定界面只支持单 PCI + ARFCN 或仅 ARFCN；原生 CLI 已支持多 PCI（`type=3`），界面未暴露。
- 所有锁定（频段 / LTE / NR 频点）均仅本次生效：固定 Change Duration = 0；重启手机后基带恢复默认。原生 CLI 仍保留 `--persist` 供调试，应用界面不会使用。
- 邻区列表取决于系统 `allCellInfo` 上报，部分机型可能只返回服务小区。
- 5G 实时信道带宽系统 API 不提供：界面中的“带宽”在小区明细中为频段常见配置参考值（已标注），在推荐/排行中为知识库 `max_bw`（运营商推荐带为其 rank 带宽），实际以运营商网络为准。
- 推荐是基于当前实测与运营商先验的启发式评分，不保证移动过程中始终最优。
- 仅打包 `arm64-v8a`。

## 参考与致谢

- 频段 / 运营商数据资产 `assets/carrier_bands.json` 与产品设计思路来自 [BandPilot](https://github.com/budongdaimadejilao/BandPilot)（commit `cac8761`，仓库未附 LICENSE 文件）。界面、算法与服务层为本项目参照其公开思路用 Kotlin 独立实现，未复制其代码。
- 协议调研参考开源项目 [bunnylock](https://github.com/btsearch/bunnylock)（GPLv3，commit `016d3404`），仅用于查证 QMI over QRTR 帧格式、消息号与 TLV 约定，原生组件为独立编写的 C 实现。
- QMI 消息定义来自高通 `network_access_service_v01` / `device_management_service_v01` IDL。

## 免责声明

本项目仅供个人学习与调试使用。锁定频段 / 频点可能违反运营商或当地无线电管理规定，也可能导致无法通话与紧急呼叫。使用前请确认你了解相关风险并自行承担责任。