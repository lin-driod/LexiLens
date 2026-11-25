# M0-T4 技术验证报告：Hy-MT2-1.8B-1.25bit（STQ1_0）在 ARM64 上的可行性

> 验证日期：2026-11-15
> 验证环境：Ubuntu 24.04 (proot) @ aarch64 Android 宿主机，8 核 Cortex-A 系（asimddp/dotprod ✅）
> 结论：**✅ 可行 —— 但必须打一个 2 行的类型编号补丁（详见下文），这是决定性发现**

---

## 1. 验证目标回顾

| 问题 | 结论 |
|---|---|
| STQ1_0 内核能否编译通过（ARM NEON dotprod） | ✅ 能（PR #22836 分支） |
| 腾讯官方 1.25bit GGUF 能否加载 | ⚠️ 官方 PR 原样 → **不能**；+类型补丁 → ✅ 能 |
| 翻译质量抽查（中→英 / 英→中 / 批量 / 长文本） | ✅ 全部正确，URL/电话/数字完美保留 |
| 速度 | 生成 23.39 tok/s（4线程）；pp512 48.45 tok/s（8线程） |
| 内存峰值 RSS | **573MB**（远优于预估 2GB） |

## 2. 决定性发现：GGUF 类型编号错位（bug）

- 腾讯官方 `tencent/Hy-MT2-1.8B-1.25Bit-GGUF` 中 224 个量化张量的**落盘类型 id = 42**
- PR #22836 把 `GGML_TYPE_STQ1_0` 定义为 **43**（42 已被 `GGML_TYPE_Q2_0` 占用）
- 用字节精确核算锁定真相：
  - 按 Q2_0（18B/64权重）算 → 642,740,160 B，与文件差 **-180,879,360** ❌
  - 按 STQ1_0（42B/256权重）算 → **461,860,800 B = 文件实际大小，delta = 0** ✅
- 修复：把枚举中 STQ1_0 与 Q2_0 的编号互换（STQ1_0=42, Q2_0=43），见 `patches/stq1_0-typeid-fix.patch`

## 3. 实测数据

### 3.1 环境
- llama.cpp @ `1e411d8f5`（PR #22836 分支 tip），GGML v0.19.0
- 编译参数：`-DGGML_NATIVE=OFF -DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16`，DOTPROD=1 激活
- 模型：`Hy-MT2-1.8B-1.25Bit.gguf` 461,860,800 B（440.4 MiB），架构 hunyuan-dense，354 张量（224×STQ1_0 + 129×F32 + 1×Q6_K）

### 3.2 翻译质量抽查（--jinja，官方 prompt 模板）

| 方向 | 输入 | 输出 | 评价 |
|---|---|---|---|
| EN→ZH | Hello, where is the train station? | 你好，火车站在哪儿？ | ✅ |
| ZH→EN | 您好，请问洗手间在哪里？ | Hello, where is the restroom? | ✅ |
| ZH→EN 编号批量 | 1.欢迎光临 2.今日特价菜… 3.二楼有包间 | 1. Welcome 2. Today's special offer is braised beef noodles 3. There is a private room on the second floor | ✅ 编号保留 |
| EN→ZH 长文本 | 博物馆说明 60 词（含 URL/电话/时间） | 全部正确，URL `https://citymuseum.example.org` 与电话 `400-123-4567` 原样保留 | ✅✅ |

### 3.3 性能（CPU，-ngl 0）

| 测试 | 配置 | 结果 |
|---|---|---|
| 加载时间 | -c 512 | **928ms**（440MB，mmap） |
| 生成 | 4 线程 | **23.39 tok/s** |
| 预填充 | 4 线程 | 34.85 tok/s |
| pp512 | 8 线程 | 48.45 ± 2.38 tok/s |
| tg128 | 8 线程 | 13.84 ± 4.59 tok/s |
| **内存峰值 RSS** | llama-bench 全程 | **573MB**（VSZ ~900MB） |

### 3.4 推荐推理参数（写入 App 配置）

```
-c 512~1024        # 必须！默认 4096 会分配 ~2.1GB logits 缓冲直接 OOM（词表 131k）
-t min(4, 大核数)
-b 256 -ub 128
temp 0.7 / top_p 0.6 / top_k 20 / repeat_penalty 1.05（官方推荐；求稳可 temp 0.05）
--jinja             # 启用官方 chat template（无 system prompt）
mmap 开启
```

## 4. 踩坑记录（供 Android 集成参考）

1. **EXIT=137 (SIGKILL)**：默认 n_ctx=4096 → logits 缓冲 n_vocab×n_ctx×4 ≈ 2.1GB → 被 cgroup 杀。**必须压小 n_ctx**。这直接验证了 App 端 n_ctx=512~1024 的规划。
2. PR 原样代码加载官方模型必失败（`tensor 'blk.0.attn_k_norm.weight' has offset...`）→ 集成时必须带类型补丁。
3. bench 输出显示 "Q2_0" 是 ftype 名称未跟随枚举互换的显示问题，无功能影响（数据布局已验证为 STQ1_0）。
4. 本宿主机 asimddp(dotprod) 可用；现代 Android 旗舰/中端 SoC（Cortex-A7xx/X 系）均支持 dotprod，内核路径可用。

## 5. 对 App 方案的影响

- **模型商店默认档可以放心上架 1.25bit（440MB）**：内存峰值 573MB，8GB 机型无压力，甚至 4GB 机型也可尝试
- Q4_K_M（1.06GB）可保留为"高质量档"，供对精度敏感的用户
- 翻译模型档位建议：
  - `Hy-MT2-1.8B-1.25bit`（440MB，推荐默认）
  - `Hy-MT2-1.8B-Q4_K_M`（1.06GB，高质量）
  - `UD-Q2_K_XL`（767MB，中间档，可选）

## 6. 遗留风险（下一步验证）

| 项 | 说明 |
|---|---|
| Android NDK 交叉编译 | 本验证用的是 proot 原生 aarch64 gcc；NDK clang 工具链需单独过一遍（预计顺利，内核代码是标准 NEON intrinsics） |
| 16KB page 对齐 | 新版 Android 要求，NDK r28 默认支持，链接时确认 |
| 真机 OCR（T1） | PaddleOCR 官方 Android SDK + PP-OCRv6 small，待做 |
| 上游贡献 | 类型编号修复建议反馈到 PR #22836（待用户哥决定是否提交） |

## 7. 复现命令备忘

```bash
# 源码
git clone --filter=blob:none https://github.com/ggml-org/llama.cpp.git
cd llama.cpp
git fetch origin pull/22836/head:stq1_0 && git checkout stq1_0
# 应用补丁
git apply stq1_0-typeid-fix.patch
# 编译（本机 aarch64 模拟手机路径）
cmake -B build-android-sim -G Ninja -DCMAKE_BUILD_TYPE=Release \
  -DGGML_NATIVE=OFF -DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16 \
  -DGGML_OPENMP=OFF -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_SERVER=OFF
cmake --build build-android-sim -j4 --target llama-completion llama-bench
# 运行
./build-android-sim/bin/llama-completion -m Hy-MT2-1.8B-1.25Bit.gguf \
  --jinja -ngl 0 -t 4 -c 512 -b 256 -ub 128 -n 64 -st --no-warmup \
  -p "Translate the following text into Chinese. Note that you should only output the translated result without any additional explanation:

Hello"
```
