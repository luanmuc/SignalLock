# 架构与协议说明

## 总体架构

```
┌──────────────────────────── Android App（Kotlin） ────────────────────────────┐
│  MainActivity        首页：服务小区 / 推荐 hero / 策略 / 排行 / 小区 / 诊断     │
│  BandLockActivity    频段锁定：3 列芯片，LTE/NR 白名单（仅本次生效，重启恢复）  │
│  CellLockActivity    频点锁定：LTE(EARFCN+PCI)、NR(PCI+ARFCN 或仅 ARFCN)       │
│  LogActivity         运行日志 + 打开系统 RadioInfo                             │
│  BottomNav           底部胶囊导航（首页 / 频段 / 频点 / 日志）                  │
│  BandData/Arfcn/CarrierResolver/BandAdvisor  知识库、频率换算、识别与推荐引擎    │
│  DeviceInfo/SpeedTest/ReportExporter         设备诊断、测速、报告导出           │
│  Modem / RootShell   参数校验后的 CLI 调用、JSON 解析、错误提示               │
│  TelephonyReader     读取服务小区 / 邻区；CellAnalyzer 评分与频段聚合           │
└───────────────────────────────────┬──────────────────────────────────────────┘
                                    │ su -c <native> ...（KernelSU 授权）
┌───────────────────────────────────▼──────────────────────────────────────────┐
│  libsignallock.so（C，可执行 PIE，arm64-v8a，随 APK 打包）                     │
│    QRTR 服务发现 → QMI 请求/响应（TLV）编码解码 → 单行 JSON 输出               │
└───────────────────────────────────┬──────────────────────────────────────────┘
                                    │ AF_QIPCRTR (family 42) socket
┌───────────────────────────────────▼──────────────────────────────────────────┐
│  Qualcomm 基带 QMI 服务：NAS (0x03) / DMS (0x02)                              │
└──────────────────────────────────────────────────────────────────────────────┘
```

- **Kotlin 侧不做任何协议编码**：所有 QMI 交互集中在单文件 C 组件 `app/src/main/cpp/signallock.c`，便于独立测试与审计。
- **进程模型**：每次操作启动一个新进程执行 CLI，结果以一行 JSON 输出到 stdout，失败时退出码为 1 并带 `stage / code / error / errorName`。
- **Root 执行策略（RootShell.kt）**：优先执行 APK 安装时提取到应用 `nativeLibraryDir` 的 `libsignallock.so`（文件权限 0755）。若被 SELinux / noexec 拒绝（退出码 126/127，或 stderr 含 permission denied 等），自动把该文件复制到 `/data/local/tmp/signallock/signallock` 并 `chmod 755` 后执行。
- **权限**：`su` 由 KernelSU 弹窗授权；电话状态 / 位置权限只影响 `TelephonyReader` 的界面展示。

## QMI over QRTR

1. 创建 `socket(AF_QIPCRTR, SOCK_DGRAM, 0)`（`AF_QIPCRTR = 42`，定义在 NDK `<linux/qrtr.h>` / `<sys/socket.h>`）。
2. 通过 QRTR 控制端口（`QRTR_PORT_CTRL = 0xfffffffe`）发送 `QRTR_TYPE_NEW_LOOKUP` 查询 QMI 服务端口（NAS `0x03`、DMS `0x02`），从 `QRTR_TYPE_NEW_SERVER` 响应取节点与端口号。
3. 对目标服务地址 `connect()` 后发送 QMI 帧（无 QMUX 头，QRTR 直接寻址），每帧格式：

| 字段 | 长度 | 说明 |
| --- | --- | --- |
| type | 1 B | `0x00` 请求 / `0x02` 响应 |
| transaction id | 2 B LE | 请求自增，响应需匹配 |
| message id | 2 B LE | 见下表 |
| body length | 2 B LE | TLV 区域长度 |
| TLVs | 变长 | 每项 `id(1B) + len(2B LE) + value(len B)` |

4. 响应中的 TLV `0x02` 为结果码（u16 result + u16 error）；非 0 时映射为可读错误名。
5. 多字节整数均为小端序（LE）。

## 使用到的消息

### DMS（服务 0x02）

| 消息 | ID | 用途 |
| --- | --- | --- |
| `DMS_GET_BAND_CAPABILITIES` | `0x0045` | 读取基带硬件支持的频段：TLV `0x01` legacy 8 字节掩码、`0x10` LTE 8 字节掩码、`0x12` LTE 扩展（u16 count + u16[]）、`0x13` NR（u16 count + u16[]） |

### NAS（服务 0x03）

| 消息 | ID | 用途 |
| --- | --- | --- |
| `NAS_BIND_SUBSCRIPTION` | `0x0045` | 绑定 SIM：TLV `0x01` u8 = sim - 1（SIM2 需要） |
| `NAS_GET_SSP` | `0x0034` | 读取当前频段限制（System Selection Preference） |
| `NAS_SET_SSP` | `0x0033` | 写入频段限制 / 5G 模式 / 制式偏好 |
| `NAS_LTE_LOCK_SET` | `0x00D8` | 锁定或解除 LTE 小区（EARFCN + PCI 列表；count=0 解除） |
| `NAS_LTE_LOCK_GET` | `0x00D7` | 读取 LTE 小区锁定（回退路径） |
| `NAS_LTE_LOCK_GET_FULL_EARFCN` | `0x015A` | 读取 LTE 小区锁定（优先） |
| `NAS_NR_LOCK_SET` | `0x010E` | 锁定或解除 NR 小区 / 频点 |
| `NAS_NR_LOCK_GET` | `0x010F` | 读取 NR 锁定状态 |

#### SSP（频段白名单）TLV

| 字段 | SET TLV | GET TLV | 说明 |
| --- | --- | --- | --- |
| Change Duration | `0x17` | — | `1` = 永久（写入配置，重启保留），`0` = 仅本次生效（重启恢复）。应用内频段锁定固定用 `0`；“恢复默认频段”用 `1` 以清除旧版本可能残留的持久限制 |
| Mode Preference | `0x11` | `0x11` | 位掩码：GSM `0x04`、UMTS `0x08`、LTE `0x10`、NR `0x40` |
| Legacy 频段 | `0x12` | `0x12` | 8 字节掩码（bit = band-1） |
| LTE 频段 | `0x15` | `0x15` | 8 字节掩码，覆盖 B1–B64 |
| LTE 扩展频段 | `0x24` | `0x23` | 32 字节掩码，band > 64 时使用 |
| NR 频段（合并） | `0x2B` | `0x28` | 64 字节掩码，bit = band-1 |
| NR SA 频段 | `0x2F` | `0x2C` | 64 字节掩码 |
| NR NSA 频段 | `0x30` | `0x2D` | 64 字节掩码 |
| NR 模式 | `0x2E`（u32） | `0x2B`（u32） | `0` = SA + NSA，`1` = 仅 NSA（禁用 SA），`2` = 仅 SA（禁用 NSA） |

> 注意 SET 与 GET 的 TLV 号在部分字段上不同（例如 NR 模式 SET 是 `0x2E`，GET 是 `0x2B`），实现中分别定义。

#### LTE 小区锁定

- `NAS_LTE_LOCK_SET`：TLV `0x01` = cells（u8 count + 每项 `u16 pci + u32 earfcn`），TLV `0x10` = enforce `1`。解除时 count = 0。
- 读取优先 `0x015A`（full EARFCN），失败回退 `0x00D7`。
- 错误码 `0x5A`（`incompatible_state`）表示 LTE 当前处于激活状态，需在飞行模式下锁定：原生层返回 `stage="lte-lock-busy"`，界面据此自动执行 `cmd connectivity airplane-mode enable`，每 1 秒重试一次（最多 4 次），结束后再 `disable`。

#### NR 频点锁定

`NAS_NR_LOCK_SET` 首 TLV `0x01` 为 type（u32）：

| type | 含义 | 载荷 TLV |
| --- | --- | --- |
| `0` | PCI 锁定 | `0x10`：u16 pci + u32 scs 枚举 + u32 arfcn + 64 字节频段掩码 |
| `1` | ARFCN 锁定 | `0x11`：u8 count + u32 arfcn + u32 scs 枚举 |
| `2` | 解除 | 无 |
| `3` | 多 PCI | `0x12`（协议已实现，界面未暴露） |

SCS 枚举对应 `[15, 30, 60, 120, 240]` kHz → `[0, 1, 2, 3, 4]`。

## 原生 CLI 与 JSON 输出

```
signallock state      [--sim N]
signallock set-lte    --bands B3,B8        [--persist 0|1] [--sim N]
signallock set-nr     --bands N41,N78      [--scope all|sa|nsa] [--persist 0|1] [--sim N]
signallock reset                           [--persist 0|1] [--sim N]
signallock lte-lock   --earfcn E --pcis P1,P2 [--sim N]
signallock lte-unlock [--sim N]
signallock nr-lock    --type pci|arfcn --arfcn A [--pci P] [--scs 30] [--band B] [--sim N]
signallock nr-unlock  [--sim N]
signallock rat        --mode all|lte|nr|lte_nr [--persist 0|1] [--sim N]
signallock selftest | version
```

- 成功：`{"ok":true,...}`，退出码 0。
- 失败：`{"ok":false,"stage":"qrtr|qmi|lte-lock-busy|...","code":<QMI 错误码或 errno>,"error":"<中文说明>","errorName":"<符号名>"}`，退出码 1。
- `state` 返回结构：

```json
{
  "ok": true, "version": "2.0.0", "sim": 1,
  "hw": {"lte": [1, 3, 41], "nr": [41, 78, 79]},
  "ssp": {"rat": 80, "lte": [1, 3], "nr": [41, 78], "nrSa": [41, 78], "nrNsa": [41, 78], "nrMode": 0},
  "lteLock": {"active": true, "fullEarfcn": true, "cells": [{"pci": 123, "earfcn": 1650}]},
  "nrLock": {"active": false, "type": 2}
}
```

- `ssp` 中的字段仅在基带 GET 成功时出现；`lteLock` / `nrLock` 读取失败时为 `null`。
- `nrLock` 按 `type` 附带字段：`0`（PCI）含 `pci/scs/arfcn/band`；`1`（ARFCN）含 `arfcn/scs/arfcnCount/band`；`3`（多 PCI）含 `arfcn/band/pcis`；`2`（未锁定）只有 `active/type`。

## 应用层模块

| 文件 | 职责 |
| --- | --- |
| `RootShell.kt` | `su -c` 启动进程，独立线程收集 stdout/stderr，带超时（默认 30–35 s）；执行失败自动回退 `/data/local/tmp/signallock` 副本；`execRaw` 用于飞行模式切换 |
| `Modem.kt` | 各 CLI 子命令的类型化封装；从输出中提取最后一行 JSON；将 `stage/code` 转成用户可读提示（如 Root 未授权、服务不存在、超时） |
| `Models.kt` | `ModemState / SspState / LteLockState / NrLockState` 数据类与 `parseModemState`，把位掩码列表转成 `B1、B3` / `n41、n78` 文本 |
| `TelephonyReader.kt` | 按 `simSlot - 1` 匹配 `SubscriptionInfo` 创建对应 `TelephonyManager`；读取 `dataNetworkType` 与 `allCellInfo` 中全部 `CellInfoNr` / `CellInfoLte`（频段、ARFCN/EARFCN、PCI、RSRP/RSRQ/SINR、`isRegistered`；LTE 额外读取 `CellIdentityLte.getBandwidth()` 实测信道带宽，过滤系统未知值 `Integer.MAX_VALUE`）；结果按“服务小区优先、综合评分降序”排序并附带 `cells` 列表；无权限或失败时返回说明文字而非崩溃 |
| `CellAnalyzer.kt` | 信号分析与推荐：综合评分 `RSRP 55% + SINR 30% + RSRQ 15%`（各指标线性归一化到 0–1，缺失项按剩余权重归一）；按 `(制式, 频段)` 聚合得到 `BandStat`（最强小区、小区数、是否有服务小区、评分、服务小区 +8 权重）；`analyze()` 生成推荐（优先服务小区所在频段，否则取最高分频段，并给出最多 4 个备选）；`bandwidthText()` 输出 4G 实测带宽或 5G 频段参考带宽；`strengthPercent()` / `signalWord()` 生成强度展示 |
| `BandInfo.kt` | 频段号到常用频率的展示文案，以及硬件能力读取失败时的兜底频段列表 |
| `BandData.kt` | 频段 / 运营商 / 策略数据模型（`LteBand / NrBand / BandRank / Carrier / LockStrategy / BandTables`）；从 `assets/carrier_bands.json`（schema 3，来自 BandPilot）加载 31 个 LTE、27 个 NR 频段，31 家运营商的 `rank[]`、`hint` 与 `generic` 排名；提供 `findByPlmn / findByName / carrierById / bandName / genericRanks`；`LockStrategy`（PEAK / BALANCED / COVERAGE）含 `parseHint` |
| `Arfcn.kt` | NR 三段公式（0–3000 / 3000–24250 / 24250–100000 MHz）与 LTE 下行公式：ARFCN ↔ MHz、`lteBandOf / nrBandOf` 反查、`freqText` 文案；小区与频点行显示 MHz |
| `CarrierResolver.kt` | 运营商识别优先级：手动选择 > SIM PLMN > 网络 PLMN > 运营商名称 / SPN 匹配 > 中国大陆四大运营商名称兜底（`cmcc/cucc/ctcc/cbng`）；含虚商品牌表；输出 `CarrierMatch` |
| `BandAdvisor.kt` | 推荐引擎：`priorScore`（NR 峰值 0.93/0.07、均衡 0.55/0.45、覆盖 0.20/0.80，毫米波 −32；LTE 0.70/0.30、0.45/0.55、0.15/0.85；hint 命中 +8）、实测加权 `prior×0.42 + measured×0.58`（测速 Mbps 优先，否则取 `CellAnalyzer.score` 最强小区）、当前驻留 +2.5；`recommend()` 降序 `BandAdvice`；`plan()` 生成 `LockPlan`（NR 主 + 备选 + LTE 前二、reason/targetLine/advices）；`autoStrategy()` 按驻留 RSRP 与 hint 选策略；`cellBand` 取小区频段 |
| `DeviceInfo.kt` | `Build.SOC_MODEL / HARDWARE / BOARD` 反射映射 SoC（SM8750 → 骁龙 8 Elite）、基带厂商、`qmiChannel()` 通道文案 |
| `SpeedTest.kt` | Cloudflare / Cachefly / OVH 节点回退；延迟采样（`timeToFirstByte` Double）与 10 s / 40 MB 下载测 Mbps；结果由 `MainActivity` 写入 `Prefs.measured` |
| `ReportExporter.kt` | 组装设备 / 运营商 / 推荐方案 / 排行 / 小区 / 基带 JSON / 日志，经 MediaStore 写 `下载/SignalLock/SignalLock-report-<stamp>.txt` |
| `Prefs.kt` | 记忆 SIM 卡槽、策略（默认 auto）、手动运营商、测速实测 `measured`（JSON，按 `RAT:band`）、`lastLock`。不暴露持久化开关：`Modem.setLteBands / setNrBands` 固定 `--persist 0`，`Modem.reset` 固定 `--persist 1`（清旧版本可能残留的持久限制） |
| `LogStore.kt` | 内存环形日志（最多 400 条），线程安全，供日志页展示与复制 |
| `MainActivity.kt` | 权限申请；`onResume` 刷新（先读 Telephony，再读 `state`）；加载 `BandTables`、识别运营商、策略芯片（自动 / 峰值 / 均衡 / 覆盖，持久化）、运营商选择弹窗；服务小区卡片；**推荐 hero**（`BandAdvisor.plan`：频段徽标、制式·带宽、★推荐 + 角色芯片、实测 / 先验文案、优先锁定、容量 / 覆盖 / 带宽、综合分、建议锁定 pill、依据 / note / 实测明细）；**频段排行**前 10（排名、带宽、容量 / 覆盖 / 实测 / 测速、说明、综合分、进度条）；**小区明细**（`Arfcn` 显示 ARFCN→MHz）；**设备与诊断**（机型 / Android / SoC / 运营商 / Root / 通道）；上次锁定；6 个行动块（频段 / 频点 / 一键测速 / 导出报告 / 恢复默认 / 运行日志）；`runSpeedTest` 写 `measured` 并刷新推荐；`exportReport`；底部导航 |
| `BottomNav.kt` | 底部胶囊导航点击转发：`FLAG_ACTIVITY_CLEAR_TOP or SINGLE_TOP or NO_ANIMATION` 跳转四个 Activity，高亮当前项 |
| `BandLockActivity.kt` | 3 列芯片网格 `renderGrid`（`bg_band_chip`）；全选 / 清空 / 当前值 / **按推荐方案勾选**（`BandAdvisor.plan` + 策略，按当前页签勾选 LTE / NR，过滤 `hwLte/hwNr`，为空回退本机实测最佳）；支持首页推荐经 Intent 传入 `rec_tab / rec_lte / rec_nr`（逗号分隔多频段，`parseBandsExtra`）与 `rec_note`；切换 SIM 重读；应用前确认；锁定固定 persist=0 临时写入；5G 部分接受提示；成功 / 恢复默认写 `Prefs.lastLock` |
| `CellLockActivity.kt` | LTE/NR 页签切换；NR 模式切换显示 PCI/频段输入；首次打开用当前服务小区预填并粗略选择 SCS（毫米波 120 kHz，Sub-6 30 kHz）；LTE `0x5A` 自动飞行模式重试；锁定 / 解除成功写 `Prefs.lastLock` |
| `LogActivity.kt` | 查看 / 复制 / 清空日志；**打开系统 RadioInfo**（`com.android.settings.RadioInfo`，回退 `com.android.phone.settings.RadioInfo`） |

## 频段知识库资产（`assets/carrier_bands.json`）

- 来源：BandPilot（commit `cac8761`，schema 3，version `2026.12-r1`，约 41 KB）。
- `lte[31]`：`b / name / duplex / dl_low / earfcn_lo / earfcn_hi / max_bw`。
- `nr[27]`：`b / name / duplex / f_low / f_high / nrarfcn_lo / nrarfcn_hi / max_bw`（含毫米波 n257–n261）。
- `carriers[31]`：`id / name / short / country / mcc / mnc / spn / rank[{rat,band,bw,score,cov,role,note}] / hint{fastest,balanced,coverage}`；中国大陆四家 id 为 `cmcc / cucc / ctcc / cbng`。
- `generic{nr,lte}`：无运营商匹配时的通用排名（用带宽算容量分、频率算覆盖分）。
- Kotlin 侧在 `BandTables.load(context)` 中一次性解析；文件缺失时已做空表兜底，不崩溃。

## 信号评分与推荐算法（v2.0.0 整合 BandAdvisor）

1. 指标归一化（0–1，超出范围截断）：
   - RSRP：`(rsrp + 120) / 60`（-120 dBm → 0，-60 dBm → 1），权重 0.55
   - SINR：`(sinr + 10) / 40`（-10 dB → 0，30 dB → 1），权重 0.30
   - RSRQ：`(rsrq + 20) / 17`（-20 dB → 0，-3 dB → 1），权重 0.15
   - 缺失的指标不参与计算，权重按剩余项归一化；全部缺失得 0 分。
2. 综合分 = 加权和 × 100。示例：RSRP -85 dBm、SINR 18 dB、RSRQ -10 dB → 0.583×55 + 0.7×30 + 0.588×15 ≈ 62 分。
3. 按 `(NR/LTE, band)` 聚合为频段：频段分 = 该频段内最强小区的综合分；`rank = 频段分 + (有服务小区 ? 8 : 0)`。
4. 主推荐 = `rank` 最高的频段；页面同时给出各制式最优频段（`bestLte` / `bestNr`），供“按推荐去锁定频段”在 LTE / NR 两个页签分别预勾选。
5. 强度条：`(rsrp + 120) / 70 × 100%`（截断到 4%–100%）；强度文字分档：≥-80 很强 / ≥-90 强 / ≥-100 中等 / ≥-110 弱 / 其余很弱。
6. 带宽：4G 取 `CellIdentityLte.getBandwidth()`（kHz → MHz，标注“实测”）；5G 无公开实时带宽 API，使用 `BandInfo.NR_REF_BW_MHZ` 中常见配置参考值（标注“频段参考”），未收录频段显示 “—”；推荐 / 排行中的带宽取知识库 `max_bw`（运营商 rank 带取 rank 的 `bw`）。
7. 推荐层（BandAdvisor）：
   - 先验分：按策略把带宽分（容量，`max_bw / 100` 归一）与覆盖分（低频更好）加权，毫米波 −32；运营商 `rank` / `hint` 命中 +8。
   - 实测分：优先用 `Prefs.measured["RAT:band"]` 测速 Mbps 归一；没有测速则用 `CellAnalyzer` 该频段最强小区评分。
   - 综合 = `先验 × 0.42 + 实测 × 0.58`（本机无该频段实测时先验权重更高），当前驻留 +2.5；`recommend()` 输出 `BandAdvice`（含 prior / measured / total / role / note）。
   - `plan()`：NR 主频段 = 综合第一；NR 备选 = 非毫米波且覆盖 ≥45（覆盖策略 ≥70；峰值策略回退取次优）；LTE 取前二；`targetLine` 给出优先锁定频段，`reason` 说明依据。
   - `autoStrategy()`：当前驻留 NR / LTE RSRP 较弱或运营商 hint 指向覆盖时选 COVERAGE，强信号选 PEAK，否则 BALANCED。

## 构建与打包

- `scripts/build-native.sh`：`aarch64-linux-android34-clang -O2 -fPIE -pie -Wl,-z,max-page-size=16384`，生成 `libsignallock.so`（约 32 KB，16 KB 页对齐，适配 Android 15 的 16 KB page size 要求）。
- `scripts/build.sh`：编译原生 → Gradle `:app:assembleRelease` → 复制到 `dist/SignalLock-v<version>.apk`。
- APK 使用 `useLegacyPackaging = true` + `android:extractNativeLibs="true"`，确保 `libsignallock.so` 以真实文件形式存在于 `nativeLibraryDir` 并可被执行。
- 签名：APK Signature Scheme v2，RSA 4096，`CN=SignalLock`。