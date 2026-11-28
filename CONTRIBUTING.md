# 贡献指南 / Contributing

感谢你愿意为 LexiLens 出力！本文说明如何提 Issue、怎么写代码、怎么提交 PR。

Thanks for helping with LexiLens! This document explains how to report issues,
write code, and submit pull requests.

---

## 一、提 Issue

### 报 Bug 时请附上

| 必填 | 说明 |
|---|---|
| **设备型号** | 例如 `vivo V2339A` / `Pixel 8` |
| **Android 版本** | 例如 `Android 16 (SDK 36)` |
| **内存大小** | 例如 `12GB` |
| **App 版本** | 设置页 → 关于，例如 `1.8.0 (10810)` |
| **用了哪个模型档位** | 例如 `Hy-MT2-1.8B 1.25bit` + `PP-OCRv6 small` |
| **复现步骤** | 尽量具体：点了什么 → 期望什么 → 实际什么 |
| **logcat 片段** | App 的日志带 `⚡` 前缀，方便 grep |

抓日志的命令：

```bash
adb logcat -d | grep '⚡' | tail -100
```

### 报问题时请先自查

- [ ] 是否用的**最新版本**？（老版本的问题可能已修）
- [ ] 是否是**模型文件损坏**？（设置页有「校验模型」）
- [ ] 是否是**存储空间不足**？（模型最大 2GB）

---

## 二、写代码

### 环境

| 项 | 要求 |
|---|---|
| JDK | 17 |
| Android SDK | compileSdk 35 / build-tools 35+ |
| 架构 | `arm64-v8a`（本项目不支持 32 位 / x86） |

### 构建

```bash
./gradlew :app:assembleDebug
```

**不需要 NDK** —— 仓库已包含预编译的 `.so`。
只有改 C++ 层时才需要，见下面「改 native 层」。

### 代码风格

| 规则 | 说明 |
|---|---|
| **Kotlin 官方风格** | 4 空格缩进，不用 tab |
| **中文注释 OK** | 本项目注释以中文为主，便于维护者理解「为什么」 |
| **注释写「为什么」，不写「是什么」** | 好注释解释决策原因、踩坑背景；坏注释复述代码 |
| **不引入新依赖除非必要** | 每多一个依赖，APK 就大一点、攻击面就多一块 |

### 必须保持的约束

| 约束 | 原因 |
|---|---|
| **minSdk = 26** | 兼容 Android 8.0；用新 API 必须加 `Build.VERSION.SDK_INT` 判断 |
| **只打包 arm64-v8a** | `abiFilters` 已限制；加别的 ABI 会让 APK 翻倍 |
| **不得引入网络权限**（除模型下载） | 「纯本地离线」是核心卖点，README 对外承诺过 |
| **模型文件不入库** | 体积 + 许可证双重原因，走模型商店 |

### 改 native 层（C++）

```bash
export LEXILENS_NDK=/path/to/android-ndk
tools/build_native.sh --clean --jobs 6
```

脚本会自动校验：**JNI 导出 5 个**、**16KB 段对齐**、**sdot 指令数**。任何一项不过都会构建失败。

**改完必须验证**：

```bash
# 1. 确认 16KB 段对齐（16KB 页设备必需）
readelf -lW core/mt/src/main/jniLibs/arm64-v8a/liblexilens_mt_v82.so | grep LOAD

# 2. 确认没有把本机绝对路径编进去（开源卫生）
strings core/mt/src/main/jniLibs/arm64-v8a/liblexilens_mt_v82.so | grep '/data/user/0'
# 期望输出为空
```

---

## 三、提 PR

### PR 前自查

- [ ] `./gradlew test` 全过（143 个用例）
- [ ] `./gradlew lint` 无 Error / Fatal
- [ ] 新增逻辑有对应单元测试
- [ ] 提交信息写清了「**为什么**」（不只是「改了什么」）
- [ ] 如果改了 UI，附上**前后对比截图**
- [ ] 如果改了 native，跑过上面的两项验证

### 提交信息格式

```
<模块>: <一句话说明>

<为什么这么改>

<如果踩了坑，写清坑是什么、怎么绕过的>
```

例子：

```
core:mt: 修复 prefill 计时导致的中英速度假象

问题：Kotlin 侧用「字符数 ÷ 2.5」估算 token，中文低估 2 倍、英文高估 1.6 倍，
导致「中译英 prefill 慢一半」的显示假象（实测总耗时只差 1 秒多）。

改法：新增 JNI getter nativeLastPerf()，直接返回 llama_tokenize 的真实
nPrompt / prefillMs / decodeTokens / decodeMs，不再估算。

坑：exports.map 是符号白名单，新符号不加进去会被 local 化，
运行时抛 UnsatisfiedLinkError。已同步添加。
```

### 分支

| 分支 | 用途 |
|---|---|
| `main` | 稳定版，随时可发 |
| `dev` | 实验版，激进改动先来这里 |
| `feat/xxx` | 单个功能 / 修复，从 `dev` 切出 |

**别直接往 `main` 推**，先提 PR。

---

## 四、不接受的改动

| 类型 | 原因 |
|---|---|
| **引入云端依赖作为默认路径** | 违背「纯本地离线」定位（可选云 API 是 v2.0 的规划，需单独讨论） |
| **预装模型文件** | APK 会变成 500MB+ |
| **收集用户数据 / 统计 / 广告 SDK** | 违背项目原则 |
| **大改 UI 但没截图对比** | 无法评审 |
| **删掉测试让它变绿** | 不解释 |

---

## 五、行为准则

- 对事不对人。指出代码问题欢迎，攻击作者不行。
- 新人提问不嘲讽。谁都从不会开始。
- 中文 / English 都可以，不用为语言道歉。

---

## 六、许可证

提交 PR 即表示你同意你的贡献以 **Apache-2.0** 授权。

如果你提交的代码来自其他项目，请确认其许可证兼容 Apache-2.0，并在 PR 里注明来源。