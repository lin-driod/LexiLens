package io.github.programfish.lexilens.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.sp

/**
 * Lexilens 排版 —— M3 15 级 baseline
 *
 * ## 为什么必须自定义（不能直接用 `Typography()`）
 *
 * ### ① 中文行高不够
 *
 * M3 默认 `Typography` 的行高是按**拉丁字母**调的（x-height 小，行高可以紧）。
 * 汉字是**全字高**方块，同样的行高会显得**挤成一团**，尤其正文段落。
 *
 * M3 规范把语言按字高分成三档：
 *
 * | 档位 | 代表语言 | 行高调整 |
 * |---|---|---|
 * | Tall | 泰语、天城文 | +10~15% |
 * | **Medium** | **中文、日文、韩文** | **+7%** |
 * | Short | 拉丁字母 | 基准 |
 *
 * 所以这里对每个含大段文字的等级（body 系列 / title 系列）把行高按 +7% 提了。
 *
 * ### ② 旧代码字号违规
 *
 * 旧 UI 用了 9sp / 10sp。**M3 最小是 Label Small = 11sp**，9sp 在高密度屏上几乎看不清，
 * 无障碍放大后还会突破布局。v1.0 全部收敛到 M3 刻度。
 *
 * ## M3 15 级 baseline 速查
 *
 * ```
 * Display   Large 57 / Medium 45 / Small 36      ← 超大数字、空状态
 * Headline  Large 32 / Medium 28 / Small 24      ← 页面级标题
 * Title     Large 22 / Medium 16 / Small 14      ← 区块标题、AppBar
 * Body      Large 16 / Medium 14 / Small 12      ← 正文
 * Label     Large 14 / Medium 12 / Small 11      ← 按钮、标签、辅助信息
 * ```
 *
 * 中文场景的常用组合：
 * - AppBar 标题 → `titleLarge`(22)
 * - 卡片标题 → `titleMedium`(16)
 * - 正文/识别结果 → `bodyMedium`(14) 或 `bodyLarge`(16)
 * - 按钮文字 → `labelLarge`(14)
 * - 辅助说明 → `labelMedium`(12)  ← **旧代码的 10sp 全部升到这里**
 * - 最小允许 → `labelSmall`(11)   ← **旧代码的 9sp 全部升到这里**
 */

/**
 * 中文行高的公共配置。
 *
 * `trim = None` 很关键：默认的 `Trim` 会裁掉首行上方和末行下方的留白，
 * 拉丁字母看着更"紧凑漂亮"，但汉字被裁后会显得**上下贴边**，非常拥挤。
 */
private val ChineseLineHeightStyle = LineHeightStyle(
    alignment = LineHeightStyle.Alignment.Center,
    trim = LineHeightStyle.Trim.None,
)

/** 给某个等级套上中文行高样式，并设定行高 */
private fun TextStyle.cn(lineHeightMultiple: Float = 1.07f) = copy(
    lineHeight = (fontSize.value * lineHeightMultiple).sp,
    lineHeightStyle = ChineseLineHeightStyle,
)

val LexilensTypography = Typography(
    // ---------------- Display（仅空状态/超大数字用） ----------------
    displayLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 57.sp,
        lineHeight = 64.sp,
        letterSpacing = (-0.25).sp,
    ),
    displayMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 45.sp,
        lineHeight = 52.sp,
    ),
    displaySmall = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 36.sp,
        lineHeight = 44.sp,
    ),

    // ---------------- Headline（页面级标题） ----------------
    headlineLarge = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 32.sp,
        lineHeight = 40.sp,
    ).cn(),
    headlineMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 28.sp,
        lineHeight = 36.sp,
    ).cn(),
    headlineSmall = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 24.sp,
        lineHeight = 32.sp,
    ).cn(),

    // ---------------- Title（区块标题 / AppBar） ----------------
    titleLarge = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 22.sp,
        lineHeight = 28.sp,
    ).cn(),
    titleMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 16.sp,
        lineHeight = 24.sp,
        letterSpacing = 0.15.sp,
    ).cn(),
    titleSmall = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp,
    ).cn(),

    // ---------------- Body（正文 —— 最需要中文行高） ----------------
    bodyLarge = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp,
        letterSpacing = 0.5.sp,
    ).cn(1.15f),   // 正文字数多，行高给多一点（M3 建议 Body Large 中文 1.15）
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.25.sp,
    ).cn(1.2f),    // 小字号更需要行高补偿，否则换行后挤在一起
    bodySmall = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.4.sp,
    ).cn(1.25f),

    // ---------------- Label（按钮 / 标签 / 辅助） ----------------
    labelLarge = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.1.sp,
    ).cn(),
    labelMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.5.sp,
    ).cn(1.15f),
    labelSmall = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.5.sp,
    ).cn(1.2f),
)

/**
 * 等宽字体 —— 日志、耗时、文件名、尺寸数字专用。
 *
 * 为什么单独抽出来：这些内容靠**字符宽度一致**来阅读（比如对齐的时间戳、字节数），
 * 用比例字体就会参差不齐。
 */
val MonoTextStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontSize = 12.sp,
    lineHeight = 18.sp,
    letterSpacing = 0.sp,
)