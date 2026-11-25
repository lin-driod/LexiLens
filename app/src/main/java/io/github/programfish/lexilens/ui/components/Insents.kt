package io.github.programfish.lexilens.ui.components

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.Composable

/**
 * 系统栏 Insets 的统一约定 —— v1.0.1
 *
 * ## 背景：为什么这里必须显式处理
 *
 * `targetSdk = 35`（Android 15）下，系统**强制开启 edge-to-edge**：
 * 应用默认绘制到状态栏和导航栏**底下**，而 `themes.xml` 里的
 * `statusBarColor` / `navigationBarColor` 已被废弃并**完全忽略**。
 *
 * 后果：
 * ```
 * ┌──────────────────┐
 * │ 19:30  📶 🔋      │  ← 系统状态栏（绘制在最上层，拦截触摸）
 * │ ← 设置            │  ← 我们的返回键，被画在状态栏**下面**
 * └──────────────────┘
 * ```
 * 看起来"重合"，实际上**触摸事件被系统状态栏吃掉了**，所以点不动。
 *
 * ## 谁负责处理
 *
 * | 容器 | 是否自动处理 |
 * |---|---|
 * | `Scaffold` + `TopAppBar` | ✅ TopAppBar 自带 `windowInsets` 参数 |
 * | `Scaffold` + `NavigationBar` | ✅ 同理 |
 * | `Scaffold` + **自定义 topBar Row** | ❌ **必须自己加** |
 * | 裸 `Column`（无 Scaffold） | ❌ **必须自己加** |
 *
 * 我们踩的就是后两种。
 *
 * ## 三种常用组合
 *
 * - [statusBarsOnly]：只要顶部（如自定义顶栏）
 * - [navigationBarsOnly]：只要底部（如自定义底栏）
 * - [contentWithIme]：内容区，同时避让键盘（输入框场景）
 */

/** 顶部系统栏（状态栏）内边距 */
val statusBarsOnly: WindowInsets
    @Composable get() = WindowInsets.statusBars

/** 底部系统栏（导航栏/手势条）内边距 */
val navigationBarsOnly: WindowInsets
    @Composable get() = WindowInsets.navigationBars

/**
 * 内容区需要避让的区域：状态栏 + 导航栏 + **输入法**。
 *
 * 为什么要 union ime：
 * 翻译页有可编辑文本框，键盘弹出时如果只用 navigationBars，
 * 输入框会被键盘整个盖住 —— 用户不知道自己在打什么字。
 */
val contentWithIme: WindowInsets
    @Composable get() = WindowInsets.statusBars.union(WindowInsets.ime)