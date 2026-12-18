# 更新日志

## v2.0.0（2026-12-18）

### 全面借鉴 BandPilot（功能、数据、界面）

- **界面重做（浅色极光 + 玻璃卡片）**：`bg_screen` 极光渐变背景、26dp 白色卡片、品牌渐变头部图标、底部胶囊导航（首页 / 频段 / 频点 / 日志，`BottomNav.kt`）、行动块、推荐 hero、频段排行卡片、小区卡片；频段选择由复选框改为 3 列芯片网格（`bg_band_chip`）；启动图标改用 `brand_*` 渐变。
- **运营商识别（`CarrierResolver.kt`）**：手动选择（首页点运营商弹窗，自动识别 + 31 家）> SIM PLMN > 网络 PLMN > 名称 / SPN 匹配 > 中国大陆四大运营商名称兜底；含虚拟运营商品牌表，修正中国广电 id 为 `cbng`。
- **频段知识库（`BandData.kt` + `assets/carrier_bands.json`）**：从 BandPilot 引入 schema 3 数据表——31 个 LTE 频段、27 个 NR 频段（双工、频率范围、ARFCN 范围、最大带宽）、31 家运营商的 `rank[]`（带宽 / 综合分 / 覆盖分 / 角色 / 说明）与 `hint{fastest,balanced,coverage}`、`generic` 通用排名、锁定策略枚举 `PEAK / BALANCED / COVERAGE`。
- **组合推荐与策略引擎（`BandAdvisor.kt`）**：先验分（NR 峰值 0.93/0.07、均衡 0.55/0.45、覆盖 0.20/0.80，毫米波扣 32；LTE 0.70/0.30、0.45/0.55、0.15/0.85）+ 运营商 hint 命中 +8 + 本机实测加权（`先验 × 0.42 + 实测 × 0.58`，实测优先用测速 Mbps，其次本机最强小区评分）+ 当前驻留 +2.5；`plan()` 输出 NR 主频段 + 备选（非毫米波且覆盖 ≥45 / 覆盖策略 ≥70 / 峰值回退）+ LTE 前二，带理由、角色、优先锁定；`autoStrategy()` 按驻留 RSRP 与 hint 自动选策略。
- **首页推荐 hero**：策略芯片（自动 / 峰值速度 / 均衡 / 覆盖优先，可切换并持久化）、推荐频段徽标、制式 · 带宽、★推荐与角色芯片、选择依据、本机实测明细、容量 / 覆盖 / 带宽、综合分、建议锁定 pill；一键「按推荐去锁定」。
- **频段排行**：显示前 10 个频段——排名、带宽、容量 / 覆盖 / 实测 / 测速、综合分、进度条、最多 3 行说明、NR/LTE/当前驻留/★推荐/角色标记。
- **小区明细增强（`Arfcn.kt`）**：NR 三段公式与 LTE 下行公式实现 ARFCN/EARFCN ↔ MHz 换算与频段反查，小区与频点行显示频率；保留服务小区 / 邻区、PCI、带宽、RSRP/RSRQ/SINR、评分。
- **设备与诊断卡（`DeviceInfo.kt`）**：机型、Android、SoC（Build 反射映射，SM8750 → 骁龙 8 Elite）、基带厂商、识别到的运营商、Root 状态、QMI 通道（`/dev/qrtr` 等文案）。
- **一键测速（`SpeedTest.kt`）**：Cloudflare / Cachefly / OVH 三节点回退，延迟采样 + 10 秒 / 40 MB 下载，显示 Mbps；结果按 `RAT:band` 写入 `Prefs.measured`，立即刷新推荐；新增 `INTERNET` 权限。
- **导出报告（`ReportExporter.kt`）**：通过 MediaStore 写 `下载/SignalLock/SignalLock-report-<时间>.txt`，含设备 / 运营商 / 推荐方案 / 排行 / 小区 / 基带 JSON / 日志。
- **上次锁定（`Prefs.lastLock`）**：频段锁定、频点锁定 / 解除、恢复默认成功后记录 `HH:mm 内容`，首页显示。
- **频段锁定页**：支持首页 / 推荐传入的多频段（逗号列表）；「按推荐方案勾选」按当前策略与 BandAdvisor 勾选（过滤硬件能力，为空回退本机实测最佳）；保留全选 / 清空 / 当前值 / 恢复默认与仅本次生效语义。
- **日志页**：新增「打开系统 RadioInfo」按钮（`com.android.settings.RadioInfo` / `com.android.phone.settings.RadioInfo`）。
- 版本号 2.0.0（versionCode 5，原生组件 VERSION 2.0.0）；新增依赖资源若干（ic_brand、ic_nav_*、ic_action_*、ic_speed、ic_export、bg_* 系列）。

### 说明

- `carrier_bands.json` 取自 BandPilot（仓库无 LICENSE 文件），本项目 Kotlin 实现为参照公开思路独立编写。
- 仍为无真机环境开发，v2.0.0 新增交互待真机验证。
- 文档同步：README、docs/USAGE.md、docs/ARCHITECTURE.md、docs/INDEX.md、notes/PROGRESS.md。

## v1.2.0（2026-12-18）

### 新增

- **首页新增「频段与小区实测 · 智能推荐」卡片**：
  - 推荐结论：给出推荐锁定的频段及原因（优先当前服务小区所在频段，其次综合评分最高），附 RSRP / SINR / RSRQ / 带宽 / 综合评分及最多 4 个备选频段。
  - 各频段实测汇总：每个检测到的 5G / 4G 频段显示强度条、RSRP（含强 / 中 / 弱分档）、RSRQ、SINR、带宽、小区数量、综合评分，被推荐频段带“★ 推荐”徽标。
  - 小区明细（服务小区 + 邻区）：制式、频段、PCI、是否服务小区、NR-ARFCN / EARFCN、带宽、RSRP / RSRQ / SINR、综合评分。
  - “按推荐去锁定频段”按钮：携带推荐结果跳到频段锁定页并分别预勾选 4G / 5G 推荐频段，顶部说明推荐依据。
- **服务小区卡片增强**：新增“带宽”行；频段一栏附带频率范围（如 `5G n78 · 3.3–3.8 GHz`）；信号一栏增加强度文字分档。
- **频段锁定页新增「✨ 按实测信号推荐」按钮**：现场读取实测小区并自动勾选当前页签制式下最值得锁定的频段，提示推荐依据；未扫描到对应制式小区时给出原因。
- **`CellAnalyzer.kt`**：信号评分（RSRP 55% + SINR 30% + RSRQ 15%，缺失项按权重归一）、频段聚合（服务小区 +8 权重）、推荐生成、带宽文案与强度映射；`TelephonyReader` 现在会收集 `allCellInfo` 中全部 4G / 5G 小区并标记 `registered`，LTE 额外读取 `CellIdentityLte.getBandwidth()` 实测信道带宽。
- 版本号 1.2.0（versionCode 4，原生组件 VERSION 1.2.0）。

### 说明

- 5G 信道带宽无公开系统 API 可读，界面显示的是频段常见配置参考值并标注“频段参考”（n41 / n77 / n78 / n79 记为 100 MHz 等），4G 为系统上报的实测带宽。
- 邻区列表取决于系统与厂商上报；部分机型可能只返回服务小区。
- 文档同步：README、docs/USAGE.md（新增“小区实测与智能推荐”章节）、docs/ARCHITECTURE.md（模块职责 + 评分与推荐算法）。

## v1.1.0（2026-12-18）

### 变更

- **取消“重启后保留”选项，所有锁定默认仅本次生效**：频段锁定（4G LTE / 5G NR）固定以 Change Duration = 0 写入基带；连同 LTE / NR 频点锁定，**重启手机后全部自动恢复默认**。
- “恢复默认频段”保持持久写入（Change Duration = 1）：用于清除旧版本（v1.0.0 / v1.0.1）曾开启“重启后保留”时残留在基带里的持久频段限制，并恢复基带硬件支持的全部频段与 SA + NSA 模式。
- 频段锁定页移除开关与相关提示；应用确认框、状态横幅、页面说明更新为“仅本次生效，重启手机后恢复默认”。
- `Modem` 封装调整：`setLteBands / setNrBands` 固定 `--persist 0`，`reset` 固定 `--persist 1`；`Prefs` 不再保存持久化开关。原生 CLI 仍保留 `--persist` 参数供调试。
- 版本号 1.1.0（versionCode 3，原生组件 VERSION 1.1.0）。

## v1.0.1（2026-12-18）

### 修复

- **恢复默认频段改为始终持久写入**（Change Duration = 1）：修复“先用‘重启后保留’锁定频段，再关闭开关点恢复默认”时，恢复结果仅本次生效、重启后旧锁定会回退的问题。现在无论开关状态如何，点“恢复默认频段”都会把基带硬件支持的全部频段持久写回，并恢复 SA + NSA 模式。
- 5G 频段应用后，若基带只接受了 SA / NSA / 合并掩码中的一部分，界面会明确提示哪一部分未生效。
- 明确“重启后保留”关闭时的语义：仅本次生效，重启后回到基带默认或上一次持久化的设置。

## v1.0.0（2026-12-18）

### 新增

- 首个版本：原生 QMI over QRTR 工具 `signallock.c`（LTE/NR 频段锁定与恢复、LTE/NR 频点锁定、状态读取、selftest）。
- Android 应用「信号锁频」：首页（服务小区 / 基带限制 / 锁定状态 / 恢复默认）、频段锁定、频点锁定、运行日志；KernelSU Root；自签 Release APK。