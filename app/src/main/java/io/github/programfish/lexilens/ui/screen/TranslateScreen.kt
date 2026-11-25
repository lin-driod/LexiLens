package io.github.programfish.lexilens.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.programfish.lexilens.ui.components.SectionCard
import io.github.programfish.lexilens.ui.theme.Spacing

/**
 * 首页 —— 「翻译」页（⚡ v1.0.2 重新设计）
 *
 * ## 设计目标：**打开就能翻**
 *
 * 旧版（v1.0）把首页做成了"拍照工作流"：没图时是一个巨大的空状态，
 * 必须先拍照或选图才能开始。但用户的真实诉求是 **"我想翻一段字"** ——
 * 拍照只是其中一种输入方式，不是入口。
 *
 * 现在改成与参考 App（腾讯混元翻译）一致的形态：
 *
 * ```
 * ┌─────────────────────────┐
 * │  中文  ⇄  英语     [自动]│  ← 语言方向条
 * ├─────────────────────────┤
 * │  输入要翻译的文字…   [×] │  ← 输入框（核心）
 * │                         │
 * │              [相册] (📷)│  ← 右下角小按钮
 * ├─────────────────────────┤
 * │      [  翻  译  ]       │  ← 主按钮
 * ├─────────────────────────┤
 * │  译文            [复制]  │
 * │  这里出现译文…           │
 * └─────────────────────────┘
 * ```
 *
 * ## 三个关键取舍
 *
 * ### ① 拍照 / 相册变成输入框右下角的小图标按钮
 *
 * 就像微信输入框旁的相机图标 —— **输入框才是主体**，拍照只是填充它的手段。
 *   - 只想打字翻译的用户不会被"拍照"绑架（旧版没图时连输入框都看不到）
 *   - 想拍照的用户依然一眼看得到，且视觉归属清楚（在框内，不是悬浮在外）
 *
 * ### ② 图片预览 / 裁切 / 识别收进「图片」区块，有图才出现
 *
 * 渐进披露：真拍了照，与图片相关的一切才出现；没图时完全不占地方。
 *
 * ### ③ 清空按钮放输入框右上角
 *
 * 清空是破坏性操作。放右上角小 × —— 想清空时要抬手指去找，不容易顺手误触。
 */
@Composable
fun TranslateScreen(
    state: TranslateUiState,
    onCapture: () -> Unit,
    onPickGallery: () -> Unit,
    onStartCrop: () -> Unit,
    onClearCrop: () -> Unit,
    onRunOcr: () -> Unit,
    onToggleDirection: () -> Unit,
    onManualTextChange: (String) -> Unit,
    onTranslate: () -> Unit,
    onLoadOcr: () -> Unit,
    onLoadMt: () -> Unit,
    /** 自动检测主语言并设置方向 */
    onAutoDetectLang: () -> Unit,
    /** 复制译文到剪贴板 */
    onCopyTranslation: () -> Unit,
    /** 清空输入与结果 */
    onClearAll: () -> Unit,
    /** ⚡ v1.4.3：只删掉已选图片（保留已识别的文字与译文） */
    onClearImage: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // 复制反馈的瞬时状态
    var justCopied by remember { mutableStateOf(false) }
    LaunchedEffect(justCopied) {
        if (justCopied) {
            kotlinx.coroutines.delay(1600)
            justCopied = false
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            // 避让键盘：edge-to-edge 后窗口不再随键盘缩小
            .imePadding()
            .padding(horizontal = Spacing.pageHorizontal),
    ) {
        Spacer(Modifier.height(Spacing.md))

        // ---------- 引擎状态（仅未就绪时占地方） ----------
        EngineStatusCard(
            state = state,
            onLoadOcr = onLoadOcr,
            onLoadMt = onLoadMt,
        )

        // ---------- 语言方向 ----------
        Spacer(Modifier.height(Spacing.md))
        LanguageBar(
            state = state,
            onToggleDirection = onToggleDirection,
            onAutoDetectLang = onAutoDetectLang,
        )

        // ---------- 输入区（核心） ----------
        Spacer(Modifier.height(Spacing.md))
        InputCard(
            state = state,
            onManualTextChange = onManualTextChange,
            onCapture = onCapture,
            onPickGallery = onPickGallery,
            onClearAll = onClearAll,
        )

        // ---------- 已选图片（有图才出现） ----------
        if (state.imageBitmap != null) {
            Spacer(Modifier.height(Spacing.md))
            ImageSection(
                state = state,
                onStartCrop = onStartCrop,
                onClearCrop = onClearCrop,
                onRunOcr = onRunOcr,
                onCapture = onCapture,
                onPickGallery = onPickGallery,
                onClearImage = onClearImage,
            )
        }

        // ---------- 翻译按钮 ----------
        //
        // ⚡ v1.0.2：转圈只认 [TranslateUiState.translating]，不认 `busy`。
        //
        // 【原来的 bug】用 `busy` 当判据 → 点「识别文字」时 OCR 把 busy 置 true，
        //   翻译按钮跟着显示"翻译中…"转圈，用户以为翻译在跑（其实没开始）。
        //   截图里就是这个现象：OCR 在跑，翻译按钮也在转。
        Spacer(Modifier.height(Spacing.lg))
        Button(
            onClick = onTranslate,
            enabled = state.mtLoaded && state.manualText.isNotBlank() && !state.busy,
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp),
        ) {
            if (state.translating) {
                CircularProgressIndicator(
                    Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onPrimary,
                )
                Spacer(Modifier.width(Spacing.sm))
                Text("翻译中…", style = MaterialTheme.typography.titleMedium)
            } else {
                Icon(Icons.Outlined.Translate, null, Modifier.size(20.dp))
                Spacer(Modifier.width(Spacing.sm))
                Text("翻译", style = MaterialTheme.typography.titleMedium)
            }
        }
        if (!state.mtLoaded) {
            Spacer(Modifier.height(Spacing.xs))
            Text(
                text = "翻译引擎未加载",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center,
            )
        }

        // ---------- 译文 ----------
        if (state.translation.isNotBlank()) {
            Spacer(Modifier.height(Spacing.lg))
            SectionCard(
                title = "译文",
                action = {
                    TextButton(onClick = { onCopyTranslation(); justCopied = true }) {
                        Icon(
                            if (justCopied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                            null,
                            Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(Spacing.xs))
                        Text(if (justCopied) "已复制" else "复制")
                    }
                },
            ) {
                SelectionContainer {
                    Text(
                        text = state.translation,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                if (state.mtTiming.isNotEmpty()) {
                    Spacer(Modifier.height(Spacing.sm))
                    Text(
                        text = state.mtTiming,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        // ---------- OCR 逐行（有结果才出现，默认折叠） ----------
        OcrLinesSection(state)

        // 给底部导航 + FAB 留空间
        Spacer(Modifier.height(Spacing.huge + Spacing.xxl))
    }
}

/**
 * 语言方向条：`中文 ⇄ 英语`
 *
 * ## 为什么用"点中间按钮交换"而不是两个下拉框
 *
 * 拍照翻译只有中↔英两个方向，本质是**二元选择**。
 * 两个下拉框要么让用户点四次（开A→选→开B→选），要么占两倍宽度；
 * 一个交换按钮点一次就完成，且与"我要反过来翻"的心智完全一致。
 */
@Composable
private fun LanguageBar(
    state: TranslateUiState,
    onToggleDirection: () -> Unit,
    onAutoDetectLang: () -> Unit,
) {
    val parts = state.directionLabel.split("→").map { it.trim() }
    val from = parts.getOrNull(0).orEmpty().ifEmpty { "EN" }
    val to = parts.getOrNull(1).orEmpty().ifEmpty { "ZH" }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.padding(horizontal = Spacing.sm, vertical = Spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = langDisplayName(from),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = Spacing.sm),
            )
            FilledTonalButton(
                onClick = onToggleDirection,
                enabled = !state.busy,
                contentPadding = PaddingValues(horizontal = Spacing.md, vertical = Spacing.xs),
            ) {
                Text("⇄", style = MaterialTheme.typography.titleMedium)
            }
            Text(
                text = langDisplayName(to),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(horizontal = Spacing.sm),
            )
            Spacer(Modifier.weight(1f))
            TextButton(
                onClick = onAutoDetectLang,
                enabled = !state.busy && (state.manualText.isNotBlank() || state.ocrLines.isNotEmpty()),
                contentPadding = PaddingValues(horizontal = Spacing.sm),
            ) {
                Text("自动", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

/** 语言代码 → 中文显示名 */
private fun langDisplayName(code: String): String = when (code.uppercase()) {
    "EN" -> "英语"
    "ZH" -> "中文"
    else -> code
}

/**
 * 输入卡 —— 整页的核心。
 *
 * ```
 * ┌──────────────────────────┐
 * │ 文字输入区           [×] │
 * │                          │
 * │                [相册]📷  │  ← 右下角小按钮
 * └──────────────────────────┘
 * ```
 *
 * ## 为什么拍照按钮要套一层 Surface
 *
 * 直接放 `IconButton` 会显得"浮"在文字上，和输入内容视觉冲突。
 * 加一层主题色的圆形底 → 明确它是"按钮"，不是文字的一部分。
 */
@Composable
private fun InputCard(
    state: TranslateUiState,
    onManualTextChange: (String) -> Unit,
    onCapture: () -> Unit,
    onPickGallery: () -> Unit,
    onClearAll: () -> Unit,
) {
    SectionCard {
        Box(Modifier.fillMaxWidth()) {
            OutlinedTextField(
                value = state.manualText,
                onValueChange = onManualTextChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 160.dp),
                placeholder = {
                    Text(
                        "输入要翻译的文字…\n也可以直接拍照或选图识别",
                        style = MaterialTheme.typography.bodyLarge,
                    )
                },
                textStyle = MaterialTheme.typography.bodyLarge,
                shape = MaterialTheme.shapes.medium,
            )

            // ---- 右上角：清空 ----
            if (state.manualText.isNotBlank() || state.imageBitmap != null) {
                IconButton(
                    onClick = onClearAll,
                    modifier = Modifier.align(Alignment.TopEnd).padding(Spacing.xs),
                ) {
                    Icon(
                        Icons.Outlined.Close,
                        contentDescription = "清空",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            // ---- 右下角：相册 + 拍照 ----
            Row(
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(Spacing.sm),
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                ) {
                    IconButton(
                        onClick = onPickGallery,
                        enabled = !state.busy,
                        modifier = Modifier.size(40.dp),
                    ) {
                        Icon(
                            Icons.Outlined.Image,
                            contentDescription = "从相册选",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                // 拍照：主输入方式之一，用 primaryContainer 强调
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                    IconButton(
                        onClick = onCapture,
                        enabled = !state.busy,
                        modifier = Modifier.size(40.dp),
                        colors = IconButtonDefaults.iconButtonColors(
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ),
                    ) {
                        Icon(
                            Icons.Filled.PhotoCamera,
                            contentDescription = "拍照",
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * 已选图片区块：预览 + 裁切 + 识别。
 *
 * 「整块只在有图时渲染」—— 没图时预览框、尺寸、裁切/识别按钮都毫无意义，
 * 只会让"我想打字翻译"的人觉得界面很杂。
 *
 * ## ⚡ v1.4.3：操作区改成「❌ + 📷 + 🖼」三个图标
 *
 * 用户原话：「只有重拍功能，怎么没有删除功能？你在重拍功能的左边加一个❌叉叉的符号，
 * 代表可以删去选择或者拍下的照片。还有那个重拍和相册功能，我觉得完全可以用图标来表示啊，
 * 没必要用文字来表示。」
 *
 * ### 为什么图标比文字合适
 *
 * 这三个动作（删除 / 重拍 / 换相册）都是**高频、无需解释**的：
 * ✕ = 关闭/删除、相机 = 拍、图片 = 相册，是所有 App 通用的符号。
 * 而文字按钮在这里会占掉 SectionCard 标题右侧的整条空间，
 * 把「图片」这个标题挤成次要元素。
 *
 * ### 为什么删除在最左边
 *
 * 按"破坏性递增"排列：**删除（破坏最大）→ 重拍 → 相册**。
 * 把破坏性最大的动作放在离手指最远、也最不可能误触的位置（最左），
 * 并且用 `error` 色标注，让它看起来就"不该随便点"。
 */
@Composable
private fun ImageSection(
    state: TranslateUiState,
    onStartCrop: () -> Unit,
    onClearCrop: () -> Unit,
    onRunOcr: () -> Unit,
    onCapture: () -> Unit,
    onPickGallery: () -> Unit,
    onClearImage: () -> Unit,
) {
    SectionCard(
        title = "图片",
        action = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // ❌ 删除这张图（只删图，保留已识别的文字与译文）
                IconButton(
                    onClick = onClearImage,
                    enabled = !state.busy,
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        Icons.Outlined.Close,
                        contentDescription = "删除图片",
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.error,
                    )
                }
                // 📷 重拍
                IconButton(
                    onClick = onCapture,
                    enabled = !state.busy,
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        Icons.Outlined.PhotoCamera,
                        contentDescription = "重拍",
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                // 🖼 从相册换一张
                IconButton(
                    onClick = onPickGallery,
                    enabled = !state.busy,
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        Icons.Outlined.PhotoLibrary,
                        contentDescription = "从相册选",
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
    ) {
        val bmp = state.imageBitmap ?: return@SectionCard

        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 220.dp),
        ) {
            androidx.compose.foundation.Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "待识别的照片",
                modifier = Modifier.fillMaxWidth(),
                contentScale = androidx.compose.ui.layout.ContentScale.Fit,
            )
            if (state.hasCrop && state.sourceWidth > 0 && state.sourceHeight > 0) {
                CropIndicatorOverlay(
                    imgAspect = state.sourceWidth.toFloat() / state.sourceHeight,
                    cropRect = state.cropRect ?: androidx.compose.ui.geometry.Rect(0f, 0f, 1f, 1f),
                )
            }
        }

        Spacer(Modifier.height(Spacing.sm))

        Text(
            text = "${state.sourceWidth} × ${state.sourceHeight} px" +
                if (state.hasCrop) "　· 已裁切" else "",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(Modifier.height(Spacing.md))

        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            OutlinedButton(
                onClick = onStartCrop,
                enabled = !state.busy && state.hasSource,
                modifier = Modifier.weight(1f),
            ) {
                Text(if (state.hasCrop) "重新裁切" else "裁切")
            }
            if (state.hasCrop) {
                OutlinedButton(onClick = onClearCrop, enabled = !state.busy) {
                    Text("整图")
                }
            }
            Button(
                onClick = onRunOcr,
                enabled = state.ocrLoaded && state.hasSource && !state.busy,
                modifier = Modifier.weight(1.4f),
            ) {
                Text("识别文字")
            }
        }

        if (state.ocrTiming.isNotEmpty()) {
            Spacer(Modifier.height(Spacing.xs))
            Text(
                text = state.ocrTiming,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * OCR 逐行结果（默认折叠）。
 *
 * 正常流程只需「原文 → 译文」；逐行结果属于"核对错字"时才需要的细节。
 */
@Composable
private fun OcrLinesSection(state: TranslateUiState) {
    if (state.ocrLines.isEmpty()) return

    var showLines by remember { mutableStateOf(false) }

    Spacer(Modifier.height(Spacing.md))
    SectionCard(
        title = "识别明细",
        action = {
            TextButton(onClick = { showLines = !showLines }) {
                Text(if (showLines) "收起" else "展开")
            }
        },
    ) {
        if (showLines) {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                state.ocrLines.forEachIndexed { idx, line ->
                    Row {
                        Text(
                            text = "${idx + 1}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.width(28.dp),
                        )
                        SelectionContainer {
                            Text(
                                text = line,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        } else {
            Text(
                text = "共 ${state.ocrLines.size} 行。展开可逐行核对识别结果，定位错字。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 纯数据载体 —— 与 ViewModel 解耦，方便预览与复用 */
data class TranslateUiState(
    val imageBitmap: android.graphics.Bitmap?,
    val busy: Boolean,
    /** ⚡ v1.0.2：翻译是否在进行 —— 只有它会让翻译按钮显示转圈 */
    val translating: Boolean = false,
    val ocrLoaded: Boolean,
    val mtLoaded: Boolean,
    val hasSource: Boolean,
    val hasCrop: Boolean,
    val cropRect: androidx.compose.ui.geometry.Rect?,
    val ocrDone: Boolean,
    val manualText: String,
    val ocrTiming: String,
    val translation: String,
    val mtTiming: String,
    val error: String?,
    val sourceWidth: Int,
    val sourceHeight: Int,
    val hasModelOnDisk: Boolean,
    /** 语言方向标签，如 "EN → ZH" */
    val directionLabel: String,
    /** OCR 逐行结果 */
    val ocrLines: List<String> = emptyList(),
    /**
     * ⚡ v1.1：OCR 引擎**加载失败**过（区别于「还没加载」）。
     *
     * 三态徽章需要的第三个信息：只靠 `ocrLoaded = false` 无法区分
     * 「用户还没点」和「点了但炸了」——前者该是灰点（提示去点按钮），
     * 后者该是红点（提示去看日志）。
     *
     * 置位：`loadOcr()` 失败分支；清零：加载成功 / 释放成功。
     */
    val ocrLoadFailed: Boolean = false,
    /** ⚡ v1.1：翻译引擎加载失败过（语义同 [ocrLoadFailed]） */
    val mtLoadFailed: Boolean = false,
)