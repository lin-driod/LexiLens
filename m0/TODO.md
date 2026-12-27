# LexiLens 待办清单（TODO）

> **用途**：**唯一的待办真相源**。所有「还没做的事」都记在这里，不再散落在 DECISIONS / PLAN 各处。
> **纪律**：完成即勾选并注明版本 / commit；跨版本长期项保留在本表，不删行。
> **最后更新**：2026-12-27（Operit 二代环境重建后）

---

## 🔴 P0 · 立即处理

| # | 项 | 说明 | 状态 |
|---|---|---|---|
| 1 | **终端卡死问题排查** | proot 会话在 `git diff` / 大文件读写时整个挂死。**缓解方案已发现**：Operit 终端右上角 `+` 开新窗口 = 新 proot 进程，可绕过卡死窗口（不用重启软件）。根治方案仍是工作区迁到 `/sdcard` 真文件系统。**用户 2026-11-28 要求专治，但本轮先收尾，下次开工处理** | ⏳ **待开工（下次）** |
| 2 | **keystore 离线备份** | 已备份到 `/sdcard/keystore备份/`、`/sdcard/apk备份/keystore_紧急备份/`、`/sdcard/Download/`，4 处 MD5 全一致（`db410d7215422ba7530e124c0713714e`）。仍建议再存一份到 U 盘 / 网盘 / 邮箱 | ⏳ **待用户操作** |
| 3 | ~~首次开源发布~~ | ✅ **已完成**：https://github.com/lin-driod/LexiLens（public / Apache-2.0 / main + dev + v1.8.0 tag + Release） | ✅ 2026-11-28 |
| **3b** | **Operit 二代环境重建** | ✅ **已完成**（2026-12-27，D-79）：proot rootfs 重建导致 SDK/Gradle/凭据全部丢失。已用「curl 手动下载 SDK + 替换 arm64 aapt2 + `/etc/hosts` IPv6 映射」重建，构建/签名/16KB 对齐/装机全通过 | ✅ 2026-12-27 |
| **3c** | **git 凭据重新配置** | ⚠️ `~/.git-credentials` 随 rootfs 丢失（rootfs 重建）。推 GitHub 前需重新写入 token（`chmod 600`） | ⏳ **待办** |
| **3d** | **`/etc/hosts` IPv6 映射固化** | 当前 `dl.google.com` / `maven.google.com` 指向 IPv6 是临时手改，rootfs 再重建会丢。可写进 `setup_android_env.sh` | ⏳ 可选 |

---

## 🟡 P1 · v1.9.x 计划（稳定性 / 兼容性 / 杀 bug 阶段）

| # | 项 | 说明 | 来源 |
|---|---|---|---|
| 4 | **H6 兼容模式开关** | 设置页「性能」区块加开关「使用兼容模式（关闭 CPU 加速）」。开 = 强制加载 `liblexilens_mt_base.so`；关 = 自动。SharedPreferences 存 `pref_force_compat`。切换后需重启 App 才生效，UI 要给提示 | PLAN.md 阶段H / v1.6.1 待办 |
| 5 | **翻译质量回归实测** | v1.8.0 的 prompt 改动（exp1 中→英指令）是否影响译文质量，需用户实际测试确认 | ITERATIONS v1.8.0 下版入口 |
| 6 | **16KB 真机验证** | 当前设备是 4KB 页（vivo V2339A，**已升级 Android 17**）。段对齐 + zip 偏移已静态验证通过，但**没有真正的 16KB 设备实测** | D-73 |
| 7 | **自适应布局 / 小屏兼容** | 折叠屏、平板、小屏手机的 UI 适配 | v2.0 前兼容性范围 |

---

## 🔵 P2 · v2.0.0 后（性能 / 新功能阶段）

| # | 项 | 说明 | 来源 |
|---|---|---|---|
| 8 | **STQ GEMM 内核重写** | 给 1.25bit 三值量化补 GEMM，让 prefill 能批量矩阵乘。当前只有 GEMV。**前置：等 llama.cpp PR #22836 merge 进上游** | D-75 / PLAN.md H1 |
| 9 | **llama.cpp 版本升级** | 当前 GGML 0.19.0 / commit `1e411d8f5`。升级可拿到上游改进，但**必须等 PR #22836（STQ1_0 进主线）merge**，否则 STQ 补丁要重做 | D-75 |
| 10 | **紧盯 PR #22836 状态** | https://github.com/ggml-org/llama.cpp/pull/22836 —— 已 approved（2026-11-27），等 merge。merge 后是升级窗口 | D-75 |
| 11 | **H7 性能模式（绑核）** | 性能模式（全核 8 线程）/ 平衡模式（大核 cpu4-6 + 超大核 cpu7）。需 native 加 `affinity_mask` 参数。实测拓扑：cpu0-3 A510 2.0G / cpu4-6 A710 2.85G / cpu7 X2 3.25G | PLAN.md H7 |
| 12 | **n_ctx 减半 / prompt 精简** | 可提前做，不依赖升级。prompt 精简几小时就能完成 | D-75 待办表 |
| 13 | **Q4_K_M 路线优化** | nrows / smmla 优化。注意：用户实测 Q4_K_M 质量总体强于 1.25bit，但体积 1081MB | D-75 / D-21 |
| 14 | **云端 API 可选项** | OCR + 翻译均可配置云端服务（API 地址 / Key / 模型名 / 测试连接）。**默认关闭**，用户自行导入。⚠️ 会改变「纯本地离线」定位，README 必须同步改为「默认本地、云端可选」；Key 必须用 EncryptedSharedPreferences 或 Android Keystore，不能明文 | D-77 |
| 15 | **H3 OCR 提速** | det 预处理（rgb→scaled→detInput 三步）是主要优化点 | PLAN.md H3 |

---

## ⚪ P3 · 长期 / 技术债

| # | 项 | 说明 |
|---|---|---|
| 16 | **git diff 卡死绕行方案** | 在此 l2s 文件系统上 `git show` / `git diff` 会卡死。改用 `git cat-file` 取单文件，或 `git archive` 解出后比对。**与 P0-1 相关** |
| 17 | **DECISIONS.md 体积治理** | 已 7064 行，检索变慢。可考虑分卷 + 标题索引 |
| 18 | **m1/PLAN.md 与 TODO.md 去重** | PLAN.md 的阶段 H 待办已迁移到本表，PLAN.md 应逐步瘦身为「设计文档」，待办只留本表 |

---

## ✅ 已完成（近期，供追溯）

| 项 | 完成版本 | commit |
|---|---|---|
| lint 0 Error / 0 Fatal，10 Warning 均有意保留 | v1.8.0 | `d22ba79` |
| 9 个测试类 / 143 用例全过 | v1.8.0 | `d22ba79` |
| 编译告警 4 → 0 | v1.8.0 | `d22ba79` |
| 敏感信息清理（明文密码 / `.so` 路径 / NDK 硬编码） | v1.8.0 | `8dfa963` |
| keystore 更换（RSA 4096 / 30 年） | v1.8.0 | `8dfa963` |
| 16KB 全链路对齐（段 + zip 偏移） | v1.8.0 | `4f1b0b5` |
| 开源文档全套（README 中英 / NOTICE / CONTRIBUTING / CHANGELOG / 模板 / 截图） | v1.8.0 | `8dfa963` |
| merge dev → main + tag `v1.8.0` | v1.8.0 | `4f1b0b5` |
| git bundle 备份 | v1.8.0 | `6279abb` |
