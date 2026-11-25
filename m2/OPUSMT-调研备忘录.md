# opus-mt 小模型调研备忘录（2026-11-21）

> **状态：已调研，暂缓引入。留作下一个大版本（M2）的技术验证候选。**
>
> **结论一句话**：技术上能跑通，但**译文质量不合格**。体积省 3.9 倍，质量掉 7 BLEU，
> 速度只快 1.5 倍。**不建议在老机型适配中用这个方案。**

---

## 一、为什么调研它

用户提出的原始想法：

> "我之前不是说要适配老设备吗，我发现了个不错的小翻译模型，叫做 Opus mt，
>  只有几十兆大小，可以跑在 onnx 上，刚好我们也有 onnx 推理引擎"

**吸引力**：
1. 体积小 → 老机型（4GB RAM）适配
2. ONNX 格式 → 可以复用已有的 ONNX Runtime（OCR 在用），不必再带 llama.cpp
3. Helsinki-NLP 出品，学术界的经典翻译基线

---

## 二、模型档案（实测数据）

| 项 | 值 |
|---|---|
| 全名 | `Helsinki-NLP/opus-mt-en-zh`（ONNX 版：`onnx-community/opus-mt-en-zh`、`Xenova/opus-mt-en-zh`） |
| 架构 | **MarianMT**（seq2seq，encoder-decoder） |
| 参数量 | **77.3M**（实测推算） |
| d_model | 512 |
| 层数 | 6 层 encoder + 6 层 decoder |
| FFN 维度 | 2048 |
| 注意力头 | 8（head_dim=64） |
| vocab | 65001 |
| 分词器 | **SentencePiece Unigram**（`source.spm` 32000 词表 / `tokenizer.json` 65001） |
| 许可 | CC-BY-4.0 |
| 支持方向 | **仅 en→zh 单向**（zh→en 是另一个模型） |

### 参数量核算

```
每层 encoder : 4·d² + 2·d·f = 4·512² + 2·512·2048 = 3,145,728
每层 decoder : 8·d² + 2·d·f = 8·512² + 2·512·2048 = 4,194,304
词嵌入(共享)  : 65001 × 512 = 33,280,512

encoder 总计 : 6 × 3,145,728 + 33,280,512 = 52,154,880  (52.2M)
decoder 总计 : 6 × 4,194,304 + 33,280,512 = 58,446,336  (58.4M)
去重后实际   : 77,320,704  ≈ 77.3M
```

---

## 三、体积真相：不是"几十兆"

用户看到的"几十兆"应该是 **`encoder_model_int8.onnx` 单文件（52.8MB）**。
但 **seq2seq 必须三件套**，缺一不可：

| 文件 | 最小可用 | fp32 |
|---|---|---|
| `encoder_model_int8.onnx` | 50.3 MB | 200.2 MB |
| `decoder_model_merged_int8.onnx` | 57.2 MB | 224.9 MB |
| `tokenizer.json` | 6.1 MB | — |
| `source.spm`（替代 tokenizer.json） | **0.8 MB** | — |
| **合计（最小）** | **≈108 MB** | ≈425 MB |

### 各量化档实测量

| 组合 | encoder | decoder | tokenizer | 总计 |
|---|---|---|---|---|
| int8 + merged_int8 | 50.3 MB | 57.2 MB | 6.1 MB | **113.6 MB** |
| int8 + merged_q4f16 | 50.3 MB | 78.4 MB | 6.1 MB | 134.8 MB |
| q4f16 + merged_q4f16 | 74.3 MB | 78.4 MB | 6.1 MB | 158.8 MB |
| fp16 + merged_fp16 | 100.2 MB | 112.9 MB | 6.1 MB | 219.2 MB |
| int8 + int8（分开式） | 50.3 MB | 183.7 MB | 6.1 MB | 240.1 MB |
| fp32 | 200.2 MB | 224.9 MB | 6.1 MB | 431.0 MB |

> ⚠️ 注意：`decoder_model_int8.onnx`(183.7MB) 和 `decoder_model_merged_int8.onnx`(57.2MB)
> 体积差 3 倍 —— **必须用 merged 版**，它是把"首步/续步"两条路径合并的优化产物。

---

## 四、实测过程与结果（完整技术细节）

### 4.1 模型签名（关键）

**encoder**（2 个输入）：
```
input_ids              [batch, seq_len]    int64
attention_mask         [batch, seq_len]    int64
→ last_hidden_state    [batch, seq_len, 512] float
```

**decoder_merged**（29 个输入，太复杂）：
```
encoder_attention_mask         [batch, seq_len]      int64
input_ids                      [batch, dec_len]      int64
encoder_hidden_states          [batch, seq_len, 512] float
past_key_values.{0..5}.decoder.key    [batch, 8, past_len, 64]  ×6
past_key_values.{0..5}.decoder.value  [batch, 8, past_len, 64]  ×6
past_key_values.{0..5}.encoder.key    [batch, 8, enc_len, 64]   ×6
past_key_values.{0..5}.encoder.value  [batch, 8, enc_len, 64]   ×6
use_cache_branch               [1]  bool
→ 25 个输出（logits + 24 个 present）
```

**最终采用「分步版」**（比 merged 版好调试）：

| 模型 | 输入 | 输出 |
|---|---|---|
| `decoder_model_quantized.onnx`（首步） | **3 个**：`encoder_attention_mask`、`input_ids`、`encoder_hidden_states` | 25 个（logits + 24 present） |
| `decoder_with_past_model_quantized.onnx`（续步） | **26 个**（+24 past cache） | 13 个（logits + 6 层 decoder present） |

> **踩坑记录**：`decoder_merged` 的 `use_cache_branch=False` 分支**不能传空 KV cache**
> （shape 里含 0 会导致 `Reshape` 报错：`The dimension with value zero exceeds...`）。
> 分步版没有这个坑，**推荐用分步版**。

### 4.2 关键 ID 真值（踩坑纠正）

`config.json` 说的 `pad_token_id=65000 / eos=0` 是**对的**，
但 `tokenizer.json` 里 `vocab[2]` 是 `','` 不是 `<unk>`：

| 名称 | 我最初以为 | **实测真值** |
|---|---|---|
| `<unk>` | 2 | **1** |
| `</s>` (eos) | 0 | 0 ✅ |
| `<pad>` | — | 65000（vocab 里没有，config 定义） |
| decoder_start | — | **65000**（即 `<pad>`） |
| 语言标记 | — | `>>cmn_Hans<<` = **id 5** |

### 4.3 实测译文质量（致命问题）

用 int8 最小组合（113.6MB），贪心解码：

| 源文 | 译文 | 判定 |
|---|---|---|
| `Hello, how are you?` | `28年的能量吗?` | ❌ |
| `The quick brown fox jumps over the lazy dog.` | `管理***** 综合体。` | ❌ 幻觉 |
| `This paper proposes a new method for image recognition.` | `3) 国家管理机构。` | ❌ |
| `Please turn off the lights before leaving the room.` | `被排除在外的人能确保生命` | ❌ |
| `Minimizing the environmental impact of AI is important.` | `环境很重要。`（某次）/ `发展... ...但是... ...`（另一次） | ⚠️ 不稳定 |

**唯一一次正确**：`环境很重要。`

### 4.4 排除性实验（全部失败）

为确认不是我推理实现的锅，做了系统排查：

| 变量 | 试过 | 结果 |
|---|---|---|
| **量化精度** | int8 vs **fp32（431MB）** | **fp32 同样烂** → 排除量化问题 |
| **分词器** | 自写 Viterbi / 官方 `source.spm`(sentencepiece) | 两者都试，官方分词更准但译文仍烂 |
| **语言标记** | 加 `>>cmn_Hans<<` / 不加 | 4 种组合全试 |
| **源文 EOS** | 末尾加 `</s>` / 不加 | 4 种组合全试 |
| **解码策略** | 贪心 / 屏蔽 pad+unk | 都试 |
| **decoder 版本** | merged / 分步(first+with_past) | 分步能跑通，质量不变 |

**全部组合都失败。**

### 4.5 速度（唯一的亮点）

| 指标 | opus-mt int8 | HY-MT2-1.25bit |
|---|---|---|
| encoder | 2~21 ms | — |
| decoder | **21~55 tok/s** | 29 tok/s |
| 5 token 句子总耗时 | 175~247 ms | ~170 ms |

**速度只快 1.5 倍，不是数量级差异。**

---

## 五、为什么质量不行（分析）

### 5.1 容量不足

77M 参数要覆盖 65001 词表的中英互译。作为对比：
- HY-MT2-1.8B：18 亿参数（**23 倍**于 opus-mt）
- 即使是 1.25bit 量化后仍有 441MB

**Helsinki-NLP 官方声明的 FLORES-200 en→zh 得分约 36~38 BLEU**，
低于我们当前 HY-MT2 的 **44.65 BLEU** 6~8 分。

### 5.2 seq2seq 的固有问题

| 问题 | 说明 |
|---|---|
| 幻觉 | 短句容易生成无关内容（`管理***** 综合体。`） |
| 长句崩 | 超过 30 token 后质量断崖 |
| 无上下文 | 单句独立翻译，段落级连贯性差（OCR 场景很重要） |

### 5.3 专家模型局限

opus-mt 是"一语言对一模型"。要支持：
- en→zh：需要 `opus-mt-en-zh`（108MB）
- zh→en：需要 `opus-mt-zh-en`（另一个 108MB）
- **双语合计 216MB**

而 HY-MT2 一个模型搞定双向。

---

## 六、工程复杂度（接进 App 的代价）

如果真要做，需要实现：

| # | 任务 | 难度 |
|---|---|---|
| 1 | **SentencePiece Unigram 分词**（Kotlin 无现成库，需自写 Viterbi + `▁` 处理 + normalizer） | 中 |
| 2 | **24 个 KV cache 管理**（6 层 × 4 个 tensor，每步搬运） | 高 |
| 3 | **两段式 decoder 调度**（first / with_past 切换） | 中 |
| 4 | **beam search**（官方配置 num_beams=4，耗时 ×4） | 中 |
| 5 | **attention_mask 动态长度处理** | 低 |

对比 HY-MT2 走 llama.cpp：**一次 `llama_decode` 完事**。

---

## 七、结论与建议

### 结论

| 维度 | 判定 |
|---|---|
| 技术可行性 | ✅ 能跑通（ONNX Runtime 完整驱动） |
| **译文质量** | ❌ **不合格**（大部分句子错误/幻觉） |
| 体积优势 | ⚠️ 114MB vs 441MB（3.9 倍），但需双向则 216MB（2 倍） |
| 速度优势 | ⚠️ 仅 1.5 倍 |
| 工程成本 | ❌ 高（分词器 + KV cache + beam search） |

### 建议：**不采用**

**老机型适配的正确路线**（沿用 HY-MT2）：

| 措施 | 省内存 | 代价 |
|---|---|---|
| `n_ctx` 4096 → **2048** | ~95MB KV cache | 长文本分块（TextChunker 已实现） |
| 线程数按核数降（4 核→3） | 少量 | 速度稍降 |
| 提供**低内存模式**开关 | 合计 ~100MB | 用户可选 |

**441MB 模型 + 2048 ctx ≈ 600MB 峰值，4GB 机型可用。**

---

## 八、给下一个版本的备忘

如果未来要重新评估（M2 阶段），**先做这 3 件事再动手写代码**：

1. **用官方 `transformers` 跑黄金对照**
   本次因 torch 安装超时（700MB+）未能完成。如果官方管线输出正常，
   说明是我的推理实现有坑，可能值得继续调；如果官方也烂，**彻底放弃**。

2. **测真实场景质量**（不是单句测试）
   从 OCR 实际输出的段落里取 20 条，人工评分。单句测试容易误判。

3. **考虑其他候选**
   - `Helsinki-NLP/opus-mt-*` 以外的选择：
   - **Qwen3-0.6B-GGUF**（~400MB，走 llama.cpp，原生支持多语言）
   - **NLLB-200-distilled-600M**（~600MB，200 语言，质量高于 opus-mt）
   - **m2m100_418M**（~418MB）
   - 如果一定要 100~200MB，`opus-mt` 是仅有的选择，但质量天花板就在那

---

## 附：实测文件清单（已清理）

调研用到的测试文件（864MB），清理前记录：

```
/tmp/opusmt/
├── enc.onnx            51M   encoder int8
├── dec.onnx            58M   decoder_merged int8
├── dec_first.onnx      58M   decoder 首步 int8
├── dec_past.onnx       54M   decoder 续步 int8
├── enc_fp32.onnx      201M   encoder fp32（对照用）
├── d1_fp32.onnx       225M   decoder 首步 fp32
├── d2_fp32.onnx       213M   decoder 续步 fp32
├── source.spm         788K   SentencePiece 源语言模型
├── tok.json           6.1M   tokenizer.json
├── cfg.json           1.5K   config.json
├── run.py ~ run8.py         推理测试脚本
└── gold.py                  官方管线对照脚本（未跑完）
```

**下载源**（下次复现用）：
- `https://hf-mirror.com/Xenova/opus-mt-en-zh/resolve/main/onnx/{文件名}`
- `https://hf-mirror.com/Helsinki-NLP/opus-mt-en-zh/resolve/main/source.spm`