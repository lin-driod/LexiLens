# 更新日志 / Changelog

本文件记录**对外可见**的版本变更摘要。
更详细的技术决策见 [`m0/DECISIONS.md`](./m0/DECISIONS.md)，
逐版本清单见 [`m0/ITERATIONS.md`](./m0/ITERATIONS.md)。

格式参考 [Keep a Changelog](https://keepachangelog.com/zh-CN/1.1.0/)，版本号遵循[语义化版本](https://semver.org/lang/zh-CN/)。

---

## [1.8.0] - 2026-11-28

**首个开源版本。**

### 新增

- **Native 真实性能数据**：新增 `nativeLastPerf()` JNI 接口，App 现在显示的是
  `llama_tokenize` 的真实 token 数与真实的 prefill / decode 耗时，不再是字符数估算。
  此前估算误差达 **2.35 倍**（1466 字符的 prompt 实际 265 token，估算给 624），
  造成「中译英 prefill 慢一半」的显示假象。
- **16KB 内存页全链路兼容**：全部 6 个 `.so` 的 ELF 段对齐（`0x4000`）与
  APK 内存储对齐（`% 16384 == 0`）双达标。Android 15+ 的 16KB 页设备
  可走 mmap 快路径。
- **性能日志区分「实测 / 估算」**：界面明确标注数据来源，不再把估算伪装成实测。
- **构建护栏**：`tools/build_native.sh` 增加三项自动校验
  （JNI 导出数、16KB 段对齐、sdot 指令数），任何一项不过直接构建失败。
- **工具脚本**：`tools/zipalign_16k.py`（16KB 两层对齐体检）、
  `tools/verify_apk.py`（APK 内容验证）、`tools/lint_summary.py`（lint 汇总）。

### 修复

- **Prefill / Decode 统计显示假数据** —— 改用 native 真实值
- **`firstTokenOverheadSec` 恒等于 0** 的循环引用 bug
- **编译告警 4 → 0**：冗余 `else` ×2、废弃 API 调用、恒真 Elvis 运算符

### 改进

- `build_native.sh` 的 `--clean` 现在会同时清理两个架构目录（此前漏了 v82，
  导致编译参数不生效）
- `NDK_ROOT` 改为环境变量可配置 + 常见路径自动发现（开源后可复现）
- `.so` 中不再嵌入编译者的本机绝对路径（`-ffile-prefix-map`）

### 兼容性

- **签名密钥已更换**（v1.8.0 起）。从 v1.7.x 升级**必须卸载重装**，
  模型文件不受影响（存放于外部存储）。

---

## [1.7.5] - 2026-11-25

- 稳定基线版本，作为首个正式版
- 双轨开发规范建立（`main` = 正式版 / `dev` = 实验版）

---

## 更早的版本

v1.0 ~ v1.7.4 的变更记录未系统保留（git 仓库于 2026-11-25 才建立）。
相关决策仍可在 [`m0/DECISIONS.md`](./m0/DECISIONS.md) 中查阅（D-01 起）。
