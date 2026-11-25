# Lexilens · 翎译

> **纯本地离线的 Android 拍照翻译 —— 数据不出手机。**
> Offline photo translation for Android — nothing leaves your device.

[![License](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](./LICENSE)
[![Platform](https://img.shields.io/badge/platform-Android%208.0%2B-green.svg)]()
[![Kotlin](https://img.shields.io/badge/Kotlin-100%25-purple.svg)]()

---

## 它是什么

Lexilens 把 **OCR 取字 → 排版还原 → 机器翻译** 的完整流水线，**全部跑在手机本地**。

拍一张照片，得到一段翻译。**没有云端 API、不需要账号、处理过程中零网络请求** ——
照片和文字永远不会离开你的设备。

`Lexi`（lexicon，词库）+ `lens`（镜头）= 镜头对准词库。
中文名 **翎译**：`翎` 取自项目内部推理引擎「风翎引擎」，`译` 直指功能。

---

## ✨ 特点

| | |
|---|---|
| **🔒 真正离线** | 推理全程本地。断网可用，无网络权限依赖（除首次下载模型） |
| **📷 拍照即译** | PP-OCRv6 检测 + 识别，自动定位取字区域 |
| **📐 排版还原** | 不做"逐行硬翻"，先重建段落结构与阅读顺序，再送入翻译 |
| **🧠 1.25bit 量化** | Hy-MT2-1.8B 三值量化（STQ1_0），**441MB 跑 1.8B 模型** |
| **⚡ 流式输出** | 译文字块随生成实时上屏，不用等整段跑完 |
| **🧩 完全开源** | Apache-2.0，可自行编译、可替换模型、可审查每一行 |

---

## 📱 截图

> 待补充：首页 / OCR 结果 / 翻译结果 三张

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

### 普通构建（大多数情况）

仓库**已包含预编译的 `liblexilens_mt.so`**，直接构建即可，**不需要 NDK**：

```bash
git clone https://github.com/programfish/lexilens.git
cd lexilens
./gradlew :app:assembleDebug
```

产物：`app/build/outputs/apk/debug/app-debug.apk`

### 需要修改 C++ 层时

交叉编译脚本在 `tools/build_native.sh`，头部有完整说明（含三个必踩的坑：
`-lgcc`、字符串宏引号、`-march` 陷阱）。

> ⚠️ 这个脚本是针对 **aarch64 Linux（proot 环境）** 写的，在 x86 桌面机上
> 可以直接用 NDK 官方 toolchain，不需要这套绕行方案。

---

## 🤖 模型

模型文件**不随仓库分发**（体积 + 许可证双重原因）。
App 首次启动时按 `core/store/src/main/assets/models.json` 从公开源下载。

| 模型 | 用途 | 大小 | 来源 / 许可证 |
|---|---|---|---|
| PP-OCRv6 small | 文字检测 + 识别 | ~16MB | 百度飞桨生态协议 |
| PP-OCRv6 tiny | 轻量档（低端机） | ~5MB | 百度飞桨生态协议 |
| Hy-MT2-1.8B 1.25bit | 中英翻译（默认） | 441MB | 腾讯混元 |
| Hy-MT2-1.8B Q4_K_M | 画质优先档 | ~1.1GB | 腾讯混元 |
| Hy-MT2-1.8B Q6_K / Q8_0 | 最高质量档 | ~1.5GB / ~2GB | 腾讯混元 |

> **许可证提醒**：本仓库的**代码**是 Apache-2.0，**不覆盖模型文件**。
> 使用模型前请自行确认各模型许可证条款，尤其是**商用**场景。

---

## 📋 环境要求

| 项 | 要求 |
|---|---|
| Android | 8.0（API 26）及以上 |
| 架构 | **arm64-v8a**（暂不支持 32 位） |
| 内存 | 1.25bit 档建议 6GB+；Q8_0 建议 12GB+ |
| 存储 | 按所选模型计，441MB ~ 2GB |

---

## 🗺 Roadmap

- [ ] **性能模式**（性能 / 平衡两档，读取 CPU 拓扑自动识别大核与超大核并绑核）
- [ ] **Prefill 提速** —— 当前 STQ1_0 无 GEMM 内核，prefill 只能逐 token 前向
- [ ] **自适应布局** —— 平板 / 横屏 / 折叠屏
- [ ] **更多语向** —— 目前聚焦中英

---

## 🤝 参与

欢迎 Issue 和 PR。提 Issue 时请附上：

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

---

## 🙏 致谢

- [llama.cpp](https://github.com/ggerganov/llama.cpp) —— 推理后端（MIT）
- [ONNX Runtime](https://github.com/microsoft/onnxruntime) —— OCR 推理（MIT）
- [PaddleOCR](https://github.com/PaddlePaddle/PaddleOCR) —— PP-OCRv6 模型
- [Jetpack Compose](https://developer.android.com/jetpack/compose) —— UI 框架