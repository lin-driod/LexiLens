package io.github.programfish.lexilens.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.github.programfish.lexilens.ui.components.SectionCard
import io.github.programfish.lexilens.ui.components.ThinDivider
import io.github.programfish.lexilens.ui.theme.LocalLexilensColors
import io.github.programfish.lexilens.DebugViewModel
import io.github.programfish.lexilens.ui.theme.Spacing
import io.github.programfish.lexilens.core.store.ModelPaths

/**
 * 设置页 —— 所有"配置 / 调试 / 关于"的收容所
 *
 * ## 分组逻辑
 *
 * 按**用户的心智距离**从近到远排列：
 *
 * ```
 * 外观       ← 每天都会看，最靠前
 * 模型       ← 偶尔换（换档位/换翻译模型）
 * 性能       ← 很少动（内存自检、释放引擎）
 * 调试日志   ← 只有出问题才看，收在最后 + 默认折叠
 * 关于       ← 最底
 * ```
 *
 * ## 为什么日志要收进这里
 *
 * 旧版把日志做成一个常驻 Tab。那是**开发者的需求**，不是用户的。
 * 现在它藏在设置里，默认折叠 —— 需要时能查到，平时不打扰。
 */

/** 外观模式枚举 —— 对应 `LexilensTheme(darkTheme = ...)` */
enum class ThemeMode { SYSTEM, LIGHT, DARK }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    themeMode: ThemeMode,
    onThemeModeChange: (ThemeMode) -> Unit,
    dynamicColor: Boolean,
    onDynamicColorChange: (Boolean) -> Unit,
    logs: List<LogEntry>,
    onClearLogs: () -> Unit,
    onCheckMemory: () -> Unit,
    onReleaseAll: () -> Unit,
    onReleaseOcr: () -> Unit,
    onReleaseMt: () -> Unit,
    memoryInfo: String,
    versionName: String,
    // ---------------- ⚡ v1.0.1：模型管理 ----------------
    ocrOptions: List<String>,
    selectedOcr: String,
    onSelectOcr: (String) -> Unit,
    ggufOptions: List<DebugViewModel.UiState.GgufOption>,
    /** 当前选中模型的显示名（"Hy-MT2-1.8B 1.25bit"） */
    selectedGguf: String,
    /** 当前选中模型的路径（判断哪个 chip 选中） */
    selectedGgufPath: String?,
    onSelectGguf: (String) -> Unit,
    modelsReady: Boolean,
    onRefreshModels: () -> Unit,
    // ---------------- ⚡ v1.0.1：存储权限 ----------------
    hasStoragePermission: Boolean,
    onRequestStoragePermission: () -> Unit,
    // ---------------- ⚡ v1.4：存储占用（从模型商店移来） ----------------
    usedBytesText: String,
    deviceRamGb: Int,
    onRefreshUsedBytes: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // ⚡ v1.0.1【关键修复】必须用 Scaffold + TopAppBar。
    //
    // 【原来】裸 Column 里自己画一个 Row 当顶栏。
    //   targetSdk 35 强制 edge-to-edge 后，Column 从屏幕最顶端开始布局，
    //   返回键被画到**系统状态栏底下** —— 触摸被系统吃掉，点不动。
    //
    // 【现在】TopAppBar 自带 `windowInsets` 处理，会自动把内容推到状态栏下方。
    //   这是 Compose 里处理"顶栏避让"的标准做法，比自己算 inset 更可靠。
    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "设置",
                        style = MaterialTheme.typography.titleLarge,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = "返回")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )
        },
    ) { pad ->
        Column(
            Modifier
                .padding(pad)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Spacing.pageHorizontal),
        ) {
            Spacer(Modifier.height(Spacing.sm))

            // ---------- ⚡ v1.0.1：存储权限 ----------
            // 只在未授予时显示。首次装机没有它 → 扫不到 /sdcard 上的模型
            // → 用户会看到"模型未找到"却不知道去哪申请。
            if (!hasStoragePermission) {
                SectionCard(title = "需要授权") {
                    @Suppress("SdCardPath")
                    Text(
                        // ⚡ v1.7.5：路径由 ModelPaths.DIR_NAME 拼出来，不硬编码。
                        //
                        // ## 为什么这里 lint 报 SdCardPath 是「误报」
                        //
                        // Lint 的判据是「代码里出现 /sdcard/ 字面量」→ 建议改用
                        // `Environment.getExternalStorageDirectory()`。但那条建议针对的是
                        // **真的拿去拼文件路径**的场景（因为多用户/存储重定向会变）。
                        //
                        // 这里是**给用户看的提示文案** —— 用户要照着这句话去文件管理器
                        // 里找目录，必须显示人类认识的 `/sdcard/Lexilens/`。
                        // 用 API 拼出来反而是错的：某些 ROM 上 `getExternalStorageDirectory()`
                        // 返回 `/storage/emulated/0`，用户照着去找反而找不到。
                        //
                        // ## 但为什么还是改成了拼接
                        //
                        // 不是为了糊弄 lint，是因为**真正的风险是文案和实际路径漂移**：
                        // v1.5.0 把 App 从 SnapLingo 改名成 LexiLens 时，如果有两处
                        // 各自写死目录名，就容易只改一处。现在从 `ModelPaths.DIR_NAME`
                        // 拼出来，改目录名时文案自动跟上。
                        text = "Lexilens 需要「所有文件访问」权限，才能读取你放在 " +
                            "/sdcard/${ModelPaths.DIR_NAME}/ 里的模型文件。",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(Spacing.md))
                    Button(onClick = onRequestStoragePermission) {
                        Text("去授权")
                    }
                }
                Spacer(Modifier.height(Spacing.lg))
            }

            // ---------- ⚡ v1.0.1：模型管理 ----------
            SectionCard(
                title = "模型",
                action = {
                    TextButton(onClick = onRefreshModels) {
                        Icon(Icons.Outlined.Refresh, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(Spacing.xs))
                        Text("刷新")
                    }
                },
            ) {
                if (!modelsReady) {
                    Text(
                        text = "未检测到可用模型。去「模型商店」下载，或把模型放到 /sdcard/Lexilens/。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    // OCR 档位
                    if (ocrOptions.size > 1) {
                        Text(
                            text = "OCR 识别档位",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(Spacing.xs))
                        // 用 FilterChip 而不是下拉框：
                        // 档位通常只有 2~3 个，全部铺开比"点开下拉再选"少一步操作，
                        // 而且能一眼看到"我现在用的是哪个"
                        Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                            ocrOptions.forEach { opt ->
                                FilterChip(
                                    selected = opt == selectedOcr,
                                    onClick = { onSelectOcr(opt) },
                                    label = { Text(opt, style = MaterialTheme.typography.bodySmall) },
                                )
                            }
                        }
                        Spacer(Modifier.height(Spacing.md))
                        ThinDivider()
                        Spacer(Modifier.height(Spacing.md))
                    } else if (ocrOptions.size == 1) {
                        Text(
                            text = "OCR 档位：${ocrOptions.first()}（仅一个可用）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(Spacing.md))
                    }

                    // 翻译档位
                    Text(
                        text = "翻译模型",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(Spacing.xs))
                    if (ggufOptions.isEmpty()) {
                        Text(
                            text = "未找到翻译模型（.gguf）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                            ggufOptions.forEach { opt ->
                                FilterChip(
                                    // ⚡ v1.7.1：选中判断改用**路径**（唯一），
                                    // 显示用 label —— 因为商店安装的四个模型磁盘上都叫 model.gguf
                                    selected = opt.path == selectedGgufPath,
                                    onClick = { onSelectGguf(opt.path) },
                                    label = { Text(opt.label, style = MaterialTheme.typography.bodySmall) },
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(Spacing.xs))
                    Text(
                        text = "切换档位后需要重新加载引擎才会生效。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Spacer(Modifier.height(Spacing.lg))

            // ---------- 外观 ----------
            SectionCard(title = "外观") {
                Text(
                    "主题",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(Spacing.sm))
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    ThemeChip("跟随系统", themeMode == ThemeMode.SYSTEM) { onThemeModeChange(ThemeMode.SYSTEM) }
                    ThemeChip("浅色", themeMode == ThemeMode.LIGHT) { onThemeModeChange(ThemeMode.LIGHT) }
                    ThemeChip("深色", themeMode == ThemeMode.DARK) { onThemeModeChange(ThemeMode.DARK) }
                }

                Spacer(Modifier.height(Spacing.md))
                ThinDivider()
                Spacer(Modifier.height(Spacing.md))

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "动态取色",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            if (android.os.Build.VERSION.SDK_INT >= 31) {
                                "跟随壁纸配色（Android 12+）"
                            } else {
                                "需要 Android 12 及以上"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = dynamicColor,
                        onCheckedChange = onDynamicColorChange,
                        enabled = android.os.Build.VERSION.SDK_INT >= 31,
                    )
                }
            }

            Spacer(Modifier.height(Spacing.lg))
            // ---------- ⚡ v1.4：存储（从模型商店移来） ----------
            //
            // 【为什么搬过来】用户原话：「这个已占用多少空间，应该放到设置里面合适一点。」
            //
            // 「已占用 XXX MB」是**配置/状态信息**，不是商店页的浏览内容。
            // 商店页的职责是"选什么装"，用户在那里看到磁盘统计只会干扰决策。
            // 而设置页本来就是「查看状态 + 调整配置」的地方 —— 它属于这里。
            SectionCard(
                title = "存储",
                action = {
                    TextButton(onClick = onRefreshUsedBytes) {
                        Icon(Icons.Outlined.Refresh, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(Spacing.xs))
                        Text("刷新")
                    }
                },
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = "模型占用空间",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "已安装模型文件在设备上的实际大小",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = usedBytesText,
                        style = MaterialTheme.typography.titleSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (deviceRamGb > 0) {
                    Spacer(Modifier.height(Spacing.sm))
                    ThinDivider()
                    Spacer(Modifier.height(Spacing.sm))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "设备内存",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "低于模型建议值时，商店页会给出警告",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(
                            text = "$deviceRamGb GB",
                            style = MaterialTheme.typography.titleSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Spacer(Modifier.height(Spacing.lg))
            // ---------- 性能 ----------
            SectionCard(title = "性能") {
                Text(
                    "模型加载非常吃内存（翻译模型 441MB）。如果应用变卡或闪退，先在这里释放引擎。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(Spacing.md))
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    OutlinedButton(onClick = onCheckMemory) {
                        Icon(Icons.Outlined.Memory, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(Spacing.xs))
                        Text("内存自检")
                    }
                    OutlinedButton(onClick = onReleaseAll) {
                        Text("释放全部引擎")
                    }
                }

                // ⚡ v1.0.1：单独释放。
                //
                // 【为什么需要】两个引擎的体量差得很远：
                //   翻译模型 441MB，OCR 只有十几 MB。
                // 如果每次都只能"释放全部"，那只想腾出内存给别的 App、
                // 但还想继续用 OCR 的场景就做不到 —— 一放就得连着 OCR 一起重新加载。
                Spacer(Modifier.height(Spacing.sm))
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    OutlinedButton(onClick = onReleaseOcr) {
                        Text("仅释放 OCR")
                    }
                    OutlinedButton(onClick = onReleaseMt) {
                        Text("仅释放翻译")
                    }
                }

                if (memoryInfo.isNotEmpty()) {
                    Spacer(Modifier.height(Spacing.md))
                    CodeBlock(memoryInfo)
                }
            }

            Spacer(Modifier.height(Spacing.lg))

            // ---------- 调试日志 ----------
            SectionCard(
                title = "调试日志",
                action = {
                    TextButton(onClick = onClearLogs) {
                        Icon(Icons.Outlined.DeleteSweep, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(Spacing.xs))
                        Text("清空")
                    }
                },
            ) {
                // ⚡ v1.7.0：把 rememberLazyListState 提到 if/else 之外。
                //
                // 【问题】原来它写在 `else` 分支里。Compose 的 `remember` 是按
                //   **调用位置（槽位）** 存值的 —— 一旦 `logs` 从空变非空（或反过来），
                //   调用的分支就变了，槽位错位，listState 会被当作新状态重建，
                //   用户刚滚到的位置直接丢失。
                //
                // 【修法】提到分支外面。这样无论走哪个分支，槽位编号都稳定。
                //   代价可以忽略：即使不显示 LazyColumn，remember 一个空 state 也就几十字节。
                val listState = rememberLazyListState()
                if (logs.isEmpty()) {
                    Text(
                        "暂无日志",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    // 固定高度 + 内滚动：日志再多也不会把整个页面撑爆
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = LocalLexilensColors.current.codeSurface,
                        ),
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp),
                    ) {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.padding(Spacing.sm),
                            verticalArrangement = Arrangement.spacedBy(Spacing.hairline),
                        ) {
                            items(logs, key = { it.id }) { entry ->
                                Row {
                                    Text(
                                        text = entry.time,
                                        fontFamily = FontFamily.Monospace,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = LocalLexilensColors.current.codeOnSurface.copy(alpha = 0.55f),
                                    )
                                    Spacer(Modifier.width(Spacing.sm))
                                    Text(
                                        text = entry.text,
                                        fontFamily = FontFamily.Monospace,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = LocalLexilensColors.current.codeOnSurface,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(Spacing.lg))

            // ---------- 关于 ----------
            SectionCard(title = "关于") {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Lexilens",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.weight(1f))
                    Text(
                        "v$versionName",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontFamily = FontFamily.Monospace,
                    )
                }
                Spacer(Modifier.height(Spacing.xs))
                Text(
                    "完全离线的拍照翻译。所有识别与翻译都在本机完成，照片与文字不会离开这台设备。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(Modifier.height(Spacing.huge))
        }
    }
}

@Composable
private fun ThemeChip(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label) },
    )
}

/**
 * 代码块 —— 等宽字体 + 深底，用于日志、内存信息。
 *
 * 底色来自 [LocalLexilensColors] 的 `codeSurface`，
 * 而不是硬编码 `Color(0xFF101010)` —— 后者在浅色模式下会显得特别突兀。
 */
@Composable
private fun CodeBlock(text: String) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = LocalLexilensColors.current.codeSurface,
        ),
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = text,
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.bodySmall,
            color = LocalLexilensColors.current.codeOnSurface,
            modifier = Modifier.padding(Spacing.sm),
        )
    }
}

/** 日志条目（与 ViewModel 的 LogLine 解耦） */
/**
 * 日志条目。
 *
 * ⚡ v1.7.0：加 [id] 作为 LazyColumn 的稳定 key。
 *
 * 【为什么必须要有】原来 `items(logs)` 没传 key，Compose 只能按**位置**复用。
 * 日志是不断**追加**的列表，没有 key 时每来一条新日志，前面的项都会因为
 * "位置对应的内容变了"而重新组合 + 重绘（哪怕 text 完全没变）。
 * 调试面板一次能刷几十行，这个浪费很直观。
 *
 * 【为什么不用 time 当 key】同一秒内可能写入好几条日志（翻译流程就是），
 * time 字符串会重复，反而让 Compose 认为"同一个 item"，导致错位。
 * 用**生成时的自增下标**最稳。
 */
data class LogEntry(val id: Int, val time: String, val text: String)