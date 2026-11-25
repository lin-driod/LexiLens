package io.github.programfish.lexilens.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

/**
 * Lexilens 主题 —— M3 三层组合（Color + Type + Shape）
 *
 * ## 动态取色（Material You）
 *
 * Android 12（API 31）起系统会从壁纸提取 5 组色板，`dynamicLight/DarkColorScheme`
 * 直接用它生成整套 26 角色。这是 M3 的核心特性之一。
 *
 * **但我不默认开启**，原因：
 *   1. 动态色可能抽出**低对比度**的组合（比如浅黄壁纸 → 浅黄主色），
 *      对"拍照识别"这种**要看清文字**的场景不利；
 *   2. 品牌识别度归零 —— 每个用户看到的 Lexilens 都不一样。
 *
 * 所以做成**设置项**（默认关，用户想开再开）。这里先提供 [dynamicColor] 参数。
 *
 * ## 深色模式
 *
 * 旧版硬编码 `darkColorScheme()`（永远深色）。v1.0 改成跟随系统，
 * 但**首次启动默认深色**（见 [DebugViewModel] 的 `pref_dark_mode`）。
 * 这里通过 [darkTheme] 参数由调用方决定。
 */

/** 自定义主题扩展色槽 —— 承载 M3 26 角色之外、但我们确实需要的语义色 */
data class LexilensColors(
    /** 代码/日志区背景（M3 没有这个角色，两种模式下都要保证有对比） */
    val codeSurface: Color,
    /** 代码区文字（底色总是深的，所以两种模式都用浅字） */
    val codeOnSurface: Color,
    /** 已连接/已加载状态（不是 M3 角色，但语义上是"成功"） */
    val success: Color,
    val onSuccess: Color,
)

private val LightExtended = LexilensColors(
    codeSurface = md_light_codeSurface,
    codeOnSurface = md_code_onSurface,
    success = Color(0xFF2E7D32),
    onSuccess = Color(0xFFFFFFFF),
)

private val DarkExtended = LexilensColors(
    codeSurface = md_dark_codeSurface,
    codeOnSurface = md_code_onSurface,
    success = Color(0xFF7BD88F),
    onSuccess = Color(0xFF00390E),
)

/**
 * 通过 `LocalLexilensColors.current` 访问扩展色。
 *
 * 为什么不放进 `MaterialTheme.colorScheme`：那个对象是库定义的 data class，
 * 无法添加字段。CompositionLocal 是 Compose 的标准做法。
 */
val LocalLexilensColors = staticCompositionLocalOf { LightExtended }

private val LightScheme = lightColorScheme(
    primary = md_light_primary,
    onPrimary = md_light_onPrimary,
    primaryContainer = md_light_primaryContainer,
    onPrimaryContainer = md_light_onPrimaryContainer,

    inversePrimary = md_dark_primary,

    secondary = md_light_secondary,
    onSecondary = md_light_onSecondary,
    secondaryContainer = md_light_secondaryContainer,
    onSecondaryContainer = md_light_onSecondaryContainer,

    tertiary = md_light_tertiary,
    onTertiary = md_light_onTertiary,
    tertiaryContainer = md_light_tertiaryContainer,
    onTertiaryContainer = md_light_onTertiaryContainer,

    error = md_light_error,
    onError = md_light_onError,
    errorContainer = md_light_errorContainer,
    onErrorContainer = md_light_onErrorContainer,

    background = md_light_background,
    onBackground = md_light_onBackground,
    surface = md_light_surface,
    onSurface = md_light_onSurface,
    surfaceVariant = md_light_surfaceVariant,
    onSurfaceVariant = md_light_onSurfaceVariant,
    surfaceTint = md_light_primary,

    inverseSurface = md_dark_surface,
    inverseOnSurface = md_dark_onSurface,

    outline = md_light_outline,
    outlineVariant = md_light_outlineVariant,
    scrim = md_light_scrim,

    surfaceBright = md_light_surface,
    surfaceDim = md_light_surfaceContainerHigh,
    surfaceContainer = md_light_surfaceContainer,
    surfaceContainerHigh = md_light_surfaceContainerHigh,
    surfaceContainerHighest = md_light_surfaceContainerHighest,
    surfaceContainerLow = md_light_surfaceContainerLow,
    surfaceContainerLowest = md_light_surfaceContainerLowest,
)

private val DarkScheme = darkColorScheme(
    primary = md_dark_primary,
    onPrimary = md_dark_onPrimary,
    primaryContainer = md_dark_primaryContainer,
    onPrimaryContainer = md_dark_onPrimaryContainer,

    inversePrimary = md_light_primary,

    secondary = md_dark_secondary,
    onSecondary = md_dark_onSecondary,
    secondaryContainer = md_dark_secondaryContainer,
    onSecondaryContainer = md_dark_onSecondaryContainer,

    tertiary = md_dark_tertiary,
    onTertiary = md_dark_onTertiary,
    tertiaryContainer = md_dark_tertiaryContainer,
    onTertiaryContainer = md_dark_onTertiaryContainer,

    error = md_dark_error,
    onError = md_dark_onError,
    errorContainer = md_dark_errorContainer,
    onErrorContainer = md_dark_onErrorContainer,

    background = md_dark_background,
    onBackground = md_dark_onBackground,
    surface = md_dark_surface,
    onSurface = md_dark_onSurface,
    surfaceVariant = md_dark_surfaceVariant,
    onSurfaceVariant = md_dark_onSurfaceVariant,
    surfaceTint = md_dark_primary,

    inverseSurface = md_light_surface,
    inverseOnSurface = md_light_onSurface,

    outline = md_dark_outline,
    outlineVariant = md_dark_outlineVariant,
    scrim = md_dark_scrim,

    surfaceBright = md_dark_surfaceContainerHighest,
    surfaceDim = md_dark_surface,
    surfaceContainer = md_dark_surfaceContainer,
    surfaceContainerHigh = md_dark_surfaceContainerHigh,
    surfaceContainerHighest = md_dark_surfaceContainerHighest,
    surfaceContainerLow = md_dark_surfaceContainerLow,
    surfaceContainerLowest = md_dark_surfaceContainerLowest,
)

/**
 * 应用根主题。
 *
 * @param darkTheme 是否深色。由设置项决定（null = 跟随系统）
 * @param dynamicColor 是否启用动态取色（Android 12+，默认关）
 */
@Composable
fun LexilensTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val canDynamic = dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    val colorScheme = when {
        canDynamic && darkTheme -> dynamicDarkColorScheme(context)
        canDynamic -> dynamicLightColorScheme(context)
        darkTheme -> DarkScheme
        else -> LightScheme
    }

    // 扩展色必须和 colorScheme 同步切换，否则浅色模式下代码块会出现"深底浅字"错配
    val extended = if (darkTheme) DarkExtended else LightExtended

    CompositionLocalProvider(LocalLexilensColors provides extended) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = LexilensTypography,
            shapes = LexilensShapes,
            content = content,
        )
    }
}