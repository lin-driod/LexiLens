package io.github.programfish.lexilens.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.programfish.lexilens.ui.theme.Spacing

/**
 * 顶部提示条 —— v1.0.3
 *
 * ## 为什么不用 `Snackbar`
 *
 * 原因有两层，第二层才是致命的：
 *
 * ### ① 位置
 *
 * M3 的 `Snackbar` 固定在**屏幕底部**，并且会被底部导航栏 / 手势条压住。
 * 用户希望提示出现在**最上方**（视线首先落到的地方）。
 * 改 Snackbar 的位置要 hack `SnackbarHost` 的 `Modifier`，还得自己算 inset，
 * 不如直接画一个。
 *
 * ### ② 生命周期（真正的坑）
 *
 * 之前的写法是：
 * ```kotlin
 * val message = toastText ?: return          // ← composable 提前 return
 * LaunchedEffect(message) {
 *     onToastShown()                          // ← ViewModel 把 toast 置 null
 *     hostState.showSnackbar(message)         // ← 然后这一行被取消
 * }
 * ```
 * `onToastShown()` 让 `toastText` 变成 null → 这个 composable 走到 `return`，
 * **整个 composable 从组合树里离开** → 它里面的 `LaunchedEffect` 被取消
 * → 正在 suspend 的 `showSnackbar` 直接被打断 → 提示**根本不出现**。
 *
 * 这就是"点了释放按钮，什么反应都没有"的真相。换 key 没用，因为
 * 根因不是 key，而是 **composable 自己被移出了组合树**。
 *
 * ## 现在怎么做的
 *
 * 用一个**自己的状态**驱动显示，完全不依赖 ViewModel 那条消息还存不存在：
 *
 * ```
 * toastText 有值 → [效果A] 复制到本地 visible，同时调用 onToastShown() 清掉源头
 *                  ↓
 *             [效果B] 看到 visible 有值 → 等 1.8s → 清空 visible
 * ```
 *
 * ### ⚠️ 为什么必须是**两个** LaunchedEffect
 *
 * 如果写成"搬运 + 倒计时"放在同一个 effect 里：
 * ```kotlin
 * LaunchedEffect(toastText) {
 *     val msg = toastText ?: return@LaunchedEffect
 *     onToastShown()        // → toastText 变 null → key 变
 *     visible = msg
 *     delay(1800)           // → 这句跟着被取消！
 *     visible = null        // → 永远执行不到 → 提示永不消失
 * }
 * ```
 * 拆开之后：效果 A 因为 key 变化重启多少次，都不影响效果 B 的倒计时。
 * **一个 effect 只做一件事**，这是 Compose 里最容易忽略的纪律。
 */
@Composable
fun TopToastHost(
    toastText: String?,
    onToastShown: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // 本地状态：真正决定"显示什么"的是它，不是 toastText
    var visible by remember { mutableStateOf<String?>(null) }

    // ---- 效果 A：搬运 ----
    // toastText 一有值就搬进本地状态，并立刻让源头清掉。
    //
    // ⚠️ 这里**绝对不能**顺手写倒计时。
    //    onToastShown() 让 toastText 变 null → key 变 → 本协程被取消重启
    //    → 同一协程里的 delay(1800) 一起被取消 → 提示永远不消失。
    LaunchedEffect(toastText) {
        val msg = toastText ?: return@LaunchedEffect
        onToastShown()
        visible = msg
    }

    // ---- 效果 B：倒计时 ----
    // 只依赖 visible。搬运效果重启多少次都与它无关，它只需要
    // "看到有内容了，就负责 N 秒后清掉"。
    //
    // ⚡ v1.7.3：时长从 1800ms 提到 3200ms，且**按内容长度自适应**。
    //   用户反馈「卸载提示根本看不到」—— 除了位置，1.8 秒也太短，
    //   多行信息根本来不及读。现在：
    //     单行（≤ 20 字） → 2.6s
    //     多行/长文       → 4.5s（够读完两三行）
    LaunchedEffect(visible) {
        val msg = visible
        if (msg != null) {
            val dur = if (msg.length > 30 || msg.contains('\n')) 4500L else 2600L
            kotlinx.coroutines.delay(dur)
            visible = null
        }
    }

    AnimatedVisibility(
        visible = visible != null,
        enter = slideInVertically { -it } + fadeIn(),
        exit = slideOutVertically { -it } + fadeOut(),
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = Spacing.lg, vertical = Spacing.sm),
    ) {
        val text = visible ?: ""
        // 按内容判断样式："失败"用 error 色 + 警告图标，其余用 success/中性色
        val isError = text.contains("失败") || text.contains("错误")
        val container = if (isError) {
            MaterialTheme.colorScheme.errorContainer
        } else {
            MaterialTheme.colorScheme.inverseSurface
        }
        val onContainer = if (isError) {
            MaterialTheme.colorScheme.onErrorContainer
        } else {
            MaterialTheme.colorScheme.inverseOnSurface
        }
        val icon = when {
            isError -> Icons.Outlined.WarningAmber
            text.contains("已释放") || text.contains("已") -> Icons.Outlined.CheckCircle
            else -> Icons.Outlined.Info
        }

        Surface(
            shape = RoundedCornerShape(12.dp),
            color = container,
            shadowElevation = 6.dp,
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    // ⚡ v1.7.3：纵向 padding 从 md 缩到 sm。
                    //   多行提示 + md 上下内边距会把条子撑得很高，
                    //   在刘海/挖孔屏上容易顶到状态栏图标区域看不清。
                    .padding(horizontal = Spacing.md, vertical = Spacing.sm),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.Start,
            ) {
                Icon(
                    icon, null, Modifier
                        .size(20.dp)
                        .padding(top = 1.dp),
                    tint = onContainer,
                )
                Spacer(Modifier.width(Spacing.sm))
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = FontWeight.Medium,
                    ),
                    color = onContainer,
                    // ⚡ v1.7.3【关键】最多 3 行，超出省略。
                    //
                    // 【问题】v1.7.2 的卸载提示是 3 行文本（含路径），
                    //   Text 不限行会把 Surface 撑高，再加上 statusBarsPadding，
                    //   整条提示往上顶出可见区域 —— 用户「根本看不到」。
                    //
                    // 【现在】限 3 行 + 省略号，保证高度可控；
                    //   完整信息（含文件路径）走日志面板，那里可以滚动查看。
                    maxLines = 3,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}