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

## 九、待办（截至 v1.7.5）

| 事项 | 优先级 | 说明 |
|---|---|---|
| 16KB 对齐（`.so` 内部 + APK 内） | 中 | 见 D-67；Android 16 起部分新设备强制 |
| Prefill 速度显示修正 | 中 | 现在用 `字符/2.5` 估算，中英误差方向相反（见 D-69） |
| 中→英 decode 优化 | 低 | 生成量是英→中的 2.3 倍（语言特性，非 bug） |
| H6 兼容模式开关 | 低 | 设置页 |
| H7 性能模式 | 低 | 需 native 加 `affinity_mask` |
| H1 MT prefill 提速 | 低 | |
| GitHub 开源推送 | 等 Token | 需要 GitHub 账号 + PAT |
| 构建产物清理（889MB） | 低 | `app/build`、`core/*/build`、`build-native*` |