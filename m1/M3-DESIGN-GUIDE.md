# Material 3 设计规范速查（F 阶段执行依据）

> 来源：https://m3.material.io/ 官方文档，2026-11 查阅
> 目的：F 阶段重构 UI 时的**唯一权威依据**，避免"看着像 M3 但不对劲"

---

## 零、先说一个重要前提：M3 Expressive（2025 年 5 月更新）

Google 在 2025 年 5 月发布了 **M3 Expressive** 更新，改了不少东西。
**如果我们照着旧教程做，会做出"过时"的 M3。**

### 受影响的关键变更

| 组件 | 变更 |
|---|---|
| **App bar** | 原 `TopAppBar` 改名为 **`AppBar`**。**Medium/Large 版本不再推荐**，改用 `Medium flexible` / `Large flexible`（更矮、标题更大、支持副标题、可换行、可居中） |
| **FAB** | **Small FAB 不再推荐**。新增 Medium FAB。颜色体系改名：`Surface` 色 FAB 不再推荐 |
| **Typography** | 新增 **15 个 emphasized 样式**（比 baseline 更粗），与原有 15 个 baseline 并列 |

> ⚠️ **对我们的影响**：Compose Material3 库的版本需要够新才能用这些。
> 如果库版本旧，就退回使用 Small AppBar + FAB 的经典写法（也合规，只是不是最新表达）。

---

## 一、颜色（Colors）

### 1.1 26 个标准颜色角色，分 6 组

| 组 | 角色 | 用途 |
|---|---|---|
| **Primary** | `primary` / `onPrimary` / `primaryContainer` / `onPrimaryContainer` | **最重要**的元素：FAB、高强调按钮、激活态 |
| **Secondary** | `secondary` / `onSecondary` / `secondaryContainer` / `onSecondaryContainer` | **次强调**：筛选 Chip、导航图标选中态、次要按钮 |
| **Tertiary** | `tertiary` / `onTertiary` / `tertiaryContainer` / `onTertiaryContainer` | **点缀强调**：Badge、输入框等小元素 |
| **Error** | `error` / `onError` / `errorContainer` / `onErrorContainer` | 错误状态（**静态色**，不随动态取色变） |
| **Surface** | 见下 | 背景、容器 |
| **Outline** | `outline` / `outlineVariant` | 边框、分隔线 |

### 1.2 Surface 系列（M3 新增，很重要）

```
surface                    默认背景
surfaceContainerLowest     最低强调容器
surfaceContainerLow        低强调容器
surfaceContainer           默认容器        ← 卡片、导航区
surfaceContainerHigh       高强调容器
surfaceContainerHighest    最高强调容器
onSurface                  任意 surface 上的文字/图标
onSurfaceVariant           低强调文字/图标
```

**最常见的组合**：
- 页面背景 = `surface`
- 导航条 / 卡片 = `surfaceContainer`
- 正文 = `onSurface`
- 辅助文字 = `onSurfaceVariant`

### 1.3 命名规则（背下来）

| 前缀/后缀 | 含义 |
|---|---|
| `on*` | 叠在对应父色**上面**的文字/图标色（如 `onPrimary` 是写在 `primary` 上的字） |
| `*Container` | **前景元素的填充色**（按钮底色）。**不能用于文字或图标** |
| `*Variant` | 非 variant 版本的**低强调替代** |

### 1.4 配对规则（Do / Don't）

**✅ Do**：只在"预期配对"里用色
```
primary 底 + onPrimary 字
secondaryContainer 底 + onSecondaryContainer 字
surface 底 + onSurface 字
```

**❌ Don't**：乱配会破坏对比度可访问性（低于 3:1）
```
primary 底 + primaryContainer 字   ← 看不清
secondaryContainer 底 + onSurface 字 ← 看不清
```

> **当前的错误**：我们在 `Chip()` 里硬编码了 `Color(0xFF2E7D32)` / `Color(0xFF8D2A2A)`，
> 这两个既不是 M3 角色色，也没有对应 on 色。**F 阶段必须改成角色色**。

---

## 二、形状（Shape）

### 2.1 10 级圆角刻度

| 级别 | 圆角 | 典型用途 |
|---|---|---|
| None | 0dp | — |
| Extra small | **4dp** | 小 Chip、小标签 |
| Small | **8dp** | 卡片（信息密集） |
| Medium | **12dp** | **默认卡片**、小 FAB |
| Large | **16dp** | 大卡片、Dialog |
| Large increased | 20dp | — |
| Extra large | **28dp** | BottomSheet、大容器 |
| Extra large increased | 32dp | — |
| Extra extra large | 48dp | — |
| **Full** | 完全圆角 | **按钮默认**（M3 按钮是全圆角！） |

### 2.2 关键规则：光学圆角（Optical Roundness）

**嵌套圆角时，内外半径必须不同**，否则视觉不平衡：

```
外半径 - 内边距 = 内半径
例：48dp - 14dp = 34dp
```

> **当前的错误**：我们卡片用 `RoundedCornerShape(8.dp)`，里面按钮又用默认全圆角，
> 嵌套关系混乱。F 阶段要按刻度统一。

### 2.3 组件到形状的默认映射（M3 规定）

| 组件 | 默认形状 |
|---|---|
| **Button（填充）** | **Full（全圆角）** |
| Filled Tonal Button | Full |
| Outlined Button | Full |
| Card（elevated/filled/outlined） | **Medium（12dp）** |
| TextField（filled） | Extra small (4dp) top / None bottom |
| TextField（outlined） | Extra small (4dp) |
| Dialog | Extra large (28dp) |
| Bottom Sheet | Extra large (28dp) top only |
| Chip | Small (8dp) 或 Full（视类型） |
| Navigation Bar | None |

> **注意**：M3 的按钮**默认是全圆角**，不是 M2 的 4dp。
> 我们现在的 `OutlinedButton` / `Button` 用默认值是对的，但 `Surface + clickable` 自绘的复制按钮（`ResultBox`）用的是 `RoundedCornerShape(6.dp)` —— **6dp 不在刻度上**，要改成 `Small(8dp)` 或 `Full`。

---

## 三、排版（Typography）

### 3.1 15 级 baseline + 15 级 emphasized

从大到小：

| 级别 | 典型字号 | 用途 |
|---|---|---|
| **Display Large/Medium/Small** | 57 / 45 / 36sp | 超大标题（很少用） |
| **Headline Large/Medium/Small** | 32 / 28 / 24sp | 页面大标题 |
| **Title Large/Medium/Small** | 22 / 16 / 14sp | 区块标题、AppBar 标题 |
| **Body Large/Medium/Small** | 16 / 14 / 12sp | **正文** |
| **Label Large/Medium/Small** | 14 / 12 / 11sp | 按钮、Chip、标签 |

**Emphasized 版本**：同级别但**更粗**，用于：
- 选中的列表项
- 未读消息
- 按钮（主要动作）
- 徽章

> **当前的错误**：我们的字号是随意定的（9sp / 10sp / 11sp / 12sp / 13sp）。
> M3 的 Label Small 是 **11sp** 最小，**我们用 9sp 已经低于规范**。
> F 阶段必须收敛到规范的 15 级刻度里。

### 3.2 语言行高

M3 会按语言自动调整行高：
- **中文属于 Medium（+7% 行高）**
- 所以中文界面行高要比英文宽松一点

### 3.3 字体

- 默认 **Roboto**
- 品牌字体可用于 Headline / Display（表达性）
- 正文字体用于 Body / Label（可读性）

> 我们目前没定义 `Type.kt`，用的是 Compose 默认。
> F 阶段要么显式定义，要么至少确认默认值够用。

---

## 四、AppBar

### 4.1 四个变体（M3 Expressive 后）

| 变体 | 说明 |
|---|---|
| **Search app bar** | 2025 新增，内含搜索框，可开 search view |
| **Small** | 标准高度，**推荐用于大多数场景** |
| **Medium flexible** | 替代旧 Medium，更矮、标题更大 |
| **Large flexible** | 替代旧 Large |

**Small AppBar 在 2025 更新里获得的能力**：
- 可加副标题
- 文字可居中
- 可放更多灵活元素（图片、填充按钮）

### 4.2 关键差异（相对 M2）

| M2 | M3 |
|---|---|
| 滚动时**加阴影**抬高 | 滚动时**填充色变化**来区分，**不用阴影** |
| 字号较小 | **字号更大** |
| 高度较高 | **高度更矮** |

### 4.3 内容原则

> **Focus on describing the current page and provide 1–2 essential actions**

- 标题描述**当前页面**，不是 App 名
- 最多 **1~2 个**核心操作（其余进 overflow）

> **当前的问题**：我们 AppBar 标题是 `"SnapLingo 验证"` —— App 名不该放这。
> 正式版应该是「首页」无标题或「翻译」，结果页是「翻译结果」。

---

## 五、FAB

### 5.1 使用原则

> **Use a FAB for the most common or important action on a screen**

- 每个屏幕**最多一个** FAB
- 图标必须**清晰易懂**
- 内容滚动时 FAB **保持可见**

### 5.2 三个尺寸（M3 Expressive 后）

| 尺寸 | 说明 |
|---|---|
| **Small** | ❌ **2025 起不再推荐** |
| **FAB**（标准） | ✅ 最常用 |
| **Medium** | ✅ 2025 新增 |
| **Large** | ✅ 用于强调 |

### 5.3 颜色

| 类型 | 状态 |
|---|---|
| `Primary container` | ✅ 推荐（原叫 Primary） |
| `Secondary container` | ✅ |
| `Tertiary container` | ✅ |
| `Surface` | ❌ 2025 起不再推荐 |

### 5.4 形状

M3 的 FAB **不是纯圆**，是有圆角的方块（`Large(16dp)` 圆角）。
M2 的 FAB 是圆形 + 阴影。

> **我们的场景**：首页的"拍照翻译"按钮**非常适合用 Large FAB**（或者用一个大号的 `ExtendedFAB` 带文字）。
> 这比我原先设想的"一个大按钮"更符合 M3 规范。

---

## 六、给 SnapLingo F 阶段的执行清单

### 6.1 颜色（必须改）

| 现状 | 改成 |
|---|---|
| `MaterialTheme(colorScheme = darkColorScheme())` 用默认 | **定义完整 ColorScheme**（primary/secondary/tertiary/surface 全套） |
| `Chip()` 硬编码 `Color(0xFF2E7D32)` / `Color(0xFF8D2A2A)` | 改用 `primaryContainer` / `errorContainer` 角色色 |
| `Color(0xFF101010)` 日志底色 | `surfaceContainerLowest` |
| `Color(0xFF4A4A4A)` 已安装徽章 | `surfaceContainerHighest` + `onSurfaceVariant` |

### 6.2 形状（必须改）

| 现状 | 改成 |
|---|---|
| 卡片 `RoundedCornerShape(8.dp)` | **Medium = 12dp**（M3 Card 默认） |
| 卡片内 `RoundedCornerShape(4.dp)` | 注意**光学圆角**（外 12 - padding 8 = 内 4 ✅ 其实对） |
| `RoundedCornerShape(6.dp)` 复制按钮 | 改成 **Full**（按钮默认）或 **Small = 8dp** |
| Dialog 默认 | **Extra large = 28dp** |

### 6.3 排版（必须改）

| 现状 | 改成 |
|---|---|
| `fontSize = 9.sp` | **Label Small = 11sp**（最小） |
| `fontSize = 10.sp` / `11.sp` 混用 | 收敛到 **Label Medium = 12sp** |
| `fontSize = 12.sp` 按钮文字 | **Label Large = 14sp** |
| `fontSize = 13.sp` 标题 | **Title Small = 14sp** 或 **Title Medium = 16sp** |
| `fontSize = 18.sp` AppBar | **Title Large = 22sp** |
| 随意加 `fontWeight` | 用 `MaterialTheme.typography.*` |

### 6.4 AppBar / FAB / 结构

| 现状 | 改成 |
|---|---|
| AppBar 标题 `"SnapLingo 验证"` | 首页无标题（就是内容）/ 结果页 `"翻译结果"` |
| 首页是"按钮 + 一堆控件" | **单个 Large FAB**（拍照）+ 次要"从相册选择"文字按钮 |
| 三个 Tab（流程/商店/日志） | 首页单页 + 设置入口（商店进设置） |

### 6.5 间距（Spacing）

M3 用 **4dp 网格系统**，常用值：
```
4 / 8 / 12 / 16 / 24 / 32 / 48 / 64
```

页面边距：**16dp**（手机）
区块间距：**24dp**
元素内间距：**8dp / 12dp / 16dp**

> 我们目前用 **10dp** 页面边距 —— 不在网格上，改成 **16dp**。

---

## 七、Compose 库能力边界（✅ 已实测确认，2026-11-21）

### 7.1 版本实测结果

| 项 | 实测值 | 依据 |
|---|---|---|
| `composeBom` | **2026.01.01** | `gradle/libs.versions.toml:11` |
| 解析出的 `material3` | **1.4.0** | `gradlew dependencyInsight` 实跑输出 |
| `compileSdk` / `targetSdk` | 35 / 35 | `app/build.gradle.kts` |
| `minSdk` | **26** | 同上 |

### 7.2 我们**能用**的 M3 Expressive 特性 ✅

从 `material3-android-1.4.0.aar` 的 `classes.jar` 里逐个符号核实（不是猜的）：

| 特性 | 状态 | 证据 |
|---|---|---|
| **Medium flexible / Large flexible AppBar** | ✅ **可用** | `AppBarKt` 里有 `MediumFlexibleTopAppBar-eXZ4JBQ`、`LargeFlexibleTopAppBar-eXZ4JBQ` |
| **Expressive 主题** | ✅ 可用 | 存在 `ExpressiveTheme`、`ExpressiveMotionSchemeImpl`、`MotionScheme` |
| **Medium FAB** | ✅ 可用 | 存在 `FabMediumTokens`（含 `ContainerHeight/Width/IconSize`） |
| **FAB 尺寸 token** | ✅ 齐全 | `FabSmallTokens` / `FabMediumTokens` / `FabLargeTokens` / `FabBaselineTokens` |
| **M3 形状 key** | ✅ 可用 | 存在 `ShapeKeyTokens`、`MotionSchemeKeyTokens` |
| **FlexibleBottomAppBar** | ✅ 可用 | `AppBarKt` 里有 `FlexibleBottomAppBar-wBhsO_E` |

> **结论：基础库完全够用，F 阶段可以直接上 Medium flexible AppBar + Medium/Large FAB，不用降级。**

### 7.3 我们**用不了**的（1.4.0 还没落地）❌

| 特性 | 状态 | 说明 |
|---|---|---|
| `ToggleButton` / `ButtonGroup` | ❌ **不存在** | `classes.jar` 中 `material3/ToggleButton` 命中 **0**；仅有 `tokens/ButtonGroupSmallTokens` 这种内部 token 类，**没有公开 Composable** |
| `LoadingIndicator` | ❌ 不存在 | 只有 `tokens/LoadingIndicatorTokens`，无公开 Composable |
| `MaterialShapes`（cookie 等形状） | ❌ 不存在 | 符号表里查不到 |
| `FloatingActionButtonMenu` | ❌ 不存在 | 同上 |

> ⚠️ **这些是 M3 Expressive 里 2025 下半年才公布的新组件，要到 material3 1.5.x+ 才有。**
> **F 阶段设计时不要用 ToggleButton / LoadingIndicator**，否则编译不过。
> 需要「分段选择」时，用 `SegmentedButton`（1.4.0 已有）或传统 `FilterChip` 替代。

### 7.4 意外发现：项目里有**两套**主题，且都没被使用 ⚠️

```
app/src/main/java/com/java/myapplication/ui/theme/
    ├── Color.kt      ← Android Studio 新建项目的默认模板
    ├── Theme.kt      ← 默认模板（MaterialTheme + darkColorScheme）
    └── Type.kt       ← 默认模板
```

- 这是 **Android Studio 工程模板自带**的，包名还停留在 `com.java.myapplication`，属于**历史残留**。
- 真正在用的只有 `MainActivity.kt:48`：
  ```kotlin
  MaterialTheme(colorScheme = darkColorScheme()) { ... }
  ```
  **直接调用了库的默认 `darkColorScheme()`，连上面的模板 Theme.kt 都没用。**
- 也就是说：**当前项目实际上没有任何自定义主题**，全是库默认值。

> **F 阶段第一步**：删掉 `com/java/myapplication/ui/theme/` 这套模板残留，
> 在 `io.github.programfish.snaplingo/ui/theme/` 下重建 `Color.kt` / `Type.kt` / `Shape.kt` / `Theme.kt`。

### 7.5 三个原待确认项的最终结论

| # | 问题 | 结论 |
|---|---|---|
| ① | `composeBom` 是否支持 M3 Expressive？ | ✅ **支持大部分**（flexible AppBar / Medium FAB / MotionScheme），**但缺 ToggleButton / LoadingIndicator / MaterialShapes** |
| ② | 是否启用**动态取色**（Material You）？ | ✅ **建议启用**。`minSdk = 26`，动态取色需 **Android 12（API 31）**，用 `Build.VERSION.SDK_INT >= 31` 做分支即可，低版本回退到自定义配色。这是 M3 的核心特性，**且对拍照翻译这种"工具类 App"能显著提升质感** |
| ③ | 是否自定义 `Type.kt`？ | ✅ **要**。原因：现用 9sp/10sp 已违反 M3 最小 11sp；中文需要按 Medium 语言高度（+7% 行高）；默认 `Typography()` 的 `bodyLarge` 是 16sp，中文行高偏挤 |
| ④ | 是否自定义 `Shapes.kt`？ | ✅ **要**，但**轻量**。只需覆盖 5 个槽位（`extraSmall 4` / `small 8` / `medium 12` / `large 16` / `extraLarge 28`），不用自造刻度 |

### 7.6 F 阶段配色方案建议

**双层策略**（兼顾"现代感"与"可控性"）：

```
Android 12+ → dynamicLightColorScheme(context) / dynamicDarkColorScheme(context)
              ↑ 跟用户壁纸走，原生 M3 体验
Android 8~11 → 我们的自定义 fallback 配色
```

自定义 fallback 建议（贴合"翻译 / 相机"语义，避开默认紫）：
- **Primary** → 蓝绿色系（`#00658F` 一类，与"鱼/水"的视觉识别一致）
- **Tertiary** → 暖橙色，用于"拍照"这个核心动作的强调
- **Error** → 保持库默认 `error`（规范要求错误色不随品牌变）

---

## 八、参考资料

| 主题 | URL |
|---|---|
| 颜色角色 | https://m3.material.io/styles/color/roles |
| 形状刻度 | https://m3.material.io/styles/shape/corner-radius-scale |
| 排版刻度 | https://m3.material.io/styles/typography/type-scale-tokens |
| App bar | https://m3.material.io/components/top-app-bar/overview |
| FAB | https://m3.material.io/components/floating-action-button/overview |
| Compose 实现 | https://developer.android.com/develop/ui/compose/designsystems/material3 |

---

## 九、F 阶段 UI 重构执行顺序（建议）

> 依据第七节的实测能力边界，调整为**不会踩空**的顺序。

| 步骤 | 内容 | 产出 |
|---|---|---|
| **F0** | 清理 `com/java/myapplication/ui/theme/` 模板残留，在 `io.github.programfish.snaplingo/ui/theme/` 重建 `Color.kt` / `Type.kt` / `Shape.kt` / `Theme.kt`（含动态取色 + fallback） | 主题层，所有后续页面直接受益 |
| **F1** | 首页骨架：`Scaffold` + `MediumFlexibleTopAppBar`（副标题"拍照即译"）+ **Large FAB（拍照）** + `OutlinedButton`（从相册） | 产品雏形可见 |
| **F2** | CameraX 拍照页 | 真实取景 → Bitmap |
| **F3** | 结果页：原图 → 译文卡片（用 `surfaceContainer`）+ 原文可编辑 `OutlinedTextField` | 核心闭环 |
| **F4** | 模型管理页（E 阶段已有，只做皮肤替换） | 统一视觉 |
| **F5** | 设置页：把"验证面板"收进「设置 → 调试」 | 正式化 |
| **F6** | 图标 / 启动页 / 深色模式切换 | 可交付 |

> 验证面板（现有 MainActivity 那一大坨）**先保留**，F5 才收进设置。

---

## 十、⚠️ 一条重要设计约束（1.4.0 限制）

**不要在设计稿里画以下组件，编译不过：**
- `ToggleButton` / `ButtonGroup`（M3 Expressive 新组件）
- `LoadingIndicator`（新的加载指示器）
- `MaterialShapes`（cookie / clover 等装饰形状）
- `FloatingActionButtonMenu`（FAB 展开菜单）

**替代方案：**
| 想要的效果 | 1.4.0 的替代 |
|---|---|
| 分段选择（如「中→英 / 英→中」切换） | `SegmentedButton` 或 `FilterChip` 组 |
| 加载指示器 | `CircularProgressIndicator` / `LinearProgressIndicator` |
| FAB 展开菜单 | `ModalBottomSheet` 或 `DropdownMenu` |
| 装饰性形状 | `RoundedCornerShape` + `MaterialTheme.shapes` |