# 文档索引

| 文档 | 内容 |
| --- | --- |
| [README.md](../README.md) | 项目概览、v2.0.0 功能与 BandPilot 借鉴点、安装与首次使用、构建方法、目录结构、已知限制 |
| [USAGE.md](USAGE.md) | 详细使用步骤（策略 / 运营商 / 推荐 hero / 排行 / 小区 / 诊断 / 测速 / 导出报告 / 频段与频点锁定 / 日志与 RadioInfo）、常见问题与恢复方法 |
| [ARCHITECTURE.md](ARCHITECTURE.md) | 总体架构、QMI over QRTR 帧格式、消息 / TLV 定义、CLI 与 JSON、应用层模块（v2.0.0 新增 BandData / Arfcn / CarrierResolver / BandAdvisor / DeviceInfo / SpeedTest / ReportExporter / BottomNav）、评分与推荐算法、打包细节 |
| [CHANGELOG.md](../CHANGELOG.md) | 版本变更记录（含 v2.0.0 全面借鉴 BandPilot） |

## 快速链接

- 最新 APK：`dist/SignalLock-v2.0.0.apk`（构建产物，不纳入 git）
- 频段 / 运营商数据：`app/src/main/assets/carrier_bands.json`（schema 3，来自 BandPilot）
- 原生源码：`app/src/main/cpp/signallock.c`
- 构建脚本：`scripts/gen-keystore.sh`、`scripts/build-native.sh`、`scripts/build.sh`