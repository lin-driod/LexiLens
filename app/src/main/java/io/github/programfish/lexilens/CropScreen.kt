package io.github.programfish.lexilens

import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.programfish.lexilens.ui.components.navigationBarsOnly
import io.github.programfish.lexilens.ui.components.statusBarsOnly
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * ⚡ v38：可视化裁切界面
 *
 * ## 为什么自己画而不是用第三方库
 *
 * 需求很窄：「在图上框一个矩形，确认或取消」。第三方裁切库（如 uCrop）
 * 会把界面风格定死，还自带 Activity 与主题，F 阶段换皮时全要拆掉。
 * 自己画 200 行就够，而且**完全贴合我们已有的配色体系**。
 *
 * ## 坐标系统（这是最容易错的地方）
 *
 * 三层坐标，必须分开：
 *
 * ```
 * ① 屏幕 dp        ← 手指位置
 * ② Image 显示区   ← 图片按 ContentScale.Fit 缩放后实际占据的区域（有黑边）
 * ③ 原图像素       ← 真正要裁的范围（0 ~ 4000）
 * ```
 *
 * 裁切框用 **归一化 0~1** 记录，相对 ② 的可见内容区。
 * 这样无论屏幕多宽、图片多高，`0.5` 永远表示"中间"，
 * 而且 VM 侧乘上原图宽高就能得到像素坐标 —— **换设备也不会错位**。
 */
@Composable
fun CropScreen(
    preview: android.graphics.Bitmap,
    sourceWidth: Int,
    sourceHeight: Int,
    initial: RectF?,
    onConfirm: (RectF) -> Unit,
    onCancel: () -> Unit,
    onResetFull: () -> Unit,
) {
    // 归一化裁切框（0~1，相对图片可见内容区）
    var rect by remember {
        mutableStateOf(initial ?: RectF(0.05f, 0.25f, 0.95f, 0.75f))
    }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }

    // 图片在容器里按 Fit 显示后，实际占据的矩形（消除黑边用的）
    val imgAspect = sourceWidth.toFloat() / sourceHeight.toFloat()

    Scaffold(
        topBar = {
            // ⚡ v1.0.1【关键修复】自定义 topBar Row 必须自己加状态栏内边距。
            //
            // 【坑】`Scaffold` 的 `topBar` 槽位**不会**自动避让系统状态栏 ——
            //   自动避让是 `TopAppBar` 这个组件内部做的事，不是 Scaffold 做的。
            //   所以「取消/确定」被画到了状态栏底下，触摸被系统吃掉 → 点不动。
            Row(
                Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(statusBarsOnly)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = onCancel) { Text("取消", fontSize = 13.sp) }
                Spacer(Modifier.weight(1f))
                Text("✂ 框选识别区域", fontSize = 14.sp)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = { onConfirm(rect) }) { Text("确定", fontSize = 13.sp) }
            }
        },
        bottomBar = {
            // 同理：自定义 bottomBar Column 要自己避让导航栏/手势条，
            // 否则「确定裁切」按钮会压在手势条上，滑动返回时容易误触。
            Column(
                Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(navigationBarsOnly)
                    .padding(12.dp),
            ) {
                Text(
                    "拖动框内移动 · 拖动边角缩放" +
                        "\n识别范围：${(rect.width() * sourceWidth).toInt()} × ${(rect.height() * sourceHeight).toInt()} px" +
                        "（共 ${sourceWidth} × ${sourceHeight}）",
                    fontSize = 11.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                Row {
                    OutlinedButton(
                        onClick = {
                            rect = RectF(0f, 0f, 1f, 1f)
                            onResetFull()
                        },
                        modifier = Modifier.weight(1f),
                    ) { Text("整图", fontSize = 12.sp) }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = { onConfirm(rect) },
                        modifier = Modifier.weight(2f),
                    ) { Text("确定裁切", fontSize = 12.sp) }
                }
            }
        },
    ) { pad ->
        Box(
            Modifier
                .padding(pad)
                .fillMaxSize()
                .background(Color.Black)
                .onSizeChanged { boxSize = it },
        ) {
            // 图片（Fit 居中）
            Image(
                bitmap = preview.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )

            // 遮罩 + 裁切框
            CropOverlay(
                rect = rect,
                onRectChange = { rect = it },
                imgAspect = imgAspect,
                minSizePx = 24.dp,
            )
        }
    }
}

/**
 * 遮罩层：四块暗区 + 白色边框 + 四角把手。
 *
 * 全部用 Canvas 画，避免嵌套 Box 带来的测量/绘制顺序问题。
 */
@Composable
private fun CropOverlay(
    rect: RectF,
    onRectChange: (RectF) -> Unit,
    imgAspect: Float,
    minSizePx: androidx.compose.ui.unit.Dp,
) {
    val density = LocalDensity.current
    val minSize = with(density) { minSizePx.toPx() }

    // ⚡ v39【致命修复】必须用 rememberUpdatedState。
    //
    // 【原 bug】`pointerInput(imgAspect, minSize)` 的 key 里**没有 rect**，
    //   所以这个 suspend block 只在 imgAspect/minSize 变化时才重启。
    //   而 block 里 `rect` 是**首次组合时捕获的快照**。
    //   于是拖动过程中，每帧读到的都是"最开始那个框"，
    //   而不是"上一帧更新后的框" → 框永远回到原位。
    //
    //   这是 Compose 手势里最经典的坑：**lambda 捕获的是值，不是引用**。
    val currentRect by rememberUpdatedState(rect)

    /**
     * 计算图片在容器中的实际显示区域（与 CropScreen / CropIndicator 同一套算法）。
     *
     * `ContentScale.Fit` 会把图片等比缩放到能完整放下，
     * 于是容器比图片"更宽"或"更高"时会出现黑边。
     * 裁切框必须只画在**图片区域**内，否则用户框到黑边上，
     * 换算成像素后会超出图片范围 → `decodeRegion` 抛异常。
     */
    fun contentRect(container: Size): androidx.compose.ui.geometry.Rect {
        val cw = container.width
        val ch = container.height
        if (cw <= 0f || ch <= 0f) return androidx.compose.ui.geometry.Rect(0f, 0f, 0f, 0f)

        val boxAspect = cw / ch
        return if (boxAspect > imgAspect) {
            // 容器更宽 → 图片顶满高度，左右留黑
            val w = ch * imgAspect
            val left = (cw - w) / 2f
            androidx.compose.ui.geometry.Rect(left, 0f, left + w, ch)
        } else {
            // 容器更高 → 图片顶满宽度，上下留黑
            val h = cw / imgAspect
            val top = (ch - h) / 2f
            androidx.compose.ui.geometry.Rect(0f, top, cw, top + h)
        }
    }

    // ⚡ v39：双击检测的时间戳必须活在手势之外。
    //
    // 【坑】如果写在 `awaitEachGesture { }` 里面，每次手势结束这个变量就没了，
    //   永远比不出"两次点击间隔 320ms 内" → 双击复位功能形同虚设。
    var lastTapUpAt by remember { mutableLongStateOf(0L) }

    // ⚡ v39【重写手势】原来串联了两个 pointerInput（detectTapGestures + detectDragGestures），
    //   它们会抢同一个 down 事件：tap 检测器拿到 down 后一直等 up，
    //   drag 检测器就收不到完整的手势流 → 拖动时断时续。
    //
    //   现在合并成一个 `awaitEachGesture`，手动处理「按下 → 移动 → 抬手」全过程，
    //   顺便用同一套逻辑做双击检测（比串联两个 Modifier 可靠得多）。
    Canvas(
        Modifier
            .fillMaxSize()
            .pointerInput(imgAspect, minSize) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val c = contentRect(Size(size.width.toFloat(), size.height.toFloat()))
                    if (c.width <= 0f) return@awaitEachGesture

                    // 屏幕 → 归一化
                    val nx = ((down.position.x - c.left) / c.width).coerceIn(0f, 1f)
                    val ny = ((down.position.y - c.top) / c.height).coerceIn(0f, 1f)

                    // 按下瞬间就把当前框冻住，作为这次拖拽的基准
                    val baseRect = RectF(currentRect)
                    val mode = hitTest(baseRect, nx, ny, c.width, c.height, minSize)

                    // ⚡ v39【核心修复】累计总位移。
                    //
                    // 【原 bug】`detectDragGestures` 回调里的 `dragAmount` 是
                    //   **这一帧的增量**（通常只有几 px）。原代码写成：
                    //       applyDrag(mode, startRect, dragAmount.x/c.width, ...)
                    //   即「基准框 + 一帧的微小位移」，
                    //   下一帧又变回「基准框 + 另一帧的微小位移」。
                    //   结果就是框永远在基准位置附近晃 → 用户看到的"抖动、挪不动"。
                    //
                    //   正确做法：把每帧增量累加成 totalDx/totalDy，再一次性作用到基准框上。
                    var totalDx = 0f
                    var totalDy = 0f
                    var isDrag = false

                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break

                        if (change.changedToUp()) {
                            // 抬手：若全程没移动，按点击处理（支持双击复位整图）
                            if (!isDrag) {
                                val now = System.currentTimeMillis()
                                if (now - lastTapUpAt < 320) {
                                    onRectChange(RectF(0f, 0f, 1f, 1f))
                                    lastTapUpAt = 0L
                                } else {
                                    lastTapUpAt = now
                                }
                            }
                            change.consume()
                            break
                        }

                        if (change.positionChanged()) {
                            val d = change.positionChange()
                            totalDx += d.x
                            totalDy += d.y
                            if (!isDrag && (abs(totalDx) > 2f || abs(totalDy) > 2f)) isDrag = true

                            if (isDrag && mode != DragMode.NONE) {
                                onRectChange(
                                    applyDrag(
                                        mode, baseRect,
                                        totalDx / c.width, totalDy / c.height,
                                        minSize / c.width, minSize / c.height,
                                    )
                                )
                            }
                            change.consume()
                        }
                    }
                }
            },
    ) {
        val c = contentRect(size)

        // 裁切框在屏幕上的像素位置
        val l = c.left + rect.left * c.width
        val t = c.top + rect.top * c.height
        val r = c.left + rect.right * c.width
        val b = c.top + rect.bottom * c.height

        // ① 四块暗区（框外压暗，聚焦视线）
        val dim = Color.Black.copy(alpha = 0.55f)
        drawRect(dim, Offset(0f, 0f), Size(size.width, t))                    // 上
        drawRect(dim, Offset(0f, b), Size(size.width, size.height - b))        // 下
        drawRect(dim, Offset(0f, t), Size(l, b - t))                           // 左
        drawRect(dim, Offset(r, t), Size(size.width - r, b - t))               // 右

        // ② 边框
        drawRect(
            color = Color.White,
            topLeft = Offset(l, t),
            size = Size(r - l, b - t),
            style = Stroke(width = 2f),
        )

        // ③ 三分线（摄影构图参考，顺便让"框在哪"更清晰）
        val gridColor = Color.White.copy(alpha = 0.35f)
        for (i in 1..2) {
            val gx = l + (r - l) * i / 3f
            drawLine(gridColor, Offset(gx, t), Offset(gx, b), strokeWidth = 1f)
            val gy = t + (b - t) * i / 3f
            drawLine(gridColor, Offset(l, gy), Offset(r, gy), strokeWidth = 1f)
        }

        // ④ 四角把手（加粗，好抓）
        val arm = min((r - l) / 4f, 28f * density.density)
        val thick = 4f * density.density
        val white = Color.White
        // 左上
        drawLine(white, Offset(l, t), Offset(l + arm, t), thick)
        drawLine(white, Offset(l, t), Offset(l, t + arm), thick)
        // 右上
        drawLine(white, Offset(r, t), Offset(r - arm, t), thick)
        drawLine(white, Offset(r, t), Offset(r, t + arm), thick)
        // 左下
        drawLine(white, Offset(l, b), Offset(l + arm, b), thick)
        drawLine(white, Offset(l, b), Offset(l, b - arm), thick)
        // 右下
        drawLine(white, Offset(r, b), Offset(r - arm, b), thick)
        drawLine(white, Offset(r, b), Offset(r, b - arm), thick)
    }
}

private enum class DragMode { NONE, MOVE, TL, TR, BL, BR }

/**
 * 判断按下点命中哪里。
 *
 * 角把手优先于框内移动 —— 否则想缩角却把整框拖走了，非常恼人。
 *
 * ⚡ v39：抓取半径加了**上限**。
 *
 * 【原 bug】半径直接取 `minSizePx * 1.2 / contentW`（归一化）。
 *   框小的时候（比如宽 0.3），半径 0.128 就吃掉 42% 宽度，
 *   中间可移动区域所剩无几 → 用户感觉"只能缩放，挪不动"。
 *
 *   现在把半径限制在框宽/高的 1/4 以内，保证**任何尺寸的框都至少有中间一半能拖**。
 */
private fun hitTest(
    rect: RectF, nx: Float, ny: Float,
    contentW: Float, contentH: Float, minSizePx: Float,
): DragMode {
    val rectW = (rect.right - rect.left).coerceAtLeast(1e-4f)
    val rectH = (rect.bottom - rect.top).coerceAtLeast(1e-4f)

    // 归一化抓取半径，但不超过框尺寸的 1/4
    val grabX = ((minSizePx * 1.2f) / max(contentW, 1f)).coerceAtMost(rectW / 4f)
    val grabY = ((minSizePx * 1.2f) / max(contentH, 1f)).coerceAtMost(rectH / 4f)

    val nearL = abs(nx - rect.left) < grabX
    val nearR = abs(nx - rect.right) < grabX
    val nearT = abs(ny - rect.top) < grabY
    val nearB = abs(ny - rect.bottom) < grabY

    return when {
        nearL && nearT -> DragMode.TL
        nearR && nearT -> DragMode.TR
        nearL && nearB -> DragMode.BL
        nearR && nearB -> DragMode.BR
        nx > rect.left && nx < rect.right && ny > rect.top && ny < rect.bottom -> DragMode.MOVE
        else -> DragMode.NONE
    }
}

/**
 * 应用拖拽增量，并做**边界收敛**。
 *
 * 三条硬约束（漏掉任何一条都会让 `decodeRegion` 崩）：
 *   1. 始终在 [0,1] 内
 *   2. left < right、top < bottom（不能翻转）
 *   3. 宽高不小于最小尺寸（否则会裁出 0 像素）
 */
private fun applyDrag(
    mode: DragMode, start: RectF,
    dx: Float, dy: Float,
    minW: Float, minH: Float,
): RectF {
    val out = RectF(start)

    when (mode) {
        DragMode.NONE -> return out

        DragMode.MOVE -> {
            val w = start.width()
            val h = start.height()
            // 先夹住位移，再整体平移（避免单边夹紧导致框变形）
            val newL = (start.left + dx).coerceIn(0f, 1f - w)
            val newT = (start.top + dy).coerceIn(0f, 1f - h)
            out.set(newL, newT, newL + w, newT + h)
        }

        DragMode.TL -> {
            out.left = (start.left + dx).coerceIn(0f, start.right - minW)
            out.top = (start.top + dy).coerceIn(0f, start.bottom - minH)
        }

        DragMode.TR -> {
            out.right = (start.right + dx).coerceIn(start.left + minW, 1f)
            out.top = (start.top + dy).coerceIn(0f, start.bottom - minH)
        }

        DragMode.BL -> {
            out.left = (start.left + dx).coerceIn(0f, start.right - minW)
            out.bottom = (start.bottom + dy).coerceIn(start.top + minH, 1f)
        }

        DragMode.BR -> {
            out.right = (start.right + dx).coerceIn(start.left + minW, 1f)
            out.bottom = (start.bottom + dy).coerceIn(start.top + minH, 1f)
        }
    }
    return out
}