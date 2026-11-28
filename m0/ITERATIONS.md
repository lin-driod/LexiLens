# LexiLens 迭代清单

> **用途**：记录每个小版本「做了什么」，回答「vX.X 到底发了什么」。
> **与决策清单的分工**：决策清单（`DECISIONS.md`）回答「**为什么这么做**」；本清单回答「**做了什么**」。
>
> **纪律（不可违背）**
>
> 1. **只追加，不覆盖**：历史行永不修改。改旧记录 = 抹掉历史。
> 2. **每版三行**：做了什么 / 修了什么 / 下版入口。极简。
> 3. **版本号单一真相源**：版本号只以 `app/build.gradle.kts` 为准，本清单对齐它。
> 4. **有 commit 就写 commit**，方便回溯代码。
>
> **起始说明**
>
> 本清单 **自 v1.8.0 正式版起** 才开始记录。
> v1.0 ~ v1.8.0-exp3 的历史版本**没有补录**——因为 git 仓库是 2026-11-25 才建的，
> 之前的版本只有 APK 归档（`/sdcard/apk备份/`），无法还原精确改动，宁缺毋滥。
> 那些版本的详细决策仍在 `m0/DECISIONS.md`（D-01 ~ D-75）里可查。

---

## v1.8.0 (2026-11-28) commit d22ba79

**类型**：正式版（dev 分支已就绪，**待用户「发正式版」口令后 merge → main + tag**）

- **做了什么**：
  - Native 真实性能数据透传：新增 `nativeLastPerf()` JNI getter，App 不再用字符数估算 token，改用 `llama_tokenize` 的真实 nPrompt + 真实 prefill/decode 耗时
  - 16KB 全链路对齐：6 个 `.so` 段对齐 `0x4000` + APK 内偏移 `% 16384 == 0`（适配 Android 15+ 的 16KB 内存页）
  - 构建护栏：`build_native.sh` 增加段对齐自检（发现 4KB 段直接构建失败）+ 修 `build_one` 返回值被无视的假绿 bug
  - 新增工具：`tools/zipalign_16k.py`（两层对齐体检）、`tools/verify_apk.py`（dex 字符串验证）、`tools/lint_summary.py`（lint 汇总）
- **修了什么**：
  - Prefill/Decode 统计显示假数据（估算误差 2.35 倍，导致「中译英 prefill 慢一半」的假象）
  - 编译告警 4 → 0（冗余 `else` ×2、废弃 API、恒真 Elvis）
  - lint 保持 0 Error / 0 Fatal
- **下版入口**：v1.9.x 做 H6 兼容模式开关（设置页手动选择 base/v82 .so）；翻译质量回归待用户实测

---

## v1.8.0-exp3 (2026-11-26) commit dc4e22b

**类型**：实验版（dev）—— 已并入 v1.8.0

- **做了什么**：16KB 兼容性收尾；`build_native.sh` 段对齐自检；新增 `zipalign_16k.py` / `verify_apk.py`
- **修了什么**：纠正 D-72 两个错误结论（第二层对齐本来就完成了 / APK 没变大）
- **下版入口**：打正式版

---

## v1.8.0-exp2 (2026-11-26) commit 48d3727

**类型**：实验版（dev）—— 已并入 v1.8.0

- **做了什么**：方案 B —— `LlamaSession` 加 4 字段、prefill/decode 计时、`nativeLastPerf()` getter、`exports.map` 同步、`MtPerf.fromNative` 标志
- **修了什么**：16KB 段对齐（`-Wl,-z,max-page-size=16384`，两个 .so 全 `0x4000`）
- **下版入口**：16KB 第二层验证

---

## v1.8.0-exp1 (2026-11-26) commit 80453a6

**类型**：实验版（dev）—— 已并入 v1.8.0

- **做了什么**：`promptTokensEst` 改用 CJK 感知估算；`MtPerf` 新增 `prefillSec`；ZH→EN prompt 改中文指令（省 8 token）
- **修了什么**：`firstTokenOverheadSec` 恒等于 0 的循环引用 bug
- **下版入口**：方案 B（native 真实数据透传）
