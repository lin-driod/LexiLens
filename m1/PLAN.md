# M1 计划：核心链路闭环

> 目标：拍照 → OCR → 排版还原 → 可编辑文本框 → 翻译 → 译文
> 交付：可安装的 APK（含模型商店，模型手动导入）

---

## 一、模块拆分

```
SnapLingo/
├── :app                       Compose UI + 导航 + ViewModel
├── :core:model                领域模型（纯 Kotlin，零依赖）
├── :core:layout               LayoutRestorer + 语言判定（纯 Kotlin，可单测）
├── :core:ocr                  OCR 引擎（ONNX Runtime）
├── :core:mt                   翻译引擎（llama.cpp JNI）
├── :core:store                模型商店（清单/下载/校验/安装）
└── :core:data                 DataStore 设置（Room 暂不需要）
```

---

## 二、任务清单

### 阶段 A：工程骨架
- [ ] A1 `settings.gradle.kts` 加模块
- [ ] A2 `libs.versions.toml` 补依赖（ONNX Runtime、CameraX、Navigation、kotlinx-serialization）
- [ ] A3 `app/build.gradle.kts`（minSdk 26、abiFilters、NDK、Compose）
- [ ] A4 包名 `io.github.programfish.snaplingo`
- [ ] A5 根 `build.gradle.kts` 加 Kotlin serialization 插件

### 阶段 B：纯逻辑层（无 Android 依赖，先测通）
- [ ] B1 `:core:model` — TextLine / TextBlock / LangPair / Rect
- [ ] B2 `:core:layout` — LayoutRestorer（D-07 规则）
- [ ] B3 `:core:layout` — LangDetector（D-08）
- [ ] B4 `:core:layout` — TextChunker（分块 ≤200 字，句末优先）
- [ ] B5 单测覆盖上面三个

### 阶段 C：OCR 引擎
- [ ] C1 ONNX Runtime 依赖 + Session 管理
- [ ] C2 det 预处理（长边 960，ImageNet 归一化）
- [ ] C3 det 后处理（DB + 轮廓 + unclip + getMiniBoxes）— D-06
- [ ] C4 rec 预处理（**动态宽度**）— D-05
- [ ] C5 rec 解码（CTC + 字典）
- [ ] C6 组合 runOcr()，暴露 `OcrEngine` 接口

### 阶段 D：翻译引擎
- [ ] D1 llama.cpp 源码 + STQ 补丁打进 `app/src/main/cpp`
- [ ] D2 CMakeLists（D-10 参数）
- [ ] D3 JNI 封装（load / translate / release，流式回调）
- [ ] D4 Kotlin 侧 `LlamaTranslator` 实现 `Translator`

### 阶段 E：模型商店
- [ ] E1 `models.json` 内置清单
- [ ] E2 下载器（ModelScope → HF → hf-mirror 降级，断点续传，SHA256）
- [ ] E3 安装/校验/卸载

### 阶段 F：UI（依据 m1/M3-DESIGN-GUIDE.md）

> ⚠️ 约束：material3 实测为 **1.4.0**，**不能用** `ToggleButton` / `ButtonGroup` / `LoadingIndicator` / `MaterialShapes`（需 1.5.x+）。
> 可用：`MediumFlexibleTopAppBar` / `LargeFlexibleTopAppBar` / `ExpressiveTheme` / `MotionScheme` / Medium FAB。

- [x] **F0 主题层**（v1.0）：`ui/theme/{Color,Type,Shape,Theme,Spacing}.kt`，26 角色 + 中文行高 + 4dp 网格；删除 `com/java/myapplication/` 全部模板残留
- [x] **F1 信息架构**（v1.0）：底部 2 Tab（翻译/模型商店）+ 右上角设置 + 全屏接管（裁切 > 设置 > 页面）
- [x] **F2 系统相机**（v37）：`TakePicture` + FileProvider + EXIF 7 方向矫正
- [x] **F3 裁切**（v38/v39）：`BitmapRegionDecoder` 按区域解码 + 可视化框选 + 手指跟手修复
- [x] **F4 首页**（v1.0）：渐进披露三段式（空状态 → 图片/裁切/OCR → 原文/翻译/译文）
- [x] **F5 模型商店换皮**（v1.0）：去掉双重 AppBar，日志移入设置，全部走主题角色色
- [x] **F6 设置页**（v1.0）：外观（主题模式/动态取色）/ 性能（内存自检/释放引擎）/ 调试日志 / 关于
- [x] **F6.1 补回归 + edge-to-edge**（v1.0.1）：补回 v1.0 丢失的 **8 项功能**；修设置页返回键被状态栏盖住点不动
- [x] **F6.2 首页重设计 + 性能**（v1.0.2）：输入框优先（拍照集成到框内右下角）、区块标题加粗加大、释放引擎给 Snackbar、预热默认关闭（省 28s CPU）、翻译按钮独立 translating 状态
- [x] **F6.3 顶部提示条**（v1.0.4）：自写 `TopToastHost` 取代 Snackbar（出现在顶部）；修掉"composable 早退杀死 LaunchedEffect"导致提示不显示的根因；拆成两个 effect 防卡住
- [x] **F6.4 MT 性能统计**（v1.0.5）：每次翻译后在日志里打印 prefill / decode 各自的 tok/s
- [x] **F6.5 引擎区改造**（v1.1.0）：三态徽章（灰/绿/红）+ AppBar 扫把一键释放 + 删卡片上的「模型商店」+ 已就绪时压缩成一行
- [x] **F6.6 引擎改名 + 精简**（v1.2.0）：用户定名 **风翎引擎**（v1.1 的 `LINGO CORE` 被否）；删掉状态说明小字（徽章语义已足够，不重复旁白）
- [x] **F7 应用图标 / 启动页**（v1.2.0）：
  - 图标：AI 生成「翻开的书 + 左页方块字 + 右页拉丁线 + 中缝橙箭头」，用户采用
  - 处理：flood fill 抠背景（书页填充与背景亮度只差 13，阈值法会吃掉书页）
  - 缩放：纵向 46% + 横向 72% 上限 → 63.4% × 46.1%（几何最优≠观感最优）
  - monochrome 层保留实心填充（空心轮廓染色后是空框）
  - 启动页：修掉「冷启动先闪纯黑」（原 windowBackground=#121212 与浅色主题冲突）
  - 应用名去掉「验证」二字
  - 坑：`roundIcon` 不声明会被资源裁剪掉
- [x] **F7.1 图标尺寸修正**（v1.2.1）：用户把主体画小（69.5% → 57.6%），脚本改为**不归一化**、尊重源图比例（原实现会把用户缩小重新放大回去）；自动安全区校验（四角 71.3% 圆半径）
- [x] **F7.2 图标第三版（成品图模式）**（v1.3.1）：用户给的是**已完成的 App 图标**（蓝底 #88C0F0 + 白色圆 + 内嵌书形），不再是裸图形。新增 `tools/build_icon_ready.py` 走"满版铺入 + 角落白转透明"策略，不再 flood fill（成品图没有"背景"可抠）
- [x] **F7.3 图标边框对齐**（v1.3.2）：根治「蓝底比系统边框小一圈、四角露白」 —— 真因是 AI 生图圆角外侧有 **40px 柔化过渡带**，旧方案只清纯白（lum>232）把它留下了，小尺寸缩放后变成灰色细边。改为**按行/按列「补到纯净为止」**（`is_blue` 收紧到 sat>=70，`needs_fix` 判发灰/发白），四角三角区非蓝 0 px、边缘环带白 0 px、三种遮罩白像素数完全一致。新增 `tools/analyze_icon_ready.py`（连通域分析）与 `tools/check_icon.py`（验收）
- [x] **F7.4 图标缩到安全区**（v1.3.3）：根治「放大比例有问题」 —— 实测旧版内容占画布 **81.5%×72.7%**，而 Android 圆形可见区只有 **66.7%**，白环必然被裁。改为「内容 bbox 裁出 → 缩放到画布 **62%** → 四周实测底色 #84C6EA 填满 → 精确居中」，修正后内容 **61.1%×54.6%**、中心 (216.5,216.5)、四边距 85/83/99/97。关键教训：**验收指标必须对准用户抱怨的现象**（上次验「蓝底没露白」通过了，但没验「内容没被裁」）
- [x] **F7.5 书形四角完整**（v1.3.4）：用户指出「这本书的两个角展不出来」，要求「刚好让四个角都完美展现」。真因：v1.3.3 用 **bbox 边长**当判据（内容占 61.1% 看起来达标），但系统遮罩裁的是**圆形**（欧氏距离），书形**四个角**半径 37.4~39.6% 远超遮罩半径 33.35%，全部被裁。改为用「**角点到中心的欧氏半径**」当判据，扫描出 **48%** 占比时角点半径 30.62%，同时满足圆形可见区 33.35% 与硬安全区 30.55%。验收：四尺寸×三遮罩白像素数完全一致（48px=67 / 108px=405 / 192px=1304）
- [ ] **F8 自适应布局**（平板 / 横屏 / 折叠屏，当前只保证手机竖屏）

- [ ] **H5 用户可选性能模式**（🆕 v1.4 用户提出，待实现）
  - **用户需求**（原话要点）：「在设置里面出个功能，可以让用户自定义性能设置。」
  - **两档设计（用户已定）**：
    1. **性能模式** —— 调用所有核心（= 当前的 8 线程模式）
    2. **平衡模式** —— 只调用大核 + 超大核（省电）
  - **用户自己的思考过程**（值得记录，因为它否掉了"让用户选几核"）：
    > 「我一开始的想法是，可以让用户自己选择调用几核，但我想到现在手机端有小核、大核，
    > 也有超大核。让用户自己选，难度其实也有点高；而且要是选 4 核，
    > 到底是调用 4 个小核还是 4 个大核，也难说。」

    这个判断是对的：**用户不需要知道拓扑细节，只需要表达"我要快"还是"我要省电"**。
    所以我们负责把"平衡模式"翻译成具体的核心掩码。
  - **实现方案（已实测可行，2026-11-22 在用户真机上验证）**：
    - 读取 `/proc/cpuinfo` 的 `CPU part`，或 `/sys/devices/system/cpu/cpu*/cpufreq/cpuinfo_max_freq`
    - 用户真机实测数据（vivo，8 核）：
      ```
      cpu0~3 : CPU part 0xd81  2.00 GHz  ← 小核 (Cortex-A510)
      cpu4~6 : CPU part 0xd82  2.85 GHz  ← 大核 (Cortex-A710)
      cpu7   : CPU part 0xd82  3.25 GHz  ← 超大核 (Cortex-X2)
      当前 affinity mask = ff (8 核全开)
      ```
    - **分级算法**（不依赖硬编码核号，跨机型可用）：
      1. 读每核 `cpuinfo_max_freq`，按频率**聚类**（相同频率 = 同一簇）
      2. 簇按频率排序：最低 = 小核，中间 = 大核，最高 = 超大核（可能没有）
      3. 平衡模式掩码 = 大核簇 + 超大核簇
    - **落地方式**：给推理线程设置 CPU affinity。
      llama.cpp 的 `ggml` 本身不做绑核，需要在 JNI 层
      （或在 Kotlin 侧用 `Process.setThreadPriority` + native `sched_setaffinity`）实现。
      最简路径：`core/mt` 的 C++ 里加一个 `n_threads` + `affinity_mask` 参数，
      prefill/decode 的工作线程创建后立刻 `sched_setaffinity`。
    - ⚠️ **注意**：Android 上普通 App **无权**写 `cpu*/online`（关核），
      只能通过 affinity 限制调度范围 —— 这就是上一条要绑核而不是关核的原因。
  - **UI**：设置 → 性能 → 「性能模式」两选一（性能 / 平衡），带说明文字。
  - **验收**：切到平衡模式后，日志能看到线程数变化 + 实测 decode 速度对比。

### 阶段 H：性能优化（⏳ 排到大版本，v2.x 之后再动）

> 用户 2026-11-21 明确：「现阶段还没打算进一步提升，等以后的大版本更新再优化」。
> 已具备度量手段（v1.0.5 的 `MtPerf`），下面每项都必须**先有数据再动手**。

- [x] **H4 重新编译 native 能力**（✅ v1.3.0 完成 —— 本项是所有 H 项的前置条件）
  - **原阻塞**：`.so` 是预编译产物（`core/mt/src/main/jniLibs/`），
    aarch64 proot 环境下 AGP 的 NDK toolchain 无法执行（NDK 的 clang 是 x86_64 ELF）。
  - **解法**：`tools/build_native.sh` —— 编译器用**本机原生** Ubuntu clang 18.1.3，
    只借 NDK 的 **sysroot**（纯数据，与宿主架构无关），链接器用 Ubuntu 自带 `ld.lld`。
  - **三个关键坑（详见 D-52）**：
    1. `-lgcc` 找不到 → 用 `-rtlib=compiler-rt` + 把 `libclang_rt.builtins-aarch64.a`
       复制成 `-android` 名字 + `-resource-dir` 指向它（builtins 是纯软件辅助函数，
       无系统调用，Linux/Android 版在 aarch64 上是同一份代码）
    2. 字符串宏 `-DGGML_VERSION="0.19.0"` 被 shell 三层引号吃掉 →
       改用 `-include ggml_version_compat.h` 写进头文件
    3. `-march=armv8.2+dotprod+i8mm` 会让 armv8.0 老设备 SIGILL 崩溃
       （ggml 只有编译期宏，**没有运行时探测**）→ 改 `-march=armv8-a` 基线
  - **产出**：198 个源文件全过，`.so` 4,424,824 bytes，JNI 4 个符号全部导出
  - **用法**：`tools/build_native.sh [--clean] [--jobs N]`

- [ ] **H1 MT prefill 提速**（🔴 最高优先 —— H4 已解锁，现在可以改 C++ 了）
  - **现状**：Prefill 速度不理想。用户参照「同样跑在 MNN 引擎上的同参数模型，
    prefill 是它的好几倍」—— 说明差距不是模型大小造成的，而是**推理引擎/量化**层面。
  - **已知根因**：STQ1_0（1.25bit 三值）**没有 GEMM 内核**，prefill 只能逐 token 前向，
    无法像 int8/int4 那样用矩阵乘批量算 → prefill 天然慢。见 D-13 与
    `LlamaTranslator` 里「prefill 是逐 token 的（STQ 无 GEMM），每 token ≈ 27ms」的实测。
  - **待评估路线**（按预期收益排序）：
    1. **给 STQ 补 GEMM 内核**：llama.cpp 的 STQ 目前只有 GEMV（单 token）。
       prefill 走 GEMM 路径需要新增 repack + matmul 实现，工程量最大但收益最直接。
    2. **换量化档位**：改用 Q4_K_M 等有成熟 GEMM 内核的量化 → prefill 快数倍，
       但模型体积从 441MB 涨到 ~1.1GB，且需重新验证翻译质量。
    3. **缩短 prompt**：当前 prompt 模板较长（含中英双语指令 + 示例），
       精简模板可直接等比例降低 prefill 时间，代价是可能影响输出质量。
    4. **n_batch 调优**：现在固定 256，理论上 batch 更大 GEMM 效率更高
       （但 STQ 无 GEMM，此项在路线 1 落地前收益有限）。
  - **验收标准**：用 v1.3.0 的 perf 日志（首字时长 / prefill tok/s / decode tok/s）
    对比改造前后，需 ≥2× 提升。
- [ ] **H2 MT decode 提速**（🟡 中 —— 具体做法已在 `build_native.sh` 注释里写好）
  - 编**两份 .so**：`arm64-v8a/` 放 armv8-a 基线，`arm64-v8a-v82/` 放 armv8.2+dotprod+i8mm，
    启动时用 `getauxval(AT_HWCAP2)` 判断后选一个 `loadLibrary`。
  - 这是 Android ABI 惯例做法（腾讯那 6 个 .so 变体就是这么干的，见 D-40）。
- [ ] **H3 OCR 提速**（🟡 中）
  - 现有 `ocrTiming` 已能看 detPre/detInfer/detPost/rec 四项。det 的预处理
    （写死在代码里的 rgb→scaled→detInput 三步）是主要优化点。

### 阶段 G：联调
- [ ] G1 端到端跑通
- [ ] G2 出正式 APK（签名 + release 构建）

---

## 三、已知约束（来自 M0）

| 项 | 值 |
|---|---|
| n_ctx | 512~1024（否则 OOM） |
| 翻译模型 | **常驻内存**，不 release |
| OCR rec 宽度 | 动态 32~1280，32 的倍数 |
| OCR det 长边 | 960 |
| 批量翻译 | **禁止拼接 prompt**，逐块推理 |
| LayoutRestorer | 句末判定 + 间距 双条件 |
| 语言判定 | CJK ≥ 40% → zh |
| 16KB 对齐 | `-Wl,-z,max-page-size=16384` |

---

## 四、开工顺序

先做 **A（骨架）→ B（纯逻辑+单测）→ C（OCR）**，这三步能跑出"选图→出文字"，是最快见效的里程碑。
D（翻译）需要编 llama.cpp，耗时最长，放后面。
E/F 是脚手架，最后补。

---

## 五、进度

| 阶段 | 状态 | 产出 |
|---|---|---|
| A 骨架 | ✅ 完成 | 6 模块（app / model / layout / ocr / mt / store） |
| B 纯逻辑 | ✅ 完成 | LayoutRestorer / LangDetector / TextChunker / MixedScriptProtector，**56 单测** |
| C OCR | ✅ 完成 | 纯 Kotlin 重写 6 算子（弃 OpenCV AAR，16KB 对齐风险），**26 单测** |
| D 翻译 | ✅ 完成 | `libsnaplingo_mt.so` 4.4MB / 4 JNI 符号 / STQ1_0 内核 / 16KB 对齐 |
| E 模型商店 | ✅ 完成 | `models.json` + 下载器（源降级/续传/SHA256）+ 存储 + 管理页，**40 单测** |
| F UI | ⬜ 待开工（已精简） | — |
| G 联调 | ⏳ 部分 | G1 端到端已通（v13）／G2 正式 APK 待 F 完成后 |

**计划外已完成：真机验证 APK（v1~v31）**

### 🏁 里程碑：v32（OCR 档位选择完成）

| 项 | 值 |
|---|---|
| 版本 | **v32** |
| 时间 | 2026-11-19 |
| 大小 | 40,585,657 字节（39MB） |
| 归档 | `/sdcard/123云盘/SnapLingo_v32_OCR档位选择.apk` |
| 路径 | `/data/local/tmp/SnapLingo-v32.apk` |
| 意义 | **模型选择能力补齐** —— OCR/MT 双通道都能选档位 |

### 🏁 里程碑：v31（下载交互修复完成）

| 项 | 值 |
|---|---|
| 版本 | **v31** |
| 时间 | 2026-11-19 |
| 大小 | 40,585,657 字节（39MB） |
| 归档 | ~~已删除~~（被 v32 取代） |
| 路径 | `/data/local/tmp/SnapLingo-v31.apk`（仍保留） |
| 意义 | **E 阶段真正收尾** —— 下载器首次可在 App 内完整跑通并可视化 |

v31 修掉的两个致命问题：
1. **`AndroidManifest.xml` 缺 `INTERNET` 权限**（D-33 延伸）→ 所有源必然 `SecurityException`
2. **下载进度流从未被订阅**（D-35）→ 点下载毫无反应，只有完成后突变

v32 修掉的三个致命问题（D-36）：
1. **`ModelLocator` 只扫 `/sdcard`** → 商店下载的模型从来没人用
2. **商店 OCR 档位互斥** → 装 tiny 就把 small 删掉，永远只有一个
3. **UI 无 OCR 选择器** → 用户完全没法选

至此，模型链路（浏览 → 下载 → 进度 → 取消 → **选择** → 加载 → 释放）**全通**。

**接下来可选路线（等用户拍板）**：
- **F 阶段（正式 UI）**：F1 系统相机 Intent → F2 翻译页 → F4 主题
- **老机型适配**：降 n_ctx 2048 + 减线程（Haidass 路线已证伪，见 m1/HAIDASS-调研.md）

**计划外已完成：真机验证 APK（v1~v13）**

原计划"M1 做完再真机验"，实际改为边写边验，替我们抓出 7 个只在真机暴露的 bug：

| # | 症状 | 真因 |
|---|---|---|
| 1 | errno 13 EACCES | 原生库 C++ 层 `open()` 绕过 Java 授权，SELinux 拒 FUSE 路径 |
| 2 | 复制到私有目录仍失败 | `.gguf/.onnx` 非媒体文件，Android 11+ 无运行时权限 |
| 3 | SAF 导入后目录为空 | vivo ROM 的 `OpenDocumentTree` 支持不完整 |
| 4 | `no backends are loaded` | llama.cpp v1.0 backend 不再自动注册，静态链接须手动 `ggml_backend_register` |
| 5 | `cannot locate symbol _ZTV...` | CMake `GLOB src/*.cpp` 漏了 `src/models/` 下 141 个实现 |
| 6 | OCR 全是拉丁扩展字符 | CTC 字典少了 blank 占位（须 `[""] + dict + [" "]` = 18710 项，且不减 1） |
| 7 | 翻译 `<\|` 雪崩 | `llama_chat_apply_template(nullptr,...)` 误匹配成 ChatML（详见 D-12） |

**累计单测基线**：layout 56 + ocr 26 + mt 6 = **88 全绿**

---

## ⚡ v1.6.1 新增待办（2026-11-23）

- [ ] **H6 兼容模式开关（设置页）**
      用户要求：「兼容模式可以以后放到设置页面里，但这个版本先不管。」

      现状：v1.6.1 双 .so 已自动按 `/proc/cpuinfo` 的 `asimddp` 判断选择，
      用户无需干预。但**万一自动判断出错**（比如某些 ROM 阉割 cpuinfo，
      或定制内核把 dotprod 标错），用户没有手动介入的入口。

      设计：设置页「性能」区块加一个开关
        「使用兼容模式（关闭 CPU 加速）」
        - 开 = 强制加载 liblexilens_mt_base.so（armv8-a 基线）
        - 关 = 自动选择（默认）
      实现：SharedPreferences 存 `pref_force_compat`，`LlamaJni.loadMtBest()`
            开头读它 -> 为 true 就直接走基线版。
      注意：切换后需**重启 App 或释放引擎后重新加载**才生效（.so 已映射进进程
            无法卸载）。UI 上要给出提示。

- [ ] **H7 性能模式（原 H5，仍未做）**
      性能模式（全核 8 线程）/ 平衡模式（大核+超大核）
      需要改 native 加 `affinity_mask` 参数 -> **现在工具链已修对，可以做了**
      实测 CPU 拓扑：cpu0~3 = A510 2.00GHz 小核
                     cpu4~6 = A710 2.85GHz 大核
                     cpu7   = X2   3.25GHz 超大核

- [ ] **H1 MT prefill 提速**（🔴 最高优先，原计划保留）
      v1.6.1 已恢复 DOTPROD（prefill 应回到 ~97 tok/s），
      但 STQ1_0 没有 GEMM 内核这个天花板仍在。
      路线 2：换 Q4_K_M 做对照实验（体积 +145%，但 prefill +60%）
