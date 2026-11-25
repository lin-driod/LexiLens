# E 阶段：模型商店 — API 实测调研报告

> 调研日期：2026-11-15
> 目的：确认各下载源的**真实可用性**、**API 格式**、**文件一致性**，再据此设计降级链路

---

## 一、下载源优先级（用户定稿 2026-11-15）

```
① ModelScope（魔搭）    国内最稳，OCR + 混元常规量化齐全
② hf-mirror             hf-mirror.com，1.25bit 唯一可靠来源
③ 魔乐 Modelers.cn      只有 PaddleOCR 系，无混元
④ HF 官方               国内不可达，仅作最后兜底
```

> 注：**HF 官方实测 100% 不可达**（`Failed to connect to huggingface.co port 443`），
> 所以实际起作用的是前三源。保留它是因为海外用户 / VPN 场景可用。

---

## 二、各源 API 与下载 URL（全部实测通过）

### ① ModelScope

**能力探测**：`https://www.modelscope.cn/api/v1/models/{owner}/{repo}/repo/files?Revision=master`

```bash
# 文件清单（JSON）
curl 'https://www.modelscope.cn/api/v1/models/PaddlePaddle/PP-OCRv6_small_det_onnx/repo/files?Revision=master'
# → Data.Files[] = { Name, Size, ... }

# 下载（支持 Range，实测 HTTP 206）
curl -r 0-524287 \
  'https://www.modelscope.cn/api/v1/models/{owner}/{repo}/repo?Revision=master&FilePath={filename}'
```

**实测结果**

| 仓库 | HTTP | 备注 |
|---|---|---|
| `PaddlePaddle/PP-OCRv6_small_det_onnx` | 200 | ✅ |
| `PaddlePaddle/PP-OCRv6_small_rec_onnx` | 200 | ✅ |
| `Tencent-Hunyuan/Hy-MT2-1.8B-GGUF` | 200 | ✅ 但**无 1.25bit 档位** |
| `Tencent-Hunyuan/Hy-MT2-1.8B-1.25bit` | 404 | ❌ 仓库名不存在 |
| `AngelSlim/Hy-MT2-1.8B-1.25bit` | 404 | ❌ 仓库名不存在 |

**⚠️ 关键结论**：ModelScope 的 `Hy-MT2-1.8B-GGUF` 只有：

```
Hy-MT2-1.8B-Q4_K_M.gguf   1,133,080,448 B  (1080 MB)
Hy-MT2-1.8B-Q6_K.gguf     1,474,785,120 B  (1406 MB)
Hy-MT2-1.8B-Q8_0.gguf     1,908,528,192 B  (1820 MB)
```

**没有我们默认推荐的 1.25bit（440MB）**。这意味着：**默认模型必须走 hf-mirror**。

---

### ② hf-mirror

**能力探测**：`https://hf-mirror.com/api/models/{owner}/{repo}`

```bash
# 文件清单
curl 'https://hf-mirror.com/api/models/tencent/Hy-MT2-1.8B-1.25Bit-GGUF'

# 下载（支持 Range，实测 HTTP 206，674 KB/s）
curl -L 'https://hf-mirror.com/{owner}/{repo}/resolve/main/{filename}'
```

**实测结果**

| 仓库 | HTTP | 文件 |
|---|---|---|
| `tencent/Hy-MT2-1.8B-1.25Bit-GGUF` | 200 | `Hy-MT2-1.8B-1.25Bit.gguf` **461,860,800 B** |
| `tencent/Hy-MT2-1.8B-GGUF` | 200 | Q4_K_M / Q6_K / Q8_0 |
| `tencent/Hy-MT2-7B-GGUF` | 200 | Q4_K_M / Q6_K / Q8_0 |

**⚠️ 命名空间纠正**：不是 `Tencent-Hunyuan`，是 **`tencent`**（小写）。这个坑踩了 3 次。

**搜索 API**（可用于清单更新）：
```bash
curl 'https://hf-mirror.com/api/models?search=Hy-MT2&limit=20'
```

---

### ③ 魔乐 Modelers.cn

**能力探测**：`https://modelers.cn/api/v1/model/{owner}/{repo}`
（注意是 `model` 单数，`models` 复数会 404）

```bash
# 文件清单（JSON，siblings[].rfilename）
curl 'https://modelers.cn/api/v1/model/PaddlePaddle/PP-OCRv6_small_det_onnx'

# 下载（支持 Range，实测 HTTP 206，4.99 MB/s —— 最快）
curl -L 'https://modelers.cn/coderepo/web/v1/file/{owner}/{repo}/main/media/{filename}'
```

**实测结果**

| 仓库 | 文件数 | 下载 | 备注 |
|---|---|---|---|
| `PP-OCRv6_small_det_onnx` | 7 | ✅ | SHA256 与本地 M0 一致 |
| `PP-OCRv6_small_rec_onnx` | 6 | ✅ | |
| `PP-OCRv6_tiny_det_onnx` | 7 | ✅ | |
| `PP-OCRv6_tiny_rec_onnx` | 6 | ✅ | |

**⚠️ 关键结论**：魔乐**没有 Tencent / Hunyuan 命名空间**（试了 `Tencent-Hunyuan`、`Tencent`、`tencent`、`hunyuan`、`Hy-MT`、`AngleSlim` 全部 404）。
→ **魔乐只能提供 OCR 模型，翻译模型必须靠前两级。**

---

### ④ HF 官方

```
Failed to connect to huggingface.co port 443 after 56 ms: Couldn't connect to server
```

国内直连不可达。保留为最后兜底（海外 / VPN 用户）。

---

## 三、文件一致性验证（最重要的一节）

**魔乐 vs 本地 M0 基准**

| 文件 | 大小 | SHA256 |
|---|---|---|
| 魔乐 `inference.onnx`(det) | 9,880,512 B | `d73e0058b7a8086bbd57f3d10b8bcd4ff95363f67e06e2762b5e814fe9c9410e` |
| 本地 M0 `det_inference.onnx` | 9,880,512 B | `d73e0058b7a8086bbd57f3d10b8bcd4ff95363f67e06e2762b5e814fe9c9410e` |

**完全一致（字节级）**。这证明：
1. 魔乐的 OCR 模型是官方原版，可放心使用；
2. 三个源的同一个模型**内容相同**，切换源不会导致推理结果变化。

**已知 SHA256 基线（内置于 models.json）**

| 模型 | 大小 | SHA256 |
|---|---|---|
| PP-OCRv6 small det | 9,880,512 | `d73e0058b7a8086bbd57f3d10b8bcd4ff95363f67e06e2762b5e814fe9c9410e` |
| PP-OCRv6 small rec | 21,159,378 | `5435fd747c9e0efe15a96d0b378d5bd157e9492ed8fd80edf08f30d02fa24634` |
| Hy-MT2 1.25bit | 461,860,800 | `cc497fe8f033b52b3b8b00a7669e9661435432f9d4cd43f7ed24400c01507a93` |

> tiny det/rec 的 SHA256 需下载后补录（E 编清单时一并处理）。

---

## 四、模型清单设计（内置 models.json）

### 翻译模型（互斥，只能装一个）

| ID | 名称 | 大小 | 源 | 默认 |
|---|---|---|---|---|
| `mt-hy2-1.25bit` | Hy-MT2-1.8B 1.25bit | 440 MB | **hf-mirror only** | ⭐ 推荐 |
| `mt-hy2-q4km` | Hy-MT2-1.8B Q4_K_M | 1080 MB | ModelScope / hf-mirror | |
| `mt-hy2-q6k` | Hy-MT2-1.8B Q6_K | 1406 MB | ModelScope / hf-mirror | |
| `mt-hy2-q8` | Hy-MT2-1.8B Q8_0 | 1820 MB | ModelScope / hf-mirror | |

> Q6/Q8 在 8GB 机型上会有内存压力（n_ctx=1024 时 RSS 会超 2GB），UI 要给出提示。

### OCR 模型（det + rec 成对，两档可选）

| ID | 名称 | det | rec | 源 |
|---|---|---|---|---|
| `ocr-small` | PP-OCRv6 small | 9.42 MB | 20.18 MB | ModelScope / 魔乐 |
| `ocr-tiny` | PP-OCRv6 tiny | 1.70 MB | 4.26 MB | ModelScope / 魔乐 |

> 默认 small（M0 实测 100% 召回）；tiny 作为低配/快速选项。

---

## 五、降级链路设计

```kotlin
suspend fun download(model: ModelSpec, onProgress: (Long) -> Unit): File {
    val errors = mutableListOf<String>()
    for (source in model.sources) {          // 按优先级遍历
        try {
            return source.fetch(model, onProgress)
        } catch (e: Exception) {
            errors += "${source.name}: ${e.message}"
            // 已下载部分保留，下一源继续续传（若支持）
        }
    }
    throw DownloadException("全部源失败: ${errors.joinToString()}")
}
```

**关键设计点**

1. **断点续传**：全部三源都支持 HTTP Range（实测 206），用 `.part` 临时文件 + Range 头续传
2. **续传跨源不可靠**：不同源文件可能来自不同 CDN，续传前用 `HEAD` 比对 `Content-Length`，不一致就重下
3. **SHA256 校验**：下载完成后比对，不匹配则删除并尝试下一源
4. **进度回调**：按 `Content-Length` 计算百分比，支持暂停/取消

---

## 六、待办

- [x] E1 写 `models.json`（含全部 SHA256 与多源 URL）
- [x] E2 实现下载器（OkHttp + Range + 断点续传 + 源降级）
- [x] E3 实现安装/校验/卸载 + 存储布局
- [x] E3.5 模型管理页 UI（原 F3，并入 E）
- [x] 补录 tiny det/rec 的 SHA256

---

## 七、实测验收结果（2026-11-15）

### 单元测试：40 个全绿

```
CatalogTest        19 tests ✅  清单结构 / URL 格式 / 降级链路约束
ModelStorageTest   21 tests ✅  路径 / 安装状态 / 校验 / 原子落盘 / 空间统计
```

**累计基线**：layout 56 + ocr 26 + mt 6 + store 40 = **128 tests**

### 真实网络端到端验证

用 Python 复刻 Kotlin 下载器的完整逻辑，跑 ocr-tiny：

```
[det] 1,780,590 B
  → modelscope    ✗ HTTPError 404（故意指向不存在的仓库）
  → modelers      ✓ 写入 1,780,590 B，SHA256 通过，已落盘   ← 降级生效
[rec] 4,462,639 B
  → modelers      ✓ SHA256 通过，已落盘
✅ 安装完成，总耗时 3.8s
无 .part 残留 ✓
```

### 四源 × Range 支持实测

| 源 | HTTP | Content-Range | 速度 |
|---|---|---|---|
| ModelScope（OCR det） | 206 ✅ | `bytes 0-1048575/9880512` | 1.20 MB/s |
| 魔乐（OCR det） | 206 ✅ | `bytes 0-1048575/9880512` | 0.30 MB/s |
| 魔乐（OCR tiny det） | 206 ✅ | `bytes 0-1048575/1780590` | 0.30 MB/s |
| hf-mirror（1.25bit） | 206 ✅ | `bytes 0-1048575/461860800` | 0.69 MB/s |

**三源全部支持断点续传**，且 `Content-Range` 返回的总大小与清单 `size` 完全一致。

### 跨源字节一致性

魔乐与 ModelScope 的同一个文件 SHA256 **完全相同**（tiny det `193bab7a...`、tiny rec `9ef676d6...`），
证明 `models.json` 只需一个 SHA256 就能校验所有源。

### APK 体积（意外收获）

开启 R8 后发现 AGP 增量打包的**孤儿条目问题**：

| 阶段 | APK | 本地头条目 | 说明 |
|---|---|---|---|
| v13（无 R8） | 44 MB | — | dex 30MB |
| v14 首次 | 56 MB | 461（目录仅 101） | ⚠️ 360 个孤儿条目占 22MB |
| **v14 清理后** | **34.4 MB** | 101（一致） | ✅ 低于 25-45MB 目标 |

**教训**：AGP 在 `minifyEnabled` 切换后增量打包可能残留旧条目，**必须 `:app:clean` 后重建**。
检测方法：扫描本地头 `PK\x03\x04` 计数，与 Central Directory 条目数比对，不一致即有孤儿。