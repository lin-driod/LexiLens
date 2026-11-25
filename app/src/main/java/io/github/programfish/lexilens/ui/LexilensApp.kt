package io.github.programfish.lexilens.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CleaningServices
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import io.github.programfish.lexilens.ui.components.TopToastHost
import io.github.programfish.lexilens.ui.nav.TopDestination

/**
 * Lexilens 应用骨架 —— v1.0
 *
 * ## 整体结构
 *
 * ```
 * ┌─────────────────────────────────────┐
 * │ 翻译                        ⚙️      │  ← TopAppBar
 * │                                     │
 * │    ┌───────────────────────────┐    │
 * │    │  内容区（页面各不相干）    │    │
 * │    └───────────────────────────┘    │
 * │                          [📷 拍照]  │  ← ExtendedFAB（仅翻译页）
 * │  ─────────────────────────────────  │
 * │   [🌐 翻译]      [🏪 模型商店]      │  ← NavigationBar
 * └─────────────────────────────────────┘
 * ```
 *
 * ## 几点设计取舍
 *
 * ### ① 只用 `when` 切换页面，不引入 Navigation Compose
 *
 * 我们只有 2 个底部页 + 1 个设置页 + 1 个裁切页。用 `when` 分支就够了：
 * - Navigation Compose 会带来 NavController、路由图、NavHost 容器；
 * - 对这么小的页面数，**收益低于复杂度成本**；
 * - 裁切页需要"返回时保留原状态"，`when` 天然做到（状态都在 ViewModel 里）。
 *
 * 如果以后页面超过 6~7 个，再引入 Navigation 也不迟，迁移成本很低。
 *
 * ### ② FAB 只在翻译页出现
 *
 * 模型商店的主操作是"下载/卸载"，跟拍照无关。在商店页挂一个拍照 FAB
 * 会让用户困惑（M3 规范：FAB 必须与当前页面主任务相关）。
 *
 * ### ③ FAB 用 Extended 形式（带文字）
 *
 * 纯图标 FAB 需要用户猜含义。带文字「拍照」零认知成本。
 * M3 Expressive 也推荐在主要操作上使用 Extended 形式。
 *
 * ### ④ 裁切 / 设置是"全屏接管"（early return）
 *
 * 这两页打开时连底部导航都要藏起来 —— 否则用户会误触切页，
 * 打断正在进行的手势操作（裁切尤其明显）。
 *
 * ### ⑤ 提示条（v1.0.3 修正：为什么要在三处各挂一次）
 *
 * 因为 early return 意味着**同一时刻只有一支分支真的在组合**：
 * 进设置页时主 Scaffold 压根没被调用。所以提示条不能只挂在"外面"，
 * 必须三条渲染路径各挂一次 [TopToastHost]。
 *
 * 旧版只挂在主 Scaffold 的 `snackbarHost` 上 → 在设置页点「释放引擎」
 * 永远看不到提示。这是用户报告的"还是没有提示"的真正原因之一。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LexilensApp(
    currentTab: TopDestination,
    onTabChange: (TopDestination) -> Unit,
    /** 设置页是否打开（全屏接管） */
    settingsOpen: Boolean,
    onOpenSettings: () -> Unit,
    /** 裁切页是否打开（全屏接管，优先级高于设置） */
    cropping: Boolean,
    translateContent: @Composable () -> Unit,
    storeContent: @Composable () -> Unit,
    settingsContent: @Composable () -> Unit,
    cropContent: @Composable () -> Unit,
    /** 是否显示 FAB（有图片待处理时隐藏，避免遮挡内容） */
    showFab: Boolean,
    onFabClick: () -> Unit,
    fabLabel: String = "拍照",
    /**
     * 要弹出的顶部提示（来自 ViewModel 的 releaseOcr/releaseMt 等）。
     * 传 null 表示没有待显示的提示。
     */
    toastText: String? = null,
    /** 提示已接管后回调，让 ViewModel 清掉，避免重复弹 */
    onToastShown: () -> Unit = {},
    /**
     * ⚡ v1.1：一键释放全部引擎（扫把按钮）。
     *
     * 旧版只能进设置页 → 滚到「性能」卡片 → 点「释放全部引擎」，
     * 路径太深。现在把入口提到 AppBar 上，跟设置图标并排：
     *
     * ```
     * 翻译                    🧹  ⚙️
     * ```
     *
     * 图标选 [androidx.compose.material.icons.outlined.CleaningServices]
     * （扫把）——「清理/释放资源」的语义比垃圾桶更贴切（垃圾桶暗示删数据）。
     */
    onReleaseAll: () -> Unit = {},
    /**
     * ⚡ v1.4.3：模型商店页的「刷新」按钮。
     *
     * ## 为什么搬到这里
     *
     * 用户原话：「模型商店那一页，那个刷新功能。它单独占了一行，感觉不太合适。
     * 你给它刷新功能移到模型商店那四个字的右边去。这样的话，下面那两个卡片
     * 就可以往上挪，整个界面会显得更紧密、更紧凑一些。」
     *
     * 原来它在页面顶部单独占一行（只有右侧一个小刷新按钮，左边是空的），
     * 白白吃掉约 48dp 的纵向空间。移到 TopAppBar 的 actions 区后：
     * - 纵向空间直接还给内容（两张分组卡片上移）
     * - 「刷新」和「模型商店」这个标题在同一个视觉行，语义也更贴
     *
     * 传 null 表示当前页面没有刷新动作（非商店页），此时不渲染该按钮。
     */
    onRefreshStore: (() -> Unit)? = null,
) {
    // 裁切页优先级最高：它是"专注模式"，任何导航都不该出现
    if (cropping) {
        cropContent()
        return
    }

    if (settingsOpen) {
        // ⚡ v1.0.3：设置页是**独立渲染**的（early return，不走主 Scaffold），
        //   所以提示条必须在它这里也挂一次。只挂主 Scaffold 的话，
        //   在设置页点「释放引擎」永远看不到提示。
        Box(Modifier.fillMaxSize()) {
            settingsContent()
            TopToastHost(
                toastText = toastText,
                onToastShown = onToastShown,
                modifier = Modifier.align(Alignment.TopCenter),
            )
        }
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = currentTab.title,
                        // M3 规范：AppBar 标题用 titleLarge（22sp）描述**当前页面**
                        style = MaterialTheme.typography.titleLarge,
                    )
                },
                actions = {
                    // ⚡ v1.4.3：商店页的「刷新」—— 放在标题右侧、扫把左侧。
                    //
                    // 顺序说明：刷新是**页面内动作**（重读模型列表），
                    // 扫把/设置是**全局动作**。把页面内动作放在更靠标题的一侧，
                    // 符合"就近原则"（动作越局部，越靠近它作用的内容）。
                    onRefreshStore?.let { refresh ->
                        IconButton(onClick = refresh) {
                            Icon(
                                imageVector = Icons.Outlined.Refresh,
                                contentDescription = "刷新模型列表",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    // ⚡ v1.1：一键释放全部引擎 —— 放在设置图标**左侧**
                    //   用户要求「设置图标的左边再放一个小图标」。
                    //   为什么不放右侧？右侧是 AppBar 的最远端，是"最后一道门"
                    //   （设置），释放引擎是常用操作，不该比设置更难够到。
                    IconButton(onClick = onReleaseAll) {
                        Icon(
                            imageVector = Icons.Outlined.CleaningServices,
                            contentDescription = "释放全部引擎",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(
                            imageVector = TopDestination.settingsIcon,
                            contentDescription = "设置",
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    // M3 里 AppBar 默认就是 surface 色。
                    // primary 色 AppBar 是 M2 遗留风格，看起来"太重"。
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
            )
        },

        bottomBar = {
            NavigationBar(
                containerColor = MaterialTheme.colorScheme.surfaceContainer,
            ) {
                TopDestination.entries.forEach { dest ->
                    val selected = dest == currentTab
                    NavigationBarItem(
                        selected = selected,
                        onClick = { onTabChange(dest) },
                        icon = {
                            Icon(
                                // 选中用实心、未选中用描边 —— M3 标准做法，
                                // 比单纯改颜色更容易辨认"我在哪"
                                imageVector = if (selected) dest.iconFilled else dest.iconOutlined,
                                contentDescription = dest.label,
                            )
                        },
                        label = { Text(dest.label) },
                    )
                }
            }
        },

        floatingActionButton = {
            if (showFab && currentTab == TopDestination.TRANSLATE) {
                ExtendedFloatingActionButton(
                    onClick = onFabClick,
                    icon = { Icon(Icons.Outlined.PhotoCamera, contentDescription = null) },
                    text = { Text(fabLabel) },
                )
            }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier
                    .fillMaxSize()
                    .padding(padding),
            ) {
                when (currentTab) {
                    TopDestination.TRANSLATE -> translateContent()
                    TopDestination.STORE -> storeContent()
                }
            }
            // 提示条叠在内容之上（顶部），不占内容布局空间
            TopToastHost(
                toastText = toastText,
                onToastShown = onToastShown,
                modifier = Modifier.align(Alignment.TopCenter),
            )
        }
    }
}