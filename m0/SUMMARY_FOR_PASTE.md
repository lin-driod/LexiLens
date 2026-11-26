# LexiLens 历史对话摘要（替换用 · 2026-11-26）

> 用途：粘贴到 Operit「历史对话摘要 → 编辑」框，替换掉旧摘要。
> 旧摘要里有大量陈旧内容（SnapLingo 路径、v1.7.3 状态、未入 git 等），这个版本已全部更新。

---

## 一、项目定位

安卓端**纯本地离线**中英拍照翻译 App，包名 `io.github.programfish.lexilens`。所有识别与翻译完全在本机运行，不联网、不上传图片与文字。

技术栈：**PP-OCRv6（ONNX Runtime）→ 排版还原 → Hy-MT2-1.8B-1.25bit（llama.cpp + STQ1_0 量化）**

---

## 二、当前版本与 git 状态

| 分支 | 版本 | 状态 |
|---|---|---|
| `main` | **v1.7.5**（tag `v1.7.5` → `ee35625`） | 正式版，已通过用户验收，稳定在用 |
| `dev` | **v1.8.0-exp1**（`80453a6` + 勘误 `4d092a0` + 待办 `84b21e1`） | 实验版，已装机验证无崩溃 |

- 归档目录：`/sdcard/apk备份/`（29 个 APK + `LexiLens-git-v1.7.5.bundle` 9.6MB）
- `.git` 体积 51MB，入库 1583 文件（含 18MB `.so`，因 native 编译环境难复现）
- **关键配置：`gc.auto=0`** —— l2s 文件系统下 `git gc` 会毁坏仓库

---

## 三、代码结构

```
app/             UI 层（Compose）
core/model/      Models.kt（MtPerf / Translation / Lang / LangPair）
core/layout/     TextChunker 分块 + 排版还原 + CJK 感知 token 估算
core/ocr/        PP-OCRv6 ONNX 推理
core/mt/         LlamaTranslator + LlamaJni + cpp/llama.cpp + jniLibs 预编译 .so
core/store/      ModelStore 模型商店 + ModelPaths 单一真相源
m0/DECISIONS.md  决策文档（约 6100 行，D-1 ~ D-71）
VERSIONING.md    双轨开发规范（225 行）
```

---

## 四、v1.8.0-exp1 做了什么

1. **Prefill token 估算修复**：`prompt.length/2.5` → `TextChunker.estimateTokens()`
   - 旧公式中英误差**方向相反**：中文低估 2.0 倍、英文高估 1.6 倍
   - 导致中英 token 数顺序完全颠倒 →「中译英 prefill 慢」纯属**显示假象**
2. **`firstTokenOverheadSec` 死循环修复**：原来用 `ttft - promptTokens/prefillTokPerSec` 反推，但后者定义就是 `promptTokens/ttft`，代入**恒等于 0**。新增 `MtPerf.prefillSec` 字段
3. **UI 文案重写**：去掉恒为 0 的「固定开销」→「平均 ms/tok」；Prefill 速度标注「保守下界」
4. **中→英 prompt 优化（实验性）**：ZH→EN 从英文指令（146 字符≈42 tok）改为中文指令（34 字符≈34 tok）
5. 新增 3 个单测锁死「不能改回除以 2.5」，**全项目 143 个测试全绿**

---

## 五、native 层关键事实（极易弄错，务必记牢）

- **native 侧早就在算真实数据和计时，且已编译进 `.so`**：
  ```
  logcat 实测：prompt tokens n=265 head=[...]
              prefill n=265 4148ms 63.9 tok/s
  ```
- 助手曾误判「`.so` 里没有计时代码、需全量重编」——**错的**。根因是用 `super_admin:shell`（ADB）跑 `strings` 时静默失败。
  **规矩：诊断二进制内容必须用 `super_admin:terminal`（proot）**
- `llama_jni.cpp:164-167` 硬拼聊天模板，含两个特殊字符 U+FF5C 和 U+2581
- `.so` 段对齐仍是 4KB（0x1000）；NDK 的 `libc++_shared.so` 已是 16KB（0x4000）

---

## 六、下一步待办

| # | 项 | 状态 |
|---|---|---|
| 1 | **方案 B：让 Kotlin 拿到 native 真实 `nPrompt` + `prefillMs`** | 🟢 **下一步**<br>不需全量重编，只改 `llama_jni.cpp` 一个文件<br>推荐：新增 getter `nativeLastPerf(handle): LongArray`<br>返回 `[nPrompt, prefillMsUs]`，签名只增不改，旧调用不动 |
| 2 | 翻译质量回归（中文指令 vs 英文指令） | 🟡 用户说「待定，之后再测」 |
| 3 | 16KB 对齐（`.so` 段对齐 + APK 存储对齐两层） | ⏸ |
| 4 | H6 兼容模式 / H7 性能模式 / H1 prefill 提速 | ⏸ |
| 5 | GitHub 开源推送 | ⏸ 等 Token |
| 6 | 构建产物清理（889MB） | ⏸ |
| 7 | 项目急救包（keystore 副本） | 🔶 **最紧急风险** |

---

## 七、协作规矩（必须遵守）

- ⚠️ **正式版发布必须等用户明确说「发正式版」**，不许自动 merge `dev → main`
- 发版报告开头用 **「🌟 vX.X 大功告成！」**，含四块：这次做了什么 / 踩到的坑 / 需要你验证的 / 下一步
- **分工边界**：点击、看配色排版是否顺眼 → **用户做**；代码检查、编译、单测、dex/APK 核对、像素级分析、logcat/dumpsys → **助手做**
- 不得用 `input tap` 代为点击

---

## 八、⚠️ Operit 输出截断问题（已定位，含规避规矩）

**结论**：Operit 输出链路遇到以下两个 Unicode 字符会**中途截断**，位置精确可复现：

| 字符 | 码点 | 名称 | 项目内出现 |
|---|---|---|---|
| 全角竖线 | `U+FF5C` | FULLWIDTH VERTICAL LINE | 143 处 |
| 下八分之一块 | `U+2581` | LOWER ONE EIGHTH BLOCK | 46 处 |

**排除法验证**：3000 字纯文本 ✅ / 3000 字代码块 ✅ / 普通代码块 ✅ / 要输出这两个字符 ❌ 必断 / 用户手动发来 ✅ 正常接收
→ 排除上下文超长、Max Token、网关整体故障、输入端解析；锁定**输出方向**的流式解析或渲染。

**永久规避规矩**：
- `U+FF5C` → 写 `[FW-VBAR]`
- `U+2581` → 写 `[LOWER-BLOCK]`

**建议反馈给 Operit 作者**：让 AI 输出这两个字符时，SSE 流式输出在该字符处中断，后续内容全部丢失。输入方向无此问题。日志：`time 2026-11-26 23:18:12 / 23:20:24`，模型 `group/main-cost`。

---

## 九、环境约束备忘

- vivo `pm install` 两种拦截：
  1. `INSTALL_FAILED_ABORTED: User rejected permissions`（需 force-stop 目标 App，焦点不在 NotificationShade）
  2. **SELinux**：`pm install -r /sdcard/...` 被拒（`system_server` 无权读 fuse）→ 必须先 `cp` 到 `/data/local/tmp/` + `chmod 644`
- **proot 的 `/tmp` 与 Android shell 不互通**，传 APK 必须经 `/sdcard` 中转
- `apksigner` 包装脚本在此环境不可用 → 直接用 `java -jar /root/Android/build-tools/36.0.0/lib/apksigner.jar sign`
- 签名参数：`--ks keystore/lexilens-release.jks --ks-pass pass:[REDACTED-OLD-PASSWORD] --ks-key-alias lexilens --key-pass pass:[REDACTED-OLD-PASSWORD]`
- 构建产物缺 manifest，策略仍是 `assembleDebug` + 手工签名
- **验收必检项**（图标事故教训 D-68）：
  1. `zipfile` 列 APK 的 `res/`，确认 `mipmap-anydpi-v26/ic_launcher.xml`（548B）在
  2. **dex 字符串验证**：新增文案在、旧文案消失（防止「大小相同但改动没进包」）