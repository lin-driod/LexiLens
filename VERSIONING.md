# LexiLens 版本管理规范

> ⚡ v1.7.5 建立。从这一版起启用**双轨开发**。

---

## 一、两条轨道的定义

| 轨道 | 分支 | 版本号 | 目标 | 可以做什么 |
|---|---|---|---|---|
| **正式版** | `main` | `1.7.5` → `1.7.6` → … | **稳定可用** | 已通过真机验收的改动 |
| **实验版** | `dev` | `1.8.0-exp1` → `-exp2` → … | **验证想法** | 任何激进改动，含可能把 App 改坏的 |

### 一句话规则

> **`dev` 上随便改，验证通过了才 merge 回 `main`。**

---

## 二、日常操作

### 场景 A：改个小东西（正式版）

```bash
git switch main
# ... 改代码 ...
./gradlew lint test          # 必须全绿
git commit -am "v1.7.6: 修 xxx"
git tag -a v1.7.6 -m "..."
```

### 场景 B：试激进想法（实验版）

```bash
git switch dev
# ... 随便改，改坏了也不怕 ...
./gradlew lint test          # 看看能不能救回来
git commit -am "exp: 试试新的 prefill 策略"

# 想在真机上看效果：
#   版本号改成 1.8.0-exp1，packaging 不变，直接装
#   装之前先记下当前正式版 md5，好回退
```

### 场景 C：实验成功了

```bash
git switch main
git merge dev                # 把验证过的改动合进来
./gradlew lint test
# 通过 → commit + tag
```

### 场景 D：实验搞砸了

```bash
git switch dev
git reset --hard HEAD        # 丢弃未提交的改动
# 或者
git checkout main -- .       # 用 main 的内容覆盖
# 或者干脆重来：
git switch main
git branch -D dev && git branch dev
```

### 场景 E：正式版出了紧急 bug

```bash
git switch main
# 修复
./gradlew lint test
git commit -am "v1.7.6-hotfix: xxx"
git tag -a v1.7.6 -m "..."
# 同时把修复同步给 dev
git switch dev
git merge main
```

---

## 三、版本号规则

| 轨道 | 格式 | 例子 |
|---|---|---|
| 正式版 | `1.<minor>.<patch>` | `1.7.5`、`1.7.6`、`1.8.0` |
| 实验版 | `1.<minor>.<patch>-exp<n>` | `1.8.0-exp1`、`1.8.0-exp2` |

**versionCode 换算**：`major*10000 + minor*100 + patch`

```
1.7.5  → 10705
1.8.0  → 10800
```

⚠️ **实验版的 versionCode 必须比正式版大**，否则手机不认它是"升级"。
如果把 `1.8.0-exp1` 设为 `10800`，那 `1.7.6` 就只能是 `10706` —— 会「降级」。
所以实验版建议用独立的大号段：

```
正式版：1.7.5 → 10705
实验版：1.8.0-exp1 → 1_08_00_1 = 1080001（多一位）
```

或者更简单：**实验版版本号永远比当前正式版高一个 minor、versionCode 高位补 1**。

---

## 四、APK 归档命名

从 v1.7.5 起统一：

```
正式版：/sdcard/apk备份/LexiLens_v1.7.5_稳定.apk
实验版：/sdcard/apk备份/LexiLens_v1.8.0-exp1_实验.apk
```

**git tag 与 APK md5 必须一一对应**，tag 注释里写 md5。

---

## 五、每个版本的验收清单（正式版必须过）

```
[ ] ./gradlew lint           → No issues found
[ ] ./gradlew test           → 140 tests / 0 failures
[ ] ./gradlew assembleDebug  → BUILD SUCCESSFUL
[ ] apksigner verify         → v2+v3 通过，CN=Lexilens
[ ] **zipfile 检查 res/**    → adaptive icon 等关键资源都在（D-68 教训）
[ ] pm install               → Success
[ ] 真机启动                 → 无崩溃
[ ] 用户验收关键功能
```

**倒数第 3 条是 v1.7.5 图标事故的产物**：BUILD SUCCESSFUL 不等于「该有的都在」，删/改资源目录后必须验 APK 内容。

---

## 六、⚠️ 环境限制（必须知道）

### proot 的 l2s 文件系统坑

这个工作区跑在 proot + l2s（overlay 变体）上，`git` 有个已知风险：

```
.git/objects/xx/.l2s.tmp_obj_XXXXXX   ← 这些**不是垃圾**，是真实对象的底层表示
```

**绝对不要删这些文件。** v1.7.5 首次建仓时我执行了
`find .git -name '.l2s.tmp_obj_*' -delete`，结果把真实对象删了，仓库变成
`fatal: bad object HEAD`。

**后果**：只能删掉整个 `.git` 重建（源码不受影响，因为工作区文件是另一层）。

**规避措施**（已写入配置）：

```bash
git config gc.auto 0        # 关闭自动 gc
```

- **不要主动跑 `git gc`**
- **不要删 `.git/objects/` 下任何 `.l2s.*` 文件**
- 如果 `git fsck` 报 `bad sha1 file`，**先别动**，可能只是 proot 层的读取问题，
  用 `git log` / `git show` 验证实际能否工作

### keystore 不入库

`keystore/*.jks` 在 `.gitignore` 里（签名密钥绝不提交）。
**但因此必须单独备份** —— 丢了就再也无法覆盖升级同包名安装。

当前密钥：`keystore/lexilens-release.jks`
（RSA 4096 / 30 年 / 别名 `lexilens` / 密码（见 keystore/keystore.properties，不入库））

---

## 七、常用命令速查

```bash
# 看当前在哪个分支
git branch --show-current

# 看改了什么
git status
git diff

# 看历史
git log --oneline --all --graph

# 回到某个正式版（源码风险操作，先 commit 当前改动）
git switch --detach v1.7.5

# 看某文件在某个版本的样子
git show v1.7.5:app/build.gradle.kts

# 查某行是谁改的
git log -p --follow -- path/to/file.kt
```

---

## 八、为什么不用「双 APK」（两个包名）

考虑过 `productFlavors` 出 `.beta` 包名（可同时装），**否决了**：

| 代价 | 数字 |
|---|---|
| 模型要下两份 | 440MB × 2 = **880MB** |
| 私有目录跟着包名走 | `filesDir/models/` 不共享 |
| 每次发版要签两个包 | 时间 ×2 |

**只在真需要 A/B 对比时临时打一个 `.beta`，测完删掉。** 平时一个包，覆盖安装。

---

## 九、GitHub 同步与发布规范（2026-11-28 定，v1.8.0 起生效）

> 仓库：https://github.com/lin-driod/LexiLens （public / Apache-2.0）
> 远端：`origin` = `https://github.com/lin-driod/LexiLens.git`
> 凭据：本机 `~/.git-credentials`（`git config --global credential.helper store`），已配置，**日常 push 无需再输入 token**

### 9.1 三种同步场景

| 场景 | 触发口令 | 执行动作 | 是否需要额外批准 |
|---|---|---|---|
| **日常小迭代** | 用户说「提交一下」/ 正常开发推进 | `git commit` → `git push origin dev` | ❌ 不需要（普通 commit + 推 dev） |
| **正式版发布** | 用户说「发正式版」 | `merge dev → main` → 打 tag → `git push origin main --tags` | ✅ 已有明确口令即可 |
| **测试版发布** | 用户说「发这个测试版」 | 打 tag（如 `v1.9.0-exp1`）→ push tag → 创建 **prerelease** Release + 上传 APK | ⚠️ **必须用户点名哪一版才发** |

### 9.2 铁律：不是每一版都发 Release

**用户 2026-11-28 明确：**
> 「正式版就是每个版本都要发布到 release 里去，测试版也有一部分要发布到 Release 里，但不是全部；只有我说要发布的，才用发布。」

因此：
- **正式版（main 上的版本）**：每个都发 Release（正式 release，`prerelease=false`）
- **测试版（dev 上的 exp 版本）**：**只有用户明确点名的那一版**才发 Release，且必须标 `prerelease=true`
- **未被点名的测试版**：只 commit + push dev，**不发 Release、不打 tag**

### 9.3 Release 三件套（每次发都必须齐）

| # | 内容 | 说明 |
|---|---|---|
| 1 | **APK 附件** | 从 `/sdcard/apk备份/` 取对应版本 APK，文件名规范：`LexiLens-v{版本}-arm64-v8a.apk` |
| 2 | **Release Notes** | 至少含：技术栈、本版亮点、安装步骤（模型商店下载说明） |
| 3 | **tag** | 指向对应 commit；正式版 tag 形如 `v1.8.0`，测试版形如 `v1.9.0-exp1` |

### 9.4 每次 push 后的汇报义务

必须说清四件事（用户 2026-11-28 定的 GitHub 条款）：
1. **改了什么**（文件 / 内容）
2. **在哪个仓库哪个分支**
3. **新 commit SHA**
4. **怎么撤销**（具体命令，不能只说「可以回退」）

### 9.5 禁止事项（红线）

| 禁止 | 原因 |
|---|---|
| 操作除 `lin-driod/LexiLens` 以外的任何仓库 | 项目隔离（用户名下另有 5 个无关仓库） |
| 删除仓库 / 分支 / tag / release | 销毁性操作，必须事前获批 |
| force push / rebase 已推送历史 | 历史改写，必须事前获批 |
| 改仓库可见性（public ↔ private） | 必须事前获批 |
| 把 token 写进任何仓库文件 / commit / 命令行 | 泄露即弃号 |
| 未经点名就发 Release | 用户明确要求「只有我说要发布的才发」 |

### 9.6 凭据管理

- token 存于 `~/.git-credentials`（权限 600），`git config --global credential.helper store`
- **绝不**把 token 拼进 `git remote` URL（会写进 `.git/config`）
- 需要临时用 token 时，通过**文件读取**而非命令行参数（避免 shell 历史留痕）
- 每次用完立即删除临时文件

---