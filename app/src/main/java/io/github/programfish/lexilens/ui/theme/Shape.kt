package io.github.programfish.lexilens.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

/**
 * Lexilens 形状 —— M3 5 槽位
 *
 * ## M3 形状刻度（10 级）
 *
 * ```
 * None 0 | ExtraSmall 4 | Small 8 | Medium 12 | Large 16
 * ExtraLarge 28 | Full(圆形/胶囊)
 * ```
 *
 * Design token 里还有 20 / 32 / 48，但**Compose 的 `Shapes` 只有 5 个槽位**，
 * 覆盖最常见的层级即可。需要 28dp 时直接用 `MaterialTheme.shapes.extraLarge`。
 *
 * ## 默认值与我们的一致性
 *
 * M3 默认就是 `4 / 8 / 12 / 16 / 28` —— 所以我们**不需要改**，
 * 但显式写出来有两个好处：
 *   1. 代码里 `MaterialTheme.shapes.medium` 一眼能查到是 12dp
 *   2. 以后想全局调整（比如统一更圆润）只改这一处
 *
 * ## ⚠️ 光学圆角规则（设计时最容易忽略）
 *
 * 嵌套容器时，**内层半径 = 外层半径 - 内边距**，否则两层圆弧不平行，看起来"歪"。
 *
 * 举例：卡片 `medium` = 12dp，内部 padding 8dp
 *       → 里面的图片/子卡片应该用 `4dp`（= 12 - 8）
 *
 *      ❌ 内外都用 12dp → 内层孤线更"弯"，视觉上像内凹
 *      ❌ 内层用 0dp  → 内层直角戳出外层圆弧
 */
val LexilensShapes = Shapes(
    // 小元素：输入框内的小标签、徽章
    extraSmall = RoundedCornerShape(4.dp),

    // 小容器：Chip、小按钮、图片缩略图
    small = RoundedCornerShape(8.dp),

    // 中等容器：**Card 默认**、对话框内的分组块
    medium = RoundedCornerShape(12.dp),

    // 大容器：BottomSheet、大卡片
    large = RoundedCornerShape(16.dp),

    // 超大：Dialog、全屏浮层
    extraLarge = RoundedCornerShape(28.dp),
)

/**
 * 按钮/芯片的"全圆角"。
 *
 * M3 里 **Button / FAB / Chip 的默认形状是 Full（胶囊/圆形）**，
 * 不是 M2 的 4dp 小圆角。这个常量方便直接引用。
 */
val FullShape = RoundedCornerShape(percent = 50)