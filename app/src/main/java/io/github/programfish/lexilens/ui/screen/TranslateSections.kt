package io.github.programfish.lexilens.ui.screen

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.programfish.lexilens.ui.components.EngineState
import io.github.programfish.lexilens.ui.components.StatusBadge
import io.github.programfish.lexilens.ui.theme.LocalLexilensColors
import io.github.programfish.lexilens.ui.theme.Spacing

/**
 * 引擎状态卡片 —— 页面顶部的「动力舱」
 *
 * ## ⚡ v1.2 版本形态
 *
 * 用户 v1.1 要求「起一个炫酷的名字，前后搞两个小火箭」，我方案 `LINGO CORE`
 * 被否（原话"太难听"），v1.2 由用户亲自定为 **风翎引擎**。
 *
 * 视觉：
 * ```
 * 🚀  风翎引擎  🚀       ← 渐变文字 + 两个火箭
 * ● OCR  ● 翻译          ← 三态徽章（绿/灰/红）
 * [加载 OCR] [加载翻译]
 * ```
 *
 * 注意 v1.2 已**删掉**原来那行状态说明小字（"模型已下载，但还没加载到内存…"）。
 * 徽章 + 按钮文案已经足够表达三态，再多一句话就是重复。
 *
 * ## 三个设计决策
 *
 * ### ① 渐变文字怎么做的
 *
 * `Text` 在当前 material3 **没有** `brush` 参数（v1.1 实测编译报错）。
 * 实际方案是 `Modifier.gradientText()`：`graphicsLayer(Offscreen)` +
 * `drawWithContent` + `BlendMode.SrcIn`，详见该函数注释。
 *
 * ### ② 火箭为什么要轻微浮动
 *
 * 完全静止的 emoji 在小尺寸下很像"错字"。给 ±2dp 的上下浮动 + 1.6s 周期，
 * 立刻从"贴图"变成"活的东西"。但它只在**未就绪**时动 —— 都就绪了还在动
 * 就是噪音（用户要专注翻译，不该有东西一直在旁边晃）。
 *
 * ### ③ 已就绪时压缩成一行
 *
 * 引擎都好了之后，这张卡不该继续占地方。只留一行徽章，把屏幕让给输入框。
 */
@Composable
fun EngineStatusCard(
    state: TranslateUiState,
    onLoadOcr: () -> Unit,
    onLoadMt: () -> Unit,
) {
    val allReady = state.ocrLoaded && state.mtLoaded

    if (allReady) {
        // ---- 都就绪：极简一行（引擎名 + 两个绿点 + 忙碌指示）----
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            EngineTitle(compact = true)
            StatusBadge("OCR", EngineState.READY)
            StatusBadge("翻译", EngineState.READY)
            if (state.busy) {
                Spacer(Modifier.width(Spacing.xs))
                CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
            }
        }
        return
    }

    // ---- 未就绪：展开卡片 ----
    Box(
        Modifier
            .fillMaxWidth()
            .background(
                // 深色渐变底 + 细边框感：让"动力舱"有实体感，而不是一张普通白卡
                brush = Brush.linearGradient(
                    listOf(
                        MaterialTheme.colorScheme.surfaceContainerHigh,
                        MaterialTheme.colorScheme.surfaceContainerLow,
                    ),
                ),
                shape = RoundedCornerShape(16.dp),
            )
            .padding(Spacing.cardInner),
    ) {
        Column(Modifier.fillMaxWidth()) {
            // ---- 标题行 ----
            EngineTitle(compact = false, animating = true)

            Spacer(Modifier.height(Spacing.md))

            // ---- 三态徽章 ----
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusBadge(
                    label = "OCR",
                    state = when {
                        state.ocrLoaded -> EngineState.READY
                        state.ocrLoadFailed -> EngineState.FAILED
                        else -> EngineState.UNLOADED
                    },
                )
                Spacer(Modifier.width(Spacing.sm))
                StatusBadge(
                    label = "翻译",
                    state = when {
                        state.mtLoaded -> EngineState.READY
                        state.mtLoadFailed -> EngineState.FAILED
                        else -> EngineState.UNLOADED
                    },
                )
            }

            Spacer(Modifier.height(Spacing.sm))

            // ---- ⚡ v1.2：删掉状态说明文字 ----
            // 用户明确要求「下面一段小字"模型已下载，…"那一段可以删去」。
            //
            // 为什么删了也不影响理解：徽章本身已经把三态说清楚了
            // （绿=能用 / 灰=没加载 / 红=失败），按钮文案也随状态变
            // （「加载 OCR」/「重试 OCR」）。那段话本质上是把徽章的语义
            // 又用自然语言重复一遍，属于"设计师的自言自语"。
            //
            // 唯一的信息损失是"为什么失败" —— 但那句话本来就只说了
            // 「展开下方「调试日志」看具体原因」，等于指路而非解释，
            // 真出问题时用户第一反应是去看日志，不需要这行字提醒。

            Spacer(Modifier.height(Spacing.md))

            // ---- 按钮区 ----
            // ⚡ v1.1：删除「模型商店」按钮 —— 底部导航已有「模型商店」页，
            //   这里再放一个纯属重复，还占掉一行宽度（用户明确要求删掉）。
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                if (!state.hasModelOnDisk) {
                    Button(
                        onClick = onLoadOcr,
                        enabled = false,
                    ) { Text("先去模型商店下载") }
                } else {
                    if (!state.ocrLoaded) {
                        FilledTonalButton(onClick = onLoadOcr, enabled = !state.busy) {
                            // ⚡ v1.4.3：文案补全成「加载 OCR 模型」
                            //
                            // 用户原话：「"加载OCR"和"加载翻译"感觉有点怪怪的，你改一下。
                            // 应该是加载OCR模型和加载翻译模型。」
                            //
                            // 原来「加载 OCR」是个动词+缩写的裸组合，读起来像命令而不是动作对象。
                            // 补上「模型」两个字之后语义完整：加载的是"模型"，不是"OCR 这个功能"。
                            Text(if (state.ocrLoadFailed) "重试 OCR 模型" else "加载 OCR 模型")
                        }
                    }
                    if (!state.mtLoaded) {
                        FilledTonalButton(onClick = onLoadMt, enabled = !state.busy) {
                            Text(if (state.mtLoadFailed) "重试翻译模型" else "加载翻译模型")
                        }
                    }
                }
            }
        }
    }
}

/**
 * 让文字本身带上渐变 —— ⚡ v1.1
 *
 * ## 为什么不直接用 `Text(brush = ...)`
 *
 * 试过了：当前 material3（compose-bom 2026.01.01）的 `Text` **没有** `brush` 参数，
 * 编译器直接报 `No parameter with name 'brush' found`。
 *
 * 退而求其次的两条路：
 * - `SpanStyle(brush=...)`：`TextStyle` 里的 brush 只对 `AnnotatedString` 逐段生效，
 *   我们是一整串文字，用它得手动切 span，收益不如成本。
 * - `drawWithContent` + `SrcIn`：**就是下面这个**。
 *
 * ## ⚠️ 为什么必须加 `CompositingStrategy.Offscreen`
 *
 * `BlendMode.SrcIn` 的语义是"只保留**目标已有不透明像素**处的源"。
 * 如果不隔离图层，这里的"目标"是**整张画布**（卡片背景、页面底色……全是不透明的），
 * 于是渐变会糊成一大块矩形而不是字形。
 *
 * 加 `graphicsLayer { compositingStrategy = Offscreen }` 后，文字先被画进一个
 * **独立的离屏图层**，此时"目标"只剩字形本身，`SrcIn` 才能精确裁成文字形状。
 */
private fun Modifier.gradientText(brush: Brush): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        drawRect(brush = brush, blendMode = BlendMode.SrcIn)
    }

/**
 * 引擎标题：`🚀 风翎引擎 🚀`
 *
 * ## ⚡ v1.2 改名：LINGO CORE → 风翎引擎
 *
 * v1.1 我方起的 `LINGO CORE` 被用户否掉（"太难听"），用户亲自定为 **风翎引擎**。
 *
 * "风翎"——"风"轻快、"翎"是箭尾羽毛，合起来是"轻而快、划破空气"的意象，
 * 与"本地推理很快"这件事贴合，而且中文名比全英文更亲切。
 *
 * 视觉上从"硬件铭牌"改成"中文品牌字"：
 * - 保留全大写英文式的 `letterSpacing` 张力，但收敛到 1.5sp（中文拉太开会散架）
 * - 保留 ExtraBold + 蓝→橙渐变 + 双火箭反向浮动
 * - 已就绪时仍压缩（字号降、字距降）
 *
 * @param compact 紧凑模式（已就绪时的单行样式，字号小、无浮动）
 * @param animating 火箭是否浮动（只在"未就绪"时开，避免干扰）
 */
@Composable
private fun EngineTitle(compact: Boolean, animating: Boolean = false) {
    // 火箭浮动：±2dp，1.6s 一个来回
    val floatOffset = if (animating) {
        val transition = rememberInfiniteTransition(label = "engineRocket")
        val v by transition.animateFloat(
            initialValue = -2f,
            targetValue = 2f,
            animationSpec = infiniteRepeatable(
                animation = tween(1600),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "rocketFloat",
        )
        v.dp
    } else {
        0.dp
    }

    // 渐变：从品牌蓝青 → 第三色暖橙（镜头/水 与 拍照强调色的组合）
    val brush = Brush.linearGradient(
        listOf(
            MaterialTheme.colorScheme.primary,
            MaterialTheme.colorScheme.tertiary,
        ),
    )

    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = "🚀",
            fontSize = if (compact) 14.sp else 18.sp,
            modifier = Modifier.offset(y = floatOffset).alpha(if (compact) 0.85f else 1f),
        )
        Spacer(Modifier.width(Spacing.sm))
        Text(
            text = "风翎引擎",
            fontSize = if (compact) 13.sp else 20.sp,
            fontWeight = FontWeight.ExtraBold,
            // 中文拉太开会散架，1.5sp 是"有张力但还连成词"的临界
            letterSpacing = if (compact) 0.5.sp else 1.5.sp,
            style = if (compact) {
                MaterialTheme.typography.labelLarge
            } else {
                MaterialTheme.typography.titleLarge
            },
            modifier = Modifier.gradientText(brush),
        )
        Spacer(Modifier.width(Spacing.sm))
        Text(
            text = "🚀",
            fontSize = if (compact) 14.sp else 18.sp,
            modifier = Modifier.offset(y = -floatOffset).alpha(if (compact) 0.85f else 1f),
        )
        if (!compact) {
            Spacer(Modifier.width(Spacing.sm))
            Text(
                text = "本地推理",
                style = MaterialTheme.typography.labelSmall,
                color = LocalLexilensColors.current.success,
            )
        }
    }
}

/**
 * 裁切范围指示框。
 *
 * ## 为什么要画这个
 *
 * 用户裁完之后，如果预览图上没有任何标记，他无法确认"到底裁的是哪块"，
 * 只能靠反复跑 OCR 试错（每次几百毫秒，还费电）。画一个半透明遮罩 + 框线，一眼就能看出效果。
 *
 * ## 坐标计算
 *
 * 预览图按 `ContentScale.Fit` 显示，容器与图片宽高比不同时会留黑边。
 * 必须按 [imgAspect] 算出**内容区**再映射归一化坐标，否则框会偏到图片外面。
 */
@Composable
fun CropIndicatorOverlay(
    imgAspect: Float,
    cropRect: androidx.compose.ui.geometry.Rect,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val w = maxWidth.value
        val h = maxHeight.value
        if (w <= 0f || h <= 0f || imgAspect <= 0f) return@BoxWithConstraints

        val boxAspect = w / h
        val contentW: Float
        val contentH: Float
        val offX: Float
        val offY: Float
        if (boxAspect > imgAspect) {
            contentH = h
            contentW = h * imgAspect
            offX = (w - contentW) / 2f
            offY = 0f
        } else {
            contentW = w
            contentH = w / imgAspect
            offX = 0f
            offY = (h - contentH) / 2f
        }

        // ⚡ 关键：MaterialTheme.colorScheme 是 @Composable 属性，
        //   不能在 Canvas 的 DrawScope（非 Composable 上下文）里直接读。
        //   必须在组合阶段先取出来，再传进 Canvas lambda。
        val primary = MaterialTheme.colorScheme.primary
        val dim = MaterialTheme.colorScheme.scrim.copy(alpha = 0.55f)

        androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
            val d = this.density
            val l = (offX + cropRect.left * contentW) * d
            val t = (offY + cropRect.top * contentH) * d
            val r = (offX + cropRect.right * contentW) * d
            val b = (offY + cropRect.bottom * contentH) * d

            // 四块暗区
            drawRect(dim, androidx.compose.ui.geometry.Offset(0f, 0f), androidx.compose.ui.geometry.Size(size.width, t))
            drawRect(dim, androidx.compose.ui.geometry.Offset(0f, b), androidx.compose.ui.geometry.Size(size.width, size.height - b))
            drawRect(dim, androidx.compose.ui.geometry.Offset(0f, t), androidx.compose.ui.geometry.Size(l, b - t))
            drawRect(dim, androidx.compose.ui.geometry.Offset(r, t), androidx.compose.ui.geometry.Size(size.width - r, b - t))

            // 框线（用主题主色，和裁切页保持一致）
            drawRect(
                color = primary,
                topLeft = androidx.compose.ui.geometry.Offset(l, t),
                size = androidx.compose.ui.geometry.Size(r - l, b - t),
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = 2f * d),
            )
        }
    }
}