package io.github.programfish.lexilens.ui.theme

import androidx.compose.ui.graphics.Color

/**
 * Lexilens 配色 —— M3 标准 26 角色
 *
 * ## 设计取向
 *
 * 应用是「拍照 → 识别 → 翻译」工具，语义是**看与转换**。
 * 因此主色选**蓝青色系**（视觉上接近镜头/水/光，与我们已有的蓝色预览框协调），
 * 第三色用**暖橙**强调"拍照"这个核心动作。
 *
 * ## 为什么错误色不换
 *
 * M3 规范明确：**error 系列是静态色**，不随品牌色变化。
 * 用户对红色的认知是跨应用的，改成"品牌红"反而破坏可用性。
 *
 * ## 关于深色默认
 *
 * 上一版是硬编码 `darkColorScheme()`（永远深色）。v1.0 改成**跟随系统**，
 * 但**首次启动默认深色**（拍照识别的场景常在夜间/室内弱光，深色不刺眼）。
 *
 * ## 可选：动态取色（Material You）
 *
 * Android 12+ 可跟壁纸走（见 [Theme.kt]）。下面是**低版本 fallback**，
 * 也是"关闭动态取色"时的默认方案。
 */

// ---------------- Light ----------------
//
// ⚡ v1.5.2：把整组蓝系的**色相**从 197° 拉到 212°。
//
// 用户反馈：「我把动态取色关掉之后，主体还是蓝的，就是这个蓝有点发青发绿。」
//
// 数据印证：原 `primary = #00658F` 的 HSL 色相是 **197.6°**，
// 属"青蓝(teal)"区间 —— 而标准蓝都在 210° 左右：
//   Material Blue 700 #1976D2 → 209.8°
//   iOS 蓝            #007AFF → 211.3°
// 197° 比它们低了 12~14 度，肉眼就是"偏青、偏绿"。
//
// 现在整组统一到 **212°**（纯正蓝），同时保持原有明度层次：
// 背景 #F8FAFB / 卡片 #EFF2F5 / 分隔 #E6EAEF 逐级加深 3 个百分点，
// 这样"卡片能看出边界"（原方案 #F7F9FC vs #F1F4F8 只差 6 级，几乎看不出）。
val md_light_primary = Color(0xFF004CA3)              // H212 纯正蓝（原 #00658F H197 偏青）
val md_light_onPrimary = Color(0xFFFAFCFF)
val md_light_primaryContainer = Color(0xFFCCE4FF)     // 淡蓝底（模型商店分组框）
val md_light_onPrimaryContainer = Color(0xFF00244C)
val md_light_secondary = Color(0xFF5A6572)
val md_light_onSecondary = Color(0xFFFFFFFF)
val md_light_secondaryContainer = Color(0xFFDEE5ED)
val md_light_onSecondaryContainer = Color(0xFF121E2B)
val md_light_tertiary = Color(0xFF9A4A00)
val md_light_onTertiary = Color(0xFFFFFFFF)
val md_light_tertiaryContainer = Color(0xFFFFDCC6)
val md_light_onTertiaryContainer = Color(0xFF311300)
val md_light_error = Color(0xFFBA1A1A)
val md_light_onError = Color(0xFFFFFFFF)
val md_light_errorContainer = Color(0xFFFFDAD6)
val md_light_onErrorContainer = Color(0xFF410002)
val md_light_background = Color(0xFFF8FAFB)
val md_light_onBackground = Color(0xFF161B22)
val md_light_surface = Color(0xFFF8FAFB)
val md_light_onSurface = Color(0xFF161B22)
val md_light_surfaceVariant = Color(0xFFE6EAEF)
val md_light_onSurfaceVariant = Color(0xFF3D4651)
val md_light_outline = Color(0xFF6A7481)
val md_light_outlineVariant = Color(0xFFC0C6CE)
val md_light_scrim = Color(0xFF000000)
// M3 的 5 级 Surface 容器（v1.0 必备，卡片/导航区全靠它分层）
val md_light_surfaceContainerLowest = Color(0xFFFFFFFF)
val md_light_surfaceContainerLow = Color(0xFFEFF2F5)
val md_light_surfaceContainer = Color(0xFFE6EAEF)
val md_light_surfaceContainerHigh = Color(0xFFDDE2E9)
val md_light_surfaceContainerHighest = Color(0xFFD5DAE2)

// ---------------- Dark ----------------

val md_dark_primary = Color(0xFF87CEFF)
val md_dark_onPrimary = Color(0xFF003548)
val md_dark_primaryContainer = Color(0xFF004C6B)
val md_dark_onPrimaryContainer = Color(0xFFC7E7FF)

val md_dark_secondary = Color(0xFFB6C9D9)
val md_dark_onSecondary = Color(0xFF21333F)
val md_dark_secondaryContainer = Color(0xFF374956)
val md_dark_onSecondaryContainer = Color(0xFFD2E5F5)

val md_dark_tertiary = Color(0xFFFFB784)
val md_dark_onTertiary = Color(0xFF522300)
val md_dark_tertiaryContainer = Color(0xFF763500)
val md_dark_onTertiaryContainer = Color(0xFFFFDCC6)

val md_dark_error = Color(0xFFFFB4AB)
val md_dark_onError = Color(0xFF690005)
val md_dark_errorContainer = Color(0xFF93000A)
val md_dark_onErrorContainer = Color(0xFFFFDAD6)

val md_dark_background = Color(0xFF101417)
val md_dark_onBackground = Color(0xFFE0E3E7)
val md_dark_surface = Color(0xFF101417)
val md_dark_onSurface = Color(0xFFE0E3E7)
val md_dark_surfaceVariant = Color(0xFF40484D)
val md_dark_onSurfaceVariant = Color(0xFFC0C8CD)
val md_dark_outline = Color(0xFF8A9297)
val md_dark_outlineVariant = Color(0xFF40484D)
val md_dark_scrim = Color(0xFF000000)

val md_dark_surfaceContainerLowest = Color(0xFF0B0F12)
val md_dark_surfaceContainerLow = Color(0xFF181C1F)
val md_dark_surfaceContainer = Color(0xFF1C2023)
val md_dark_surfaceContainerHigh = Color(0xFF262A2E)
val md_dark_surfaceContainerHighest = Color(0xFF313538)

// ---------------- 语义扩展色（不属于 M3 26 角色，但我们需要）----------------

/**
 * 代码/日志区背景。
 *
 * M3 没有"代码块"角色。用 `surfaceContainerLowest` 在深色下够暗，
 * 但浅色下 `surfaceContainerLowest` 是纯白，代码块看不出边界。
 * 所以单独定义，保证**两种模式下都有对比**。
 */
val md_light_codeSurface = Color(0xFF1E2226)
val md_dark_codeSurface = Color(0xFF0A0D10)

/** 代码块内文字（两种模式都用浅色，因为底色总是深的） */
val md_code_onSurface = Color(0xFFD8DEE4)