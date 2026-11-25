package io.github.programfish.lexilens.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.programfish.lexilens.ui.theme.LocalLexilensColors
import io.github.programfish.lexilens.ui.theme.Spacing

/**
 * Lexilens 共享 UI 组件
 *
 * 抽出来的目的：**保证同一个语义在不同页面长得一样**。
 * 旧代码里"已安装"徽章在商店页和主页面就是两种画法，用户会觉得不是一个应用。
 */

/**
 * 引擎/模型状态 —— ⚡ v1.1 三态
 *
 * ## 为什么从 `ready: Boolean` 改成枚举
 *
 * 原来只有两态（就绪/未就绪），但用户明确要求**加载失败要显示红色** ——
 * 失败和"还没加载"在语义上是**完全不同**的两件事：
 *
 * | 状态 | 含义 | 用户该做什么 |
 * |---|---|---|
 * | UNLOADED | 还没点加载 | 「加载 OCR」 |
 * | READY | 已加载可用 | 直接用 |
 * | FAILED | 尝试过但失败了 | 看日志 / 换档位 |
 *
 * 如果用 Boolean 表示，FAILED 和 UNLOADED 都是 false，
 * 用户看到灰点根本不知道"是我没点，还是点了坏了"。
 */
enum class EngineState { UNLOADED, READY, FAILED }

/**
 * 状态徽章 —— 表示某个能力是否就绪（OCR 引擎 / 翻译引擎）。
 *
 * ## 语义色映射（⚡ v1.1 三态：绿 / 灰 / 红）
 *
 * | 状态 | 圆点色 | 容器色 |
 * |---|---|---|
 * | 就绪 ✅ | **绿色**（自定义 success） | success 的淡底 |
 * | 未加载 ⚪ | 灰（onSurfaceVariant） | surfaceContainerHighest |
 * | 失败 ❌ | **红**（error） | errorContainer |
 *
 * 「绿 = 通、红 = 断、灰 = 未知」是**通用工程直觉**（仪表盘、服务器状态页都这样），
 * 不需要学习成本。M3 的 `secondaryContainer` 太素，用户一眼看不出"到底好了没"。
 */
@Composable
fun StatusBadge(
    label: String,
    state: EngineState,
    modifier: Modifier = Modifier,
) {
    // 圆点颜色 = 状态色；容器 = 该色的淡底
    val dotColor = when (state) {
        EngineState.READY -> LocalLexilensColors.current.success
        EngineState.FAILED -> MaterialTheme.colorScheme.error
        EngineState.UNLOADED -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val bg = when (state) {
        EngineState.READY -> LocalLexilensColors.current.success.copy(alpha = 0.16f)
        EngineState.FAILED -> MaterialTheme.colorScheme.errorContainer
        EngineState.UNLOADED -> MaterialTheme.colorScheme.surfaceContainerHighest
    }
    val fg = when (state) {
        EngineState.READY -> LocalLexilensColors.current.success
        EngineState.FAILED -> MaterialTheme.colorScheme.onErrorContainer
        EngineState.UNLOADED -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Row(
        modifier = modifier
            .background(bg, CircleShape)
            .padding(horizontal = Spacing.sm, vertical = Spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 状态圆点：比纯文字更快识别（形状 + 颜色双编码）
        Box(
            Modifier
                .size(7.dp)
                .background(dotColor, CircleShape)
        )
        Spacer(Modifier.width(Spacing.xs))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = fg,
        )
    }
}

/** 兼容旧调用：Boolean 简写（ready=true → READY，false → UNLOADED） */
@Composable
fun StatusBadge(
    label: String,
    ready: Boolean,
    modifier: Modifier = Modifier,
) = StatusBadge(
    label = label,
    state = if (ready) EngineState.READY else EngineState.UNLOADED,
    modifier = modifier,
)

/**
 * 区块卡片 —— 页面里"一组相关信息"的标准容器。
 *
 * ## 为什么用 `Card` + `surfaceContainerLow`
 *
 * M3 里卡片的层级靠 **surface 容器色**表达，不是靠阴影。
 * 旧代码用 `Card(colors = ... surfaceVariant)` 有点偏灰，
 * `surfaceContainerLow` 更贴近规范（比页面底色略亮/略暗，不刺眼）。
 *
 * @param title 可选的卡片标题
 * @param action 可选的右上角动作（如"刷新"）
 */
@Composable
fun SectionCard(
    modifier: Modifier = Modifier,
    title: String? = null,
    action: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
    ) {
        Column(Modifier.padding(Spacing.cardInner)) {
            if (title != null || action != null) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (title != null) {
                        // ⚡ v1.0.2：标题要"一眼能找到"。
                        //
                        // 【原来】titleMedium（16sp/500），和正文 bodyLarge（16sp/400）
                        //   几乎一样大 —— 卡片一多，标题就"溶"进正文里了，
                        //   用户扫视时找不到分界。
                        //
                        // 【现在】三重强化：
                        //   ① 字号提到 titleLarge（22sp），与正文拉开 6sp
                        //   ② 字重 Bold，即使色弱也能靠粗细区分层级
                        //   ③ 颜色用 primary（品牌蓝青），形成"区块锚点"
                        //      —— M3 允许 SectionHeader 用 primary，这是强调层级
                        //         而不是替代 body 文字色（body 仍用 onSurface）
                        Text(
                            text = title,
                            style = MaterialTheme.typography.titleLarge.copy(
                                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                            ),
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    action?.invoke()
                }
                Spacer(Modifier.height(Spacing.md))
            }
            content()
        }
    }
}


/** 极简分隔线 —— 用 `outlineVariant` 而非纯灰，两种模式下都协调 */
@Composable
fun ThinDivider(modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(MaterialTheme.colorScheme.outlineVariant)
    )
}