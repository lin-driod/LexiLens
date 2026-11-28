# Lexilens · 翎译

> **纯本地离线的 Android 拍照翻译 —— 数据不出手机。**
> Offline photo translation for Android — nothing leaves your device.

[![License](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](./LICENSE)
[![Platform](https://img.shields.io/badge/platform-Android%208.0%2B-green.svg)]()
[![Kotlin](https://img.shields.io/badge/Kotlin-100%25-purple.svg)]()
[![Arch](https://img.shields.io/badge/arch-arm64--v8a-orange.svg)]()

[English](./README_EN.md) ｜ **简体中文**

---

## 它是什么

Lexilens 把 **OCR 取字 → 排版还原 → 机器翻译** 的完整流水线，**全部跑在手机本地**。

拍一张照片，得到一段翻译。**没有云端 API、不需要账号、处理过程中零网络请求** ——
照片和文字永远不会离开你的设备。

`Lexi`（lexicon，词库）+ `lens`（镜头）= 镜头对准词库。
中文名 **翎译**：`翎` 取自项目内部推理引擎「风翎引擎」，`译` 直指功能。

---

## 📱 截图

<p align="center">
  <img src="docs/screenshots/1-home.jpg" width="30%" alt="翻译页" />
  <img src="docs/screenshots/2-store.jpg" width="30%" alt="模型商店" />
  <img src="docs/screenshots/3-settings.jpg" width="30%" alt="设置页" />
</p>

---

## 📊 与同类方案的对比

### 内存占用：约为腾讯混元翻译的一半

> **测试条件**：同一台设备，**双方都只加载翻译模型**
> （腾讯混元翻译 App 不含本地 OCR 功能，故不涉及 OCR 模型）。
> 内存取 `dumpsys meminfo` 的 **Total PSS**。

| App | 翻译模型 | 加载后内存占用 |
|---|---|---|
| 腾讯混元翻译（官方 App） | Hy-MT2-1.25bit | **1663 MB** |
| **LexiLens（本软件）** | Hy-MT2-1.8B 1.25bit | **889 MB** |

**约省下一半内存（↓ 约 47%）。**

**为什么差距这么大：** LexiLens 使用 **1.25bit（STQ1_0）三值量化** ——
一个 1.8B 参数的模型只有 **441 MB**。

### 翻译速度：快约 15%

> **测试条件**：同一台设备、同一段文本、同一模型档位（1.25bit）。

| App | 相对速度 |
|---|---|
| 腾讯混元翻译（官方 App） | 1.00× |
| **LexiLens（本软件）** | **约 1.15×（快约 15%）** |

---

## ✨ 特点

| | |
|---|---|
| **🔒 真正离线** | 推理全程本地。断网可用，无网络权限依赖（除首次下载模型） |
| **📷 拍照即译** | PP-OCRv6 检测 + 识别，自动定位取字区域 |
| **📐 排版还原** | 不做「逐行硬翻」，先重建段落结构与阅读顺序，再送入翻译 |
| **🧠 1.25bit 量化** | Hy-MT2-1.8B 三值量化（STQ1_0），**441MB 跑 1.8B 模型** |
| **⚡ 流式输出** | 译文字块随生成实时上屏，不用等整段跑完 |
| **📱 16KB 页兼容** | `.so` 段对齐 + APK 存储对齐双达标，Android 15+ 新设备可用 |
| **🧩 完全开源** | Apache-2.0，可自行编译、可替换模型、可审查每一行 |

---

## 🧱 项目结构

```
app/                 UI 层（Jetpack Compose + Material 3）
├── MainActivity     骨架装配
├── ui/              翻译页 / 商店页 / 设置页
└── store/           模型商店

core/
├── model/           领域模型（TextLine / LangPair / Rect …）
├── layout/          排版还原（段落重建 + 语言检测 + 混排保护 + 分块）
├── ocr/             PP-OCRv6（ONNX Runtime，det + rec 双模型）
├── mt/              llama.cpp + STQ1_0（JNI，流式回调）
└── store/           模型清单 / 下载 / 校验 / 卸载
```

### 推理链路

```
拍照/相册
   ↓
[core:ocr]  det 检测文字框 → rec 逐框识别 → ReadingOrder 排序
   ↓
[core:layout]  LayoutRestorer 重建段落 → LangDetector 判语种
              → MixedScriptProtector 保护混排 → TextChunker 按 token 分块
   ↓
[core:mt]  llama.cpp + Hy-MT2 流式翻译（逐块回调）
   ↓
译文上屏（保留原文排版顺序）
```

---

## 🚀 构建

### 环境要求

| 项 | 要求 |
|---|---|
| JDK | 17 |
| Android SDK | compileSdk 35 / build-tools 35+ |
| Gradle | 使用仓库自带 wrapper（`./gradlew`） |

### 普通构建（大多数情况）

仓库**已包含预编译的 `.so`**（`core/mt/src/main/jniLibs/arm64-v8a/`），
直接构建即可，**不需要 NDK**：

```bash
git clone https://github.com/programfish/lexilens.git
cd lexilens
./gradlew :app:assembleDebug
```

产物：`app/build/outputs/apk/debug/app-debug.apk`

### 签名

1. 生成自己的 keystore：
   ```bash
   keytool -genkeypair -v -keystore keystore/lexilens-release.jks \
     -alias lexilens -keyalg RSA -keysize 4096 -validity 10950
   ```
2. 复制 `keystore/keystore.properties.example` 为 `keystore/keystore.properties`，
   填入自己的密码（**此文件已被 `.gitignore` 排除，切勿提交**）。
3. 构建 release 变体。

> ⚠️ **keystore 丢失 = 永远无法更新已发布的应用。** 请务必备份。

### 需要修改 C++ 层时

交叉编译脚本在 `tools/build_native.sh`。它需要 Android NDK：

```bash
# 方式 1：设置环境变量（推荐）
export LEXILENS_NDK=/path/to/android-ndk
tools/build_native.sh --jobs 6

# 方式 2：NDK 装在 $ANDROID_HOME/ndk/ 或 $HOME/Android/ndk/ 下会自动发现
tools/build_native.sh --clean --jobs 6     # 全量重编
```

脚本会自动做三项校验：**JNI 导出数（5 个）**、**16KB 段对齐**、**sdot 指令数**。
任何一项不达标都会**构建失败**（而不是静默通过）。

> 这个脚本最早是为 **aarch64 Linux（proot 环境）** 写的。
> 在 x86 桌面机上可以直接用 NDK 官方 toolchain + CMake，不需要这套绕行方案。

---

## 🤖 模型

模型文件**不随仓库分发**（体积 + 许可证双重原因）。
App 首次启动时按 `core/store/src/main/assets/models.json` 从公开源下载。

### OCR（二选一）

| 档位 | 体积 | 说明 |
|---|---|---|
| **PP-OCRv6 small** | ~30 MB | 识别准确率最高，**推荐** |
| PP-OCRv6 tiny | ~6 MB | 轻量档，适合低端机 |

### 翻译（四选一）

| 档位 | 体积 | 说明 |
|---|---|---|
| **Hy-MT2-1.8B 1.25bit** | **441 MB** | 三值量化，体积最小，**默认推荐**（6GB 机型可跑） |
| Hy-MT2-1.8B Q4_K_M | ~1.08 GB | 质量优先档 |
| Hy-MT2-1.8B Q6_K | ~1.4 GB | 高质量档 |
| Hy-MT2-1.8B Q8_0 | ~1.8 GB | 最高质量（12GB+ 内存） |

> **许可证提醒**：本仓库的**代码**是 Apache-2.0，**不覆盖模型文件**。
> 使用模型前请自行确认各模型许可证条款，尤其是**商用**场景。
> 详见 [`NOTICE`](./NOTICE)。

---

## 📋 环境要求

| 项 | 要求 |
|---|---|
| Android | 8.0（API 26）及以上 |
| 架构 | **arm64-v8a**（暂不支持 32 位 / x86） |
| 内存 | 1.25bit 档建议 6GB+；Q8_0 建议 12GB+ |
| 存储 | 按所选模型计，441MB ~ 2GB |

---

## 🗺 Roadmap

### 进行中（v2.0.0 之前：稳定性 / 兼容性 / 修 bug）

- [x] **16KB 页兼容** —— `.so` 段对齐 + APK 存储对齐双达标
- [ ] **兼容模式开关** —— 设置页手动选择基线 / 加速版 `.so`
- [ ] **崩溃与边界场景治理**

### v2.0.0 起：性能与新功能

- [ ] **Prefill 提速** —— STQ1_0 补齐 GEMM 内核（等 llama.cpp 上游 PR #22836 合并）
- [ ] **性能模式** —— 性能 / 平衡两档，按 CPU 拓扑绑核
- [ ] **云端 API 可选项** —— 可自行配置 OCR / 翻译的云端服务（默认关闭，纯本地仍是默认）
- [ ] **自适应布局** —— 平板 / 横屏 / 折叠屏
- [ ] **更多语向** —— 目前聚焦中英

---

## 🤝 参与

欢迎 Issue 和 PR。请先读 [`CONTRIBUTING.md`](./CONTRIBUTING.md)。

提 Issue 时请附上：

- 设备型号 + Android 版本 + 内存大小
- `adb logcat` 里相关片段（App 的日志有 `⚡` 前缀便于检索）

---

## 📄 许可证

代码以 [Apache-2.0](./LICENSE) 发布。

```
Copyright 2026 programfish

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0
```

第三方组件与模型的许可证见 [`NOTICE`](./NOTICE)。

---

## 🙏 致谢

- [llama.cpp](https://github.com/ggerganov/llama.cpp) —— 推理后端（MIT）
- [ONNX Runtime](https://github.com/microsoft/onnxruntime) —— OCR 推理（MIT）
- [PaddleOCR](https://github.com/PaddlePaddle/PaddleOCR) —— PP-OCRv6 模型（Apache-2.0）
- [Jetpack Compose](https://developer.android.com/jetpack/compose) —— UI 框架（Apache-2.0）
- [腾讯混元 Hy-MT2](https://huggingface.co/tencent) —— 翻译模型