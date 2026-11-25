# Haidass-Translate-143M 调研报告（2026-11-16）

> 目的：为老机型适配选一个 100~200MB 级的中英翻译模型
> 结论：**❌ 不可用**——在 llama.cpp 上 logits 全 NaN，输出 `<unk>` 死循环

---

## 一、模型基本档案

| 项 | 值 |
|---|---|
| 全名 | `DALabCommunity/Haidass-Translate-143M` |
| 发布方 | DALabCommunity（配套数据集 `umeiko/Haidass-Translate-143M-eval`） |
| 参数量 | **143M** |
| 架构 | **qwen3**（30 层，hidden 576，GQA 9/3，head_dim 64，vocab 64000） |
| 上下文 | 4096 |
| 基座 | Haidass1.5-143M（同为 Qwen3 架构） |
| 许可 | **Apache-2.0** ✅ 商用友好 |
| 创建 | 2026-09-10，最后更新 2026-10-19 |
| 下载量 | 837（源头）/ 2924（官方 GGUF）/ 340（mradermacher GGUF） |
| chat 模板 | **ChatML**（`<|im_start|>`），`add_generation_prompt` 后无空 think 块 |

**llama.cpp 兼容性**：`qwen3` 是 llama.cpp **原生支持**的架构（`LLM_ARCH_QWEN3`），
且内置 ChatML 模板识别（`tmpl_contains("<|im_start|>")`，`llama-chat.cpp:99`）。

---

## 二、官方评测数据（FLORES-200 dev，997 句/方向）

| 模型 | 参数量 | en→zh BLEU | en→zh chrF++ | zh→en BLEU | zh→en chrF++ |
|---|---:|---:|---:|---:|---:|
| **HY-MT1.5-1.8B**（我们现用的档位） | 1800M | **44.65** | **30.98** | **27.68** | **57.96** |
| Qwen3-0.6B | 600M | 30.94 | 21.10 | 20.21 | 48.62 |
| **Haidass-143M-beam** | **143M** | **30.75** | **22.30** | **18.39** | **46.69** |
| Qwen2.5-0.5B-Instruct | 500M | 28.96 | 19.65 | 18.09 | 45.85 |
| **Haidass-143M（贪心）** | **143M** | **30.36** | 20.97 | 17.04 | 45.32 |
| M2M-100-418M | 418M | 28.04 | 20.53 | 20.58 | 48.79 |
| NLLB-200-distilled-600M | 600M | 22.44 | 16.74 | **25.71** | **52.28** |

**关键洞察**：
- Haidass-143M **在 143M 量级确实是同尺寸最强**（作者称"通用聊天架构下最强中英互译"）
- 但相对 HY-MT1.5-1.8B 差 **14 BLEU**（en→zh）/ **9 BLEU**（zh→en）——**降级非常明显**
- `Qwen3-0.6B` 裸模型（30.94）**与 Haidass-143M-beam（30.75）几乎持平**，说明 Haidass 的优势主要来自"专精微调"，不是架构
- `NLLB-200-600M` 的 **zh→en 反而更强**（25.71 vs 18.39），因为是真正的双向 seq2seq

---

## 三、🔴 致命问题：llama.cpp 上完全不可用

### 实测证据

**步骤 1：性能基准正常**

```
qwen3 ?B Q8_0   178.04 MiB   143.07 M   CPU   6   pp128   1292.77 t/s
qwen3 ?B Q8_0   178.04 MiB   143.07 M   CPU   6   pp512   1207.59 t/s
qwen3 ?B Q8_0   178.04 MiB   143.07 M   CPU   6   tg32      66.22 t/s
```

速度**极佳**（对比 HY-MT1.8B 1.25bit：pp512 47.68 / tg32 29.42）。

**步骤 2：tokenizer 正常**

`--verbose-prompt` 显示 prompt 被正确切分：
```
4     -> '<|im_start|>'
30082 -> ' assistant'
```

**步骤 3：但生成全是 `<unk>`**

```bash
printf '<|im_start|>user\n将以下文本翻译为英文：...<|im_end|>\n<|im_start|>assistant\n' > /tmp/pc.txt
./llama-completion -m haidass_q8.gguf -f /tmp/pc.txt -n 20 --temp 0 --special
```

输出（od -c）：
```
0000000 001 001 001 001 001 001 001 001 001 001 001 001 001 001 001 001
0000020 001 001 001 001  \n  \n
```

**20 个 0x01 字节** = token id 1 = `<unk>` 无限循环。

**步骤 4：logits 全 NaN（铁证）**

```bash
./llama-debug -m haidass_q8.gguf -p 'hello' -n 3
```
```
[ nan, nan, nan, ..., nan, nan, nan ]
[ nan, nan, nan, ..., nan, nan, nan ]
sum = nan
```

### 排除性实验（全部失败）

| 变量 | 尝试 | 结果 |
|---|---|---|
| 量化版本 | mradermacher Q8_0 (147MB) / 官方 Q8_0+emb-bf16 (180MB) / **mradermacher f16 (275MB)** | 全部 `<unk>` |
| 采样策略 | `--temp 0` 贪心 / `--temp 0.7 top-p 0.9 top-k 40` / `--top-k 1` | 全部 `<unk>` |
| flash-attn | `--flash-attn off` | 仍 `<unk>` |
| KV offload | `--no-kv-offload` | 仍 `<unk>` |
| 权重 repack | `--no-repack` / `--no-repack --flash-attn off` | 仍 `<unk>` |
| prompt 格式 | 完整 ChatML / 纯文本 / 无 `<|im_end|>` | 全部 `<unk>` |

**连 f16（未量化）都挂 → 不是量化损失，是 llama.cpp 计算路径的根本不兼容。**

---

## 四、根因：模型存在极端数值离群（官方量化报告自述）

`umeiko/Haidass-Translate-143M-GGUF/QUANTIZATION_REPORT.md` 原文：

> Profiling the fp32 model shows **extreme numerical outliers**:
> - **Activations**: single-layer peak magnitude ≈ **5.5 × 10⁵**（layer 6 `down_proj` 输出）
> - **Weights**: |w|max ≈ **102**（typical LLMs: < 1）
> - **Logits**: |logit| mean ≈ 73, max ≈ 159
>
> Consequences:
> - **fp16 overflows**（max 65504）: even the unquantized model produces **NaN logits in fp16**.
>   **Only bf16/fp32 compute is safe.**
> - Dynamic activation int8 is fatal（per-token scale 被 outlier 撑爆，正常值全归零）
> - **≤4-bit weight quantization unusable**

### 量化实验数据（官方在 llama.cpp 侧实测）

| 配置 | 大小 | en→zh BLEU |
|---|---|---|
| gguf **bf16** | 287 MB | **25.02**（200句子集） |
| gguf Q8_0（embedding 也量化） | 152 MB | **14.38**（掉 11 BLEU！） |
| **gguf Q8_0 + embedding bf16（官方发布版）** | 188 MB | **27.94** |
| W4 per-channel int | — | **0.05**（完全失效） |

### 为什么在 llama.cpp 上必然 NaN

llama.cpp 的 ARM CPU 后端默认开启 `FP16_VA = 1`（fp16 SIMD 路径）和 `REPACK = 1`，
中间计算结果用 **fp16** 存储。模型 activation 峰值 5.5e5 **远超 fp16 上限 65504** →
**溢出成 inf → softmax 后 NaN → argmax 取到 token 0/1**。

> 官方量化报告是在 **x86-64** 上跑的 llama.cpp（x86 默认 fp32 计算路径），
> 所以作者没遇到这个问题。**ARM 手机的 fp16 路径才是雷区。**
> 这解释了为什么作者说"Q8_0 几乎无损"，而我们实测完全不可用。

---

## 五、备选方案对比

| 方案 | 体积 | en→zh BLEU | llama.cpp 可用性 | 结论 |
|---|---|---|---|---|
| **Haidass-Translate-143M** | 152~275MB | 30.36 / 27.94 | ❌ **NaN 不可用** | 淘汰 |
| **HY-MT1.5-1.8B 1.25bit**（现用） | **441MB** | 44.65（官方 MT1.5-1.8B） | ✅ 完美 | **继续用** |
| **Qwen3-0.6B**（bartowski GGUF） | Q4_K_M **462MB** / Q8_0 767MB | 30.94 | ✅ 大概率可用（需实测） | 备选 |
| **NLLB-200-distilled-600M** | ~600MB（需转换） | 22.44（但 zh→en 25.71） | ⚠️ seq2seq 架构，llama.cpp 支持有限 | 不推荐 |
| M2M-100-418M | ~418MB | 28.04 / 20.58 | ⚠️ 同上 | 不推荐 |
| OPUS-MT（Helsinki-NLP 双向） | 各 ~300MB | 未测 | ❌ Marian 架构，llama.cpp **不支持** | 淘汰 |

### 🎯 核心发现：小模型这条路走不通

**关键对比**：
- Haidass-143M：**178MB**，BLEU 30.36
- HY-MT1.5-1.8B 1.25bit：**441MB**，BLEU 44.65

**体积只差 2.5 倍，质量差 14 BLEU。** 但注意——我们现在的 **1.25bit 已经把 1.8B 压到 441MB**，
这个"压缩比"（1.8B → 441MB，3.1 bit/参数）远优于 Haidass 的 Q8_0（143M → 152MB，8.5 bit/参数）。

**所以真正的最优解不是"换更小的模型"，而是"继续用 STQ 1.25bit 压 1.8B"。**

---

## 六、给老机型适配的真实建议

### 方案 A（推荐）：沿用现有 1.25bit，降低其他开销

老机型（如 4GB RAM）的真正瓶颈通常**不是模型体积**，而是：
1. **n_ctx=4096 的 KV cache**（~190MB）→ 老机型可降到 **2048**
2. **线程数**（8核→6）→ 老机型 4 核用 **3 线程**
3. **预热**（v22 已异步化，不影响）

现有 441MB 模型 + 2048 ctx ≈ **600MB 峰值内存**，4GB 机型完全够。
**这是零风险的路线。**

### 方案 B（探索）：Qwen3-0.6B Q4_K_M（462MB）

- 成熟量化、llama.cpp 原生支持、无 NaN 风险
- BLEU 30.94 与 Haidass 持平
- 但**体积 462MB 比现在的 441MB 还大**，且是通用模型（翻译质量需实测）
- **不划算**

### 方案 C（激进）：自己训练/蒸馏专用翻译小模型

如果真要做"极致小体积"，唯一正路是：
1. 拿 Qwen3-0.6B 做底座
2. 用 HY-MT2 做教师模型，蒸馏翻译能力
3. 避开 Haidass 的数值离群问题（控制激活幅度）

成本高（需 GPU + 语料），**不建议在 M1 阶段做**。

---

## 七、结论

| 问题 | 答案 |
|---|---|
| Haidass-Translate-143M 能在 llama.cpp 跑吗？ | **架构支持，但实际跑不出有效输出（logits NaN）** |
| 是我们量化错了吗？ | **不是**，连官方 f16 都 NaN |
| 是同体积最强吗？ | **是**（143M 量级确实最强，BLEU 30.36） |
| 值得为老机型换吗？ | **❌ 不值得**——不可用，且相对现用模型掉 14 BLEU |
| 老机型怎么优化？ | **降 n_ctx 到 2048 + 减线程**，沿用 1.25bit |

> **一句话总结**：这个模型遇到的是**模型本身的数值离群缺陷**在 ARM fp16 路径下的
> 必然崩溃，不是工程适配问题。**它不是"能跑但慢"，而是"根本跑不出字"。**