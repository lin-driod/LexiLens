# M0-T1 技术验证报告：PP-OCRv6 (small) 纯 ONNX Runtime 管线

> 验证日期：2026-11-15
> 结论：**✅ 完全可行，且质量超预期** —— 25/25 行召回 100%，平均 414ms/图

---

## 1. 结论速览

| 验证项 | 结果 |
|---|---|
| 纯 ONNX Runtime 跑通 PP-OCRv6（不装 PaddlePaddle） | ✅ |
| 模型加载 | **124-251ms**（det + rec 两个 session） |
| **行召回率**（5 场景 25 行） | **25/25 = 100%** |
| 平均耗时 | **414 ms/图** |
| 中文识别 | ✅ 完美（`绿园餐厅`、`营业时间`、`￥48`） |
| 中英混排 | ✅ 完美 |
| 倾斜 -4° | ✅ 正常 |
| 字符字典规模 | **18,708 字**（中英全覆盖，含标点） |

---

## 2. 模型与配置

**来源（验证了你的下载源优先级）**：ModelScope 完全可用，速度快
```
https://www.modelscope.cn/api/v1/models/PaddlePaddle/PP-OCRv6_small_det_onnx/repo?Revision=master&FilePath=inference.onnx
https://www.modelscope.cn/api/v1/models/PaddlePaddle/PP-OCRv6_small_rec_onnx/repo?Revision=master&FilePath=inference.onnx
```

| 文件 | 体积 |
|---|---|
| det `inference.onnx` | 9.88 MB |
| rec `inference.onnx` | 21.16 MB |
| rec `inference.yml`（字符字典） | 150 KB |
| **合计** | **~31 MB** |

**官方配置（从 inference.yml 读取，照抄勿改）**
```yaml
# det
PostProcess:
  name: DBPostProcess
  thresh: 0.2
  box_thresh: 0.45
  unclip_ratio: 1.4
  max_candidates: 3000
PreProcess:
  DetResizeForTest: null        # 动态尺寸
  NormalizeImage: {mean: [0.485,0.456,0.406], scale: 1./255., std: [0.229,0.224,0.225], order: hwc}
  ToCHWImage: null

# rec
PreProcess:
  RecResizeImg: {image_shape: [3, 48, 320]}
PostProcess:
  name: CTCLabelDecode
  character_dict: [ ...18708 项... ]
```

---

## 3. 关键发现（这几条决定了 App 实现）

### 3.1 ⭐ rec 模型支持**完全动态宽度 + 动态 batch**

探测结果：
```
input shape: ['DynamicDimension.0', 3, 48, 'DynamicDimension.1']
  width 320  -> OK, out (1, 40, 18710)
  width 640  -> OK, out (1, 80, 18710)
  width 960  -> OK, out (1, 120, 18710)
  width 1280 -> OK, out (1, 160, 18710)
  batch 1/4/8 -> OK
```

**这是本次验证最有价值的发现之一。** 官方 Android SDK 默认把宽度锁在 320，导致长文本被压扁：
- 错误示例：`Welcome to Green Garden Restaurant` → `Welcome to Geen Garden Restaurant`
- 错误示例：`for reservation` → `for rervation`

**修复：按 aspect ratio 动态决定宽度（上限 1280，32 的倍数）**
```python
imgW = round(48 * crop_w / crop_h)
imgW = clamp(imgW, 32, 1280)
imgW = round(imgW / 32) * 32
```
修复后 6/6 全对，且总耗时从 1018ms **降到 698ms**（batch 分组推理）。

### 3.2 五点后处理必须用 PaddleOCR 原版逻辑

`unclip`（pyclipper 外扩）返回的点数可能 > 4，OpenCV 5 的 `getPerspectiveTransform` 会直接报错：
```
Assertion failed: src.checkVector(2, CV_32F) == 4
```
必须按 PaddleOCR 的 `get_mini_boxes()` 统一为 4 点并排序（TL,TR,BR,BL），再透视裁正。

### 3.3 竖排文本需要自动旋转

```python
if crop.shape[0] >= crop.shape[1] * 1.5:
    crop = np.rot90(crop, 3)   # 竖排 -> 横排
```

---

## 4. 实测数据

### 4.1 五场景质量测试（含中文真实渲染）

| 场景 | 期望行 | 识别行 | 耗时 | det | rec |
|---|---|---|---|---|---|
| A 纯中文菜单 | 7 | **7/7** | 522 ms | 135 | 316 |
| B 中英混排招牌 | 5 | **5/5** | 397 ms | 98 | 283 |
| C 小字密集说明（24px） | 5 | **5/5** | 587 ms | 73 | 501 |
| D 倾斜拍摄菜单（-4°） | 4 | **4/4** | 259 ms | 77 | 170 |
| E 长句说明牌 | 4 | **4/4** | 305 ms | 73 | 222 |
| **合计** | **25** | **25/25 (100%)** | **均值 414 ms** | | |

**识别样本（全部正确）**
```
绿园餐厅
营业时间：早上九点至晚上十点
红烧牛肉面………38元
宫保鸡丁…………42元
麻婆豆腐………28元
WELCOME 欢迎光临
Free Wi-Fi 免费无线网络
禁止吸烟 NO SMOKING
产品名称：智能温控电热水壶型号：KT-2026A
Material: 304 stainless steel Net weight: 1.2 kg
Black Pepper Beef 黑椒牛柳 ￥48
The museum is closed on Mondays and public holidays.
```

### 4.2 性能拆解

```
1200x900 图：detPre 43ms | detInf 262ms | detPost 27ms | rec 361ms | total 698ms
1400x526 图：detPre 39ms | detInf 135ms | detPost 26ms | rec 316ms | total 522ms
```
→ **检测推理是大头**。原图要先降采样到长边 960 再送检测。

---

## 5. 端到端串联（T5）暴露的两个真问题

串联 `OCR → 布局还原 → 翻译` 后发现问题，**这比预想的价值更大**：

### 5.1 LayoutRestorer 过度合并 ❌

初版规则（按 y 间距分组）把独立条目拼成一行：
```
[2] 招牌菜推荐营业时间：早上九点至晚上十点      ← 错！应是两行
[3] 红烧牛肉面………38元宫保鸡丁…………42元麻婆豆腐………28元...  ← 错！
```

**修复方案（已实现）**：不能只看间距，要先判断「上一行是否句末」：
```python
def ends_sentence(t):
    c = t[-1]
    if c in "。！？；!?;": return True    # 句末 -> 断段
    if c in "，、,：:": return False      # 逗号 -> 未完
    if is_cjk(c): return False            # 中文行末（折行）-> 未完
    if c.isalpha(): return False          # 英文无标点 -> 未完
    return True

# 只在「上一行未完」且「间距正常」时才合并
if big_gap or ends_sentence(buf):
    out.append(buf); buf = t
else:
    merge(buf, t)
```
**必须同时满足"间距正常"和"上一行未完"才合并。**

### 5.2 语言判定阈值太松 ❌

中英混排招牌被判成 `en`，结果把英文又翻成中文（`禁止吸烟 禁止吸烟`）。

**修复**：按 CJK 字符占比判定，阈值 40%
```python
n_cjk = sum(1 for c in text if '\u4e00' <= c <= '\u9fff')
n_alpha = sum(1 for c in text if c.isascii() and c.isalpha())
return "zh" if n_cjk / (n_cjk + n_alpha) >= 0.4 else "en"
```

### 5.3 翻译性能（T5b）

| 模式 | 单句延迟 |
|---|---|
| 冷启动（每次重载模型 928ms） | **2473 ms** |
| 常驻（模型只加载一次） | 估算 ~1500 ms |
| **结论** | **必须常驻模型，不能每次重启** |

翻译质量抽样（全部正确）：
```
紧急出口 / 请保留您的收据
博物馆在周一和公众假期期间不开放。
Note: Please inform us in advance if you need an invoice.
```
+ **批量拼接不可靠**：多头 prompt 拼接会导致输出中断在第 1 段后，**只能逐块单独推理**。

---

## 6. 对 App 方案的影响

| 项 | 结论 |
|---|---|
| OCR 引擎 | ✅ 用官方 ONNX Runtime 路线，**不要官方 Android SDK 的固定 320 宽度** |
| OCR 模型体积 | 31MB（可接受，作为可选下载项） |
| 检测输入长边 | **960**（不是 1280，实测 1280 无收益且更慢） |
| 识别宽度 | **动态 32-1280**，按宽高比 |
| 识别 batch | 按宽度分组，batch ≤ 8 |
| LayoutRestorer | 必须实现，且要"句末判定 + 间距"双重条件 |
| 语言判定 | CJK 占比 ≥ 40% → zh |
| 翻译 | **模型必须常驻**，不能反复 load |
| 批量翻译 | **不可用**，逐块单独推理 |

---

## 7. 遗留项

| 项 | 说明 |
|---|---|
| 真机验证 | 上述都是 Python 模拟，Android 端需 ONNX Runtime Android SDK 复现同样的前后处理 |
| OpenCV 依赖 | 用了 cv2（findContours/minAreaRect/warpPerspective）。Android 上要么带 OpenCV AAR（~15MB），要么用 Kotlin 重写这几个算子（可省 15MB） |
| 多列排版 | 当前单列假设，双列菜单会串行。二期再加列检测 |
| PP-OCRv6 tiny | 未测，但同结构应该可用（体积 1/3） |

---

## 8. 文件清单

| 文件 | 说明 |
|---|---|
| `m0/t1/ocr_probe.py` | OCR 管线核心（det 前后处理 + rec 动态宽度 + batch） |
| `m0/t1/t1_eval.py` | 5 场景质量评估（PIL + Noto CJK 中文渲染） |
| `m0/t1/t5_e2e.py` | 端到端串联 + LayoutRestorer |
| `m0/t1/t5b_mt_mode.py` | 冷启动 vs 常驻性能对比 |
| `m0/t1/t1_summary.json` | 质量测试原始数据 |
| `m0/t1/t5_e2e.json` | 端到端原始数据 |