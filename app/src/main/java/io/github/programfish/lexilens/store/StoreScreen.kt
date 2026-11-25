package io.github.programfish.lexilens.store

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.programfish.lexilens.core.store.ModelStore
import io.github.programfish.lexilens.ui.theme.Spacing

/**
 * 模型商店 —— ⚡ v1.4 重构（层级化）
 *
 * ## 本次改动：解决"太杂乱"
 *
 * 用户原话：「模型商店那一边，实在是太杂乱了。我想着，比如你那个大标签 OCR 模型，
 * 应该用一些方式让它更显眼一些，不要和普通的模型名称混在一起。」
 *
 * ### 改前的问题
 *
 * 两类模型（OCR / 翻译）用**完全相同的卡片样式**，只有上方一个小标题区分。
 * 结果：
 * - OCR 是拍照翻译的**前置能力**（没有它整个 App 不能用），却和普通翻译模型长得一样
 * - 用户要在一堆同质卡片里找到"哪个是必须装的"
 *
 * ### 改后的层级
 *
 * ```
 * ┌──────────────────────────────────────┐
 * │  ┌─ OCR 识别模型  [必装] ──────────┐ │  ← 强调容器（primaryContainer 淡底 + 描边）
 * │  │  📄 大标题（titleMedium + 图标） │ │
 * │  │  说明文字                        │ │
 * │  │  ┌────────────────────────────┐ │ │
 * │  │  │  型号卡片（白色，嵌在容器内）│ │ │
 * │  │  └────────────────────────────┘ │ │
 * │  └──────────────────────────────────┘ │
 * │                                        │
 * │  翻译模型                              │  ← 普通标题
 * │  ┌──────────────────────┐              │
 * │  │ 型号卡片（普通）      │              │
 * │  └──────────────────────┘              │
 * └──────────────────────────────────────┘
 * ```
 *
 * 关键差异（不靠颜色靠**结构**）：
 * 1. OCR 整组装进一个**强调容器**（淡色底 + 细描边 + 内嵌卡片），视觉上"成块"
 * 2. 组标题用 `titleMedium + 图标`，翻译组用 `labelLarge`（低一级）
 * 3. OCR 型号卡片底色是 `surface`（在强调容器里"浮起来"），翻译卡片是 `surfaceContainerLow`
 * 4. 按钮样式也分开了：OCR 用填充按钮（主要动作），翻译用描边按钮
 *
 * ## 为什么占用空间搬走了
 *
 * 「已占用 XXX MB」是**配置信息**，不是商店页的浏览内容。
 * 用户来商店是为了"装什么"，不是为了看磁盘统计。
 * 已移到「设置 → 存储」，那里才是它该在的地方。
 */
@Composable
fun StoreScreen(vm: StoreViewModel) {
    val s by vm.state.collectAsStateWithLifecycle()

    Column(Modifier.fillMaxSize()) {
        // ⚡ v1.4.3：顶栏整行删除 —— 「刷新」已移到 TopAppBar 的 actions 里
        // （「模型商店」标题右侧）。这里不再占一行纵向空间，两张分组卡片直接上移。
        //
        // 保留的唯一下载进度条：它必须在**页面内**，
        // 因为下载中要显示百分比，AppBar 里塞不下（图标区宽度有限）。

        if (s.downloading != null) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.pageHorizontal, vertical = Spacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LinearProgressIndicator(
                    progress = { s.progress.percent / 100f },
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(Spacing.sm))
                Text(
                    text = "${s.progress.percent}%",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // ---------- 错误 ----------
        s.error?.let { err ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.pageHorizontal)
                    .background(
                        MaterialTheme.colorScheme.errorContainer,
                        MaterialTheme.shapes.small,
                    )
                    .padding(horizontal = Spacing.md, vertical = Spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Outlined.WarningAmber,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                )
                Spacer(Modifier.width(Spacing.sm))
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
            Spacer(Modifier.height(Spacing.sm))
        }

        // ---------- 模型列表 ----------
        val ocr = s.cards.filter { it.spec.isOcr }
        val mt = s.cards.filter { !it.spec.isOcr }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = Spacing.pageHorizontal,
                end = Spacing.pageHorizontal,
                top = Spacing.sm,
                bottom = Spacing.huge,
            ),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
        ) {
            // ================= OCR 组 =================
            item {
                ModelGroup(
                    icon = Icons.Outlined.DocumentScanner,
                    title = "OCR 识别模型",
                    hint = "拍照取字的核心能力 · det + rec 成对安装，两档互斥",
                    cards = ocr,
                    vm = vm,
                    downloadingId = s.downloading,
                    progressPercent = s.progress.percent,
                    progressSource = s.progress.sourceName,
                    progressBytes = vm.fmt(s.progress.totalBytes) + " / " + vm.fmt(s.progress.totalSize),
                )
            }

            // ================= 翻译组 =================
            item {
                ModelGroup(
                    icon = Icons.Outlined.Translate,
                    title = "翻译模型",
                    hint = "只能装一个，装新的会自动卸载旧的",
                    cards = mt,
                    vm = vm,
                    downloadingId = s.downloading,
                    progressPercent = s.progress.percent,
                    progressSource = s.progress.sourceName,
                    progressBytes = vm.fmt(s.progress.totalBytes) + " / " + vm.fmt(s.progress.totalSize),
                )
            }
        }
    }
}

/**
 * 模型分组容器 —— OCR 和翻译**共用同一个组件、同一个外观**。
 *
 * ## v1.4.2：为什么两组框完全一样（不再区分主次）
 *
 * v1.4.1 我给两组都做了框，但用**浓度**区分主次：
 * OCR 是蓝色浓框、翻译是灰色淡框。
 *
 * 用户反馈：「其实你完全没必要区分这两个框的颜色。两个都搞为蓝色就行，
 * 你这样子反而看得很难受。」
 *
 * ### 为什么"浓度区分"反而难受
 *
 * 两个框在页面上是**并列、同尺寸、同位置**的关系（上下排列，中间只隔一个间距）。
 * 当两个形状地位对等时，**颜色的差异不会被读成"主次"，只会被读成"不一致"**。
 *
 * 就像两个并排的按钮，一个描边深一个描边浅 —— 用户不会觉得"深色那个更重要"，
 * 只会觉得"这里有两个不同样式的东西，是不是做错了"。
 *
 * ### 那"OCR 更关键"怎么表达
 *
 * 靠 `hint` 文字（「拍照取字的核心能力 · det + rec 成对安装」），
 * 以及**顺序**（OCR 在上，先看到）。这已经够了。
 *
 * 而且从信息架构上说，这两组其实是**平级的**：
 * 没有 OCR 不能取字，没有翻译模型不能翻译 —— 两个都缺一不可。
 * 我强行给它们分主次，本身就是一种过度设计。
 */
@Composable
private fun ModelGroup(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    hint: String,
    cards: List<ModelStore.Card>,
    vm: StoreViewModel,
    downloadingId: String?,
    progressPercent: Int,
    progressSource: String,
    progressBytes: String,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        // 两组统一：同一个淡蓝底 + 同一档蓝色描边
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f),
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.primary.copy(alpha = 0.30f),
        ),
    ) {
        Column(Modifier.padding(Spacing.md)) {
            GroupHeader(
                icon = icon,
                title = title,
                hint = hint,
            )
            Spacer(Modifier.height(Spacing.sm))
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                cards.forEach { card ->
                    ModelCard(
                        card = card,
                        vm = vm,
                        downloadingId = downloadingId,
                        progressPercent = progressPercent,
                        progressSource = progressSource,
                        progressBytes = progressBytes,
                        lowRam = vm.warnLowRam(card),
                        onInstall = { vm.install(card.spec.id) },
                        onCancel = { vm.cancelInstall() },
                        onUninstall = { vm.uninstall(card.spec.id) },
                        onDeleteExternal = { vm.deleteExternal(card.spec.id) },
                    )
                }
            }
        }
    }
}

/**
 * 组标题 —— 图标 + 标题 + 说明。两组完全一致。
 *
 * v1.4.2 之前这里按 `emphasized` 分两档字号/颜色，现在统一了：
 * 既然两组框的颜色都相同，标题再分档就会再次出现"不一致"的观感。
 */
@Composable
private fun GroupHeader(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    hint: String,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.size(22.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.width(Spacing.sm))
        Column {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = hint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ModelCard(
    card: ModelStore.Card,
    vm: StoreViewModel,
    downloadingId: String?,
    progressPercent: Int,
    progressSource: String,
    progressBytes: String,
    lowRam: Boolean,
    onInstall: () -> Unit,
    onCancel: () -> Unit,
    onUninstall: () -> Unit,
    onDeleteExternal: () -> Unit,
) {
    val spec = card.spec
    // 以 UiState 为单一真相源（v31 的教训：不要读 card.downloading 快照）
    val isThisDownloading = downloadingId == spec.id
    val otherDownloading = downloadingId != null && downloadingId != spec.id

    // ⚡ v1.7.4：删除外部文件前的确认对话框。
    // 为什么必须确认：那是**用户的文件**（他自己从 HF/ModelScope 下的），
    // 删了要重新下载 440MB。不能像删 App 自己的东西那样一点就走。
    var showDeleteConfirm by remember { mutableStateOf(false) }

    if (showDeleteConfirm) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("删除外部模型文件？") },
            text = {
                Text(
                    "这些文件在你的存储卡上（不是 App 目录）。" +
                        "删除后要重新下载才能使用。"
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        showDeleteConfirm = false
                        onDeleteExternal()
                    },
                ) { Text("删除") }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    onClick = { showDeleteConfirm = false },
                ) { Text("取消") }
            },
        )
    }

    // ⚡ v1.7.3：本卡片的「刚卸载成功」瞬时状态。
    //
    // 为什么用本地 state 而不是塞进 UiState：
    //   它纯粹是**视觉反馈**，1.5 秒后自动消失，没有任何业务含义。
    //   放进 UiState 会让 ViewModel 多一个定时器、多一次重组，
    //   而且退出页面再回来还得管它要不要清。放 Composable 里最干净。
    //
    // 触发条件：`card.installed` 从 true 变 false。用 remember 记住上一次的值。
    var justUninstalled by remember { mutableStateOf(false) }
    var wasInstalled by remember { mutableStateOf(card.installed) }
    LaunchedEffect(card.installed) {
        if (wasInstalled && !card.installed) {
            // 刚刚从「已安装」变成「未安装」→ 弹出成功态
            justUninstalled = true
            kotlinx.coroutines.delay(1500)
            justUninstalled = false
        }
        wasInstalled = card.installed
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(
            // ⚡ v1.4.1：两组卡片底色统一用 `surface`。
            //
            // 因为两组现在都在**各自的分组容器**里（一组 primaryContainer 淡底、
            // 一组 surfaceContainerLow），卡片在容器上都应该"浮起来"。
            // v1.4.0 时翻译组没有容器，卡片才用 surfaceContainerLow —— 那是历史遗留。
            containerColor = MaterialTheme.colorScheme.surface,
        ),
    ) {
        Column(Modifier.padding(Spacing.cardInner)) {
            // ---------- 标题行 ----------
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = spec.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (spec.recommended) {
                    Spacer(Modifier.width(Spacing.sm))
                    RecommendedBadge()
                }
                Spacer(Modifier.weight(0.0001f))
                Text(
                    text = card.sizeText,
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (spec.description.isNotBlank()) {
                Spacer(Modifier.height(Spacing.xs))
                Text(
                    text = spec.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // ---------- 内存警告 ----------
            if (lowRam) {
                Spacer(Modifier.height(Spacing.sm))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Outlined.WarningAmber,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.tertiary,
                    )
                    Spacer(Modifier.width(Spacing.xs))
                    Text(
                        text = "建议 ${spec.minRamGb} GB 以上内存，本机可能较吃力",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary,
                    )
                }
            }

            // ---------- 下载进度 ----------
            if (isThisDownloading) {
                Spacer(Modifier.height(Spacing.sm))
                LinearProgressIndicator(
                    progress = { progressPercent / 100f },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(Spacing.xs))
                Row(Modifier.fillMaxWidth()) {
                    Text(
                        text = progressSource.ifBlank { "正在连接下载源" },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "$progressPercent%  $progressBytes",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // ---------- 状态 ----------
            if (card.installed && !isThisDownloading) {
                Spacer(Modifier.height(Spacing.sm))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Outlined.CheckCircle,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.width(Spacing.xs))
                    Text(
                        text = "已安装",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.weight(1f))
                }
            }

            // ---------- 操作按钮 ----------
            Spacer(Modifier.height(Spacing.md))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Spacing.sm),
            ) {
                // ⚡ v1.7.3【核心修复】卸载后**就地反馈**，不再依赖顶部提示。
                //
                // 【为什么】用户反馈「卸载的提示跑太上面去了，根本没办法正常看到」。
                //   顶部提示条受 statusBarsPadding 影响，在刘海屏上容易被状态栏压住；
                //   而且用户视线在按钮上，提示跳到屏幕最上方，很容易错过。
                //
                // 【现在】按钮原地变成「已卸载 ✓」并保持 1.5 秒，
                //   用户眼睛不用离开点击位置就能确认操作成功。
                //   顶部 toast 仍然保留（显示释放了多少 MB 等细节），
                //   但**即使完全没看到 toast，也能从按钮变化知道成功了**。
                when {
                    isThisDownloading -> {
                        OutlinedButton(
                            onClick = onCancel,
                            modifier = Modifier.weight(1f),
                        ) { Text("取消下载") }
                    }

                    justUninstalled -> {
                        // 成功反馈：绿色勾 + "已卸载"，禁用点击（防止连点）
                        OutlinedButton(
                            onClick = {},
                            enabled = false,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                Icons.Outlined.CheckCircle,
                                null,
                                Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Spacer(Modifier.width(Spacing.xs))
                            Text(
                                "已卸载",
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }

                    card.installed -> {
                        // ⚡ v1.7.4：按来源分两种按钮。
                        //
                        // 【为什么必须分】以前只要是「已安装」就给「卸载」，
                        //   但模型可能在 /sdcard（用户的文件），我们无权删 →
                        //   点了什么都不发生 → 用户「怎么点都卸不掉」。
                        //
                        // 现在：商店装的给「卸载」（真删），只在外部给的给
                        //   「删除外部文件」（二次确认后真删）。两个都能删干净。
                        if (card.source == ModelStore.Card.Source.EXTERNAL_ONLY) {
                            OutlinedButton(
                                onClick = { showDeleteConfirm = true },
                                enabled = !otherDownloading,
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Outlined.Delete, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(Spacing.xs))
                                Text("删除外部文件")
                            }
                        } else {
                            OutlinedButton(
                                onClick = onUninstall,
                                enabled = !otherDownloading,
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Outlined.Delete, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(Spacing.xs))
                                Text("卸载")
                            }
                        }
                    }

                    else -> {
                        Button(
                            onClick = onInstall,
                            // 有别的模型在下载时禁用（同一时刻只允许一个下载任务）
                            enabled = !otherDownloading,
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Outlined.CloudDownload, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(Spacing.xs))
                            Text("下载安装")
                        }
                    }
                }
            }
            Spacer(Modifier.height(Spacing.sm))
        }
    }
}

/**
 * 推荐徽章。
 *
 * ## 为什么用 `tertiaryContainer` 而不是绿色
 *
 * M3 里"推荐/精选"属于**点缀强调**，对应 `tertiary` 组。
 * 旧版硬编码 `Color(0xFF2E7D32)`（Material Green 800）的问题：
 * 在深色主题下这个绿的对比度不足，字几乎看不清；
 * 而且它不属于任何 M3 角色，换主题时不会跟着变。
 */
@Composable
private fun RecommendedBadge() {
    Box(
        Modifier
            .background(
                MaterialTheme.colorScheme.tertiaryContainer,
                MaterialTheme.shapes.extraSmall,
            )
            .padding(horizontal = Spacing.xs, vertical = 2.dp),
    ) {
        Text(
            text = "推荐",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onTertiaryContainer,
        )
    }
}