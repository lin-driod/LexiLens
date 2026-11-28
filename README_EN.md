# Lexilens · 翎译

> **Offline photo translation for Android — nothing leaves your device.**

[![License](https://img.shields.io/badge/license-Apache--2.0-blue.svg)](./LICENSE)
[![Platform](https://img.shields.io/badge/platform-Android%208.0%2B-green.svg)]()
[![Kotlin](https://img.shields.io/badge/Kotlin-100%25-purple.svg)]()
[![Arch](https://img.shields.io/badge/arch-arm64--v8a-orange.svg)]()

**English** ｜ [简体中文](./README.md)

---

## What is it

Lexilens runs the **entire pipeline — OCR → layout reconstruction → machine translation — locally on your phone.**

Take a photo, get a translation. **No cloud API, no account, zero network requests during processing** —
your photos and text never leave your device.

`Lexi` (lexicon) + `lens` = a lens aimed at a lexicon.
The Chinese name **翎译 (Língyì)** combines `翎` (a feather, from the internal inference engine
"Wind Feather") with `译` (translate).

---

## 📱 Screenshots

<p align="center">
  <img src="docs/screenshots/1-home.jpg" width="30%" alt="Translate" />
  <img src="docs/screenshots/2-store.jpg" width="30%" alt="Model Store" />
  <img src="docs/screenshots/3-settings.jpg" width="30%" alt="Settings" />
</p>

---

## 📊 Comparison with similar apps

### Memory: about half of Tencent Hunyuan Translate

> **Test conditions**: same device; **both apps loaded only the translation model**
> (Tencent Hunyuan Translate has no on-device OCR, so no OCR model is involved).
> Memory measured as **Total PSS** via `dumpsys meminfo`.

| App | Translation model | Memory after load |
|---|---|---|
| Tencent Hunyuan Translate (official app) | Hy-MT2-1.25bit | **1663 MB** |
| **LexiLens (this app)** | Hy-MT2-1.8B 1.25bit | **889 MB** |

**Roughly half the memory (↓ ~47%).**

**Why the gap is so large:** LexiLens uses **1.25-bit (STQ1_0) ternary quantization** —
a 1.8B-parameter model in just **441 MB**.

### Speed: about 15% faster

> **Test conditions**: same device, same text, same model tier (1.25bit).

| App | Relative speed |
|---|---|
| Tencent Hunyuan Translate (official app) | 1.00× |
| **LexiLens (this app)** | **~1.15× (~15% faster)** |

---

## ✨ Features

| | |
|---|---|
| **🔒 Truly offline** | All inference runs on-device. Works in airplane mode; network is only used for the initial model download |
| **📷 Snap & translate** | PP-OCRv6 detection + recognition, automatically locates the text region |
| **📐 Layout-aware** | Doesn't translate line-by-line — it rebuilds paragraphs and reading order first |
| **🧠 1.25-bit quantization** | Hy-MT2-1.8B ternary quantized (STQ1_0) — **a 1.8B model in 441 MB** |
| **⚡ Streaming output** | Translation appears token by token; no waiting for the full paragraph |
| **📱 16 KB page ready** | `.so` segment alignment *and* APK storage alignment both verified; runs on Android 15+ devices |
| **🧩 Fully open source** | Apache-2.0. Build it yourself, swap the models, audit every line |

---

## 🧱 Project structure

```
app/                 UI layer (Jetpack Compose + Material 3)
├── MainActivity     Wiring
├── ui/              Translate / Store / Settings screens
└── store/           Model store

core/
├── model/           Domain models (TextLine / LangPair / Rect …)
├── layout/          Layout restoration (paragraph rebuild + language detect + mixed-script guard + chunking)
├── ocr/             PP-OCRv6 (ONNX Runtime, det + rec)
├── mt/              llama.cpp + STQ1_0 (JNI, streaming callbacks)
└── store/           Model manifest / download / verify / uninstall
```

### Pipeline

```
Camera / Gallery
   ↓
[core:ocr]  det → boxes → rec per box → reading-order sort
   ↓
[core:layout]  LayoutRestorer rebuilds paragraphs → LangDetector
              → MixedScriptProtector → TextChunker (token-aware)
   ↓
[core:mt]  llama.cpp + Hy-MT2 streaming translation (per chunk)
   ↓
On-screen translation (original layout order preserved)
```

---

## 🚀 Building

### Requirements

| Item | Requirement |
|---|---|
| JDK | 17 |
| Android SDK | compileSdk 35 / build-tools 35+ |
| Gradle | Use the bundled wrapper (`./gradlew`) |

### Normal build (most cases)

The repo **ships prebuilt `.so` files** (`core/mt/src/main/jniLibs/arm64-v8a/`),
so **no NDK is needed**:

```bash
git clone https://github.com/programfish/lexilens.git
cd lexilens
./gradlew :app:assembleDebug
```

Output: `app/build/outputs/apk/debug/app-debug.apk`

### Signing

1. Generate your own keystore:
   ```bash
   keytool -genkeypair -v -keystore keystore/lexilens-release.jks \
     -alias lexilens -keyalg RSA -keysize 4096 -validity 10950
   ```
2. Copy `keystore/keystore.properties.example` to `keystore/keystore.properties`
   and fill in your passwords (**this file is gitignored — never commit it**).
3. Build the release variant.

> ⚠️ **Lose the keystore and you can never update your published app again.** Back it up.

### Modifying the C++ layer

The cross-compile script lives at `tools/build_native.sh`. It needs an Android NDK:

```bash
# Option 1: set an env var (recommended)
export LEXILENS_NDK=/path/to/android-ndk
tools/build_native.sh --jobs 6

# Option 2: auto-discovered under $ANDROID_HOME/ndk/ or $HOME/Android/ndk/
tools/build_native.sh --clean --jobs 6     # full rebuild
```

The script enforces three checks: **JNI export count (5)**, **16 KB segment alignment**,
and **sdot instruction count**. Any failure **fails the build** instead of passing silently.

> This script was originally written for **aarch64 Linux (proot)**.
> On an x86 desktop you can simply use the official NDK toolchain + CMake instead.

---

## 🤖 Models

Model files are **not distributed with this repo** (size + licensing).
On first launch the app downloads them from public sources as declared in
`core/store/src/main/assets/models.json`.

### OCR (pick one)

| Variant | Size | Notes |
|---|---|---|
| **PP-OCRv6 small** | ~30 MB | Highest accuracy, **recommended** |
| PP-OCRv6 tiny | ~6 MB | Lightweight, for low-end devices |

### Translation (pick one)

| Variant | Size | Notes |
|---|---|---|
| **Hy-MT2-1.8B 1.25bit** | **441 MB** | Ternary quantized, smallest, **default** (runs on 6 GB devices) |
| Hy-MT2-1.8B Q4_K_M | ~1.08 GB | Quality-first |
| Hy-MT2-1.8B Q6_K | ~1.4 GB | High quality |
| Hy-MT2-1.8B Q8_0 | ~1.8 GB | Highest quality (12 GB+ RAM) |

> **License note**: the **code** in this repo is Apache-2.0, which **does not cover the models**.
> Check each model's license before use — especially for **commercial** purposes.
> See [`NOTICE`](./NOTICE).

---

## 📋 Requirements

| Item | Requirement |
|---|---|
| Android | 8.0 (API 26) or newer |
| ABI | **arm64-v8a** (no 32-bit / x86) |
| RAM | 6 GB+ for the 1.25-bit tier; 12 GB+ for Q8_0 |
| Storage | 441 MB – 2 GB depending on the model chosen |

---

## 🗺 Roadmap

### In progress (pre-v2.0.0: stability / compatibility / bug fixes)

- [x] **16 KB page compatibility** — `.so` segment alignment + APK storage alignment
- [ ] **Compatibility-mode toggle** — manually pick baseline vs. accelerated `.so`
- [ ] **Crash and edge-case hardening**

### From v2.0.0: performance and new features

- [ ] **Prefill acceleration** — GEMM kernel for STQ1_0 (waiting on llama.cpp upstream PR #22836)
- [ ] **Performance modes** — performance / balanced, with CPU-core affinity
- [ ] **Optional cloud API** — bring your own OCR / translation endpoint (off by default; local stays the default)
- [ ] **Adaptive layout** — tablets / landscape / foldables
- [ ] **More language pairs** — currently Chinese ↔ English only

---

## 🤝 Contributing

Issues and PRs welcome. Please read [`CONTRIBUTING.md`](./CONTRIBUTING.md) first.

When filing an issue, please include:

- Device model + Android version + RAM
- The relevant `adb logcat` snippet (app logs are prefixed with `⚡` for easy grep)

---

## 📄 License

Code is released under [Apache-2.0](./LICENSE).

```
Copyright 2026 programfish

Licensed under the Apache License, Version 2.0 (the "License");
you may not use this file except in compliance with the License.
You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0
```

Third-party components and model licenses are listed in [`NOTICE`](./NOTICE).

---

## 🙏 Acknowledgements

- [llama.cpp](https://github.com/ggerganov/llama.cpp) — inference backend (MIT)
- [ONNX Runtime](https://github.com/microsoft/onnxruntime) — OCR inference (MIT)
- [PaddleOCR](https://github.com/PaddlePaddle/PaddleOCR) — PP-OCRv6 models (Apache-2.0)
- [Jetpack Compose](https://developer.android.com/jetpack/compose) — UI toolkit (Apache-2.0)
- [Tencent Hunyuan Hy-MT2](https://huggingface.co/tencent) — translation models