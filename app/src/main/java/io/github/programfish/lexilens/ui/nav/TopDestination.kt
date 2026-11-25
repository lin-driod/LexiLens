package io.github.programfish.lexilens.ui.nav

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Storefront
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Storefront
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.ui.graphics.vector.ImageVector

/**
 * 应用顶层导航结构
 *
 * ## 信息架构决策（v1.0）
 *
 * 用户要求：**底部只要两栏 + 设置放右上角**。我在此基础上按 M3 规范细化：
 *
 * ```
 * ┌─────────────────────────────────────┐
 * │  [页面标题]                    ⚙️   │  ← TopAppBar，设置仅在首页
 * │                                     │
 * │            主内容区                  │
 * │                                     │
 * │  ─────────────────────────────────  │
 * │   [🌐 翻译]      [🏪 模型商店]       │  ← NavigationBar（2 项）
 * └─────────────────────────────────────┘
 * ```
 *
 * ### 为什么只有两个底部项
 *
 * M3 的 NavigationBar 是 **3~5 项** 的设计。两个项在规范上偏少，
 * 但**这是工具类 App 的正确取舍**：
 *
 * - 「翻译」是**唯一主任务**，用户 95% 时间都在这里；
 * - 「模型商店」是**低频配置**，但比设置更常访问（要下载模型）；
 * - 日志、内存自检、深色模式 → 全是**调试/配置**，收进设置。
 *
 * 如果把日志也放底部，用户会被一个"只有开发才看"的页面长期占位。
 *
 * ### 为什么设置放 TopAppBar 而不是底部
 *
 * 设置是**跳出主流程**的动作。放右上角符合"工具类 App"的通用心智
 * （微信、Chrome、相册都是右上角齿轮）。放底部会和主任务抢平级权重。
 *
 * ### 为什么不用 NavigationRail / 抽屉
 *
 * 那是平板/大屏布局。手机端底部导航是最优解
 * （拇指自然落点在屏幕下半部）。
 */
enum class TopDestination(
    /** 底部导航显示的短标签 */
    val label: String,
    /** TopAppBar 显示的页面标题（描述"当前页面"，不是 App 名） */
    val title: String,
    /** 未选中图标 */
    val iconOutlined: ImageVector,
    /** 选中图标（M3 规范：选中时用实心，增强"当前位置"信号） */
    val iconFilled: ImageVector,
) {
    /**
     * 首页：拍照 → 识别 → 翻译
     *
     * 标题用「翻译」而不是「Lexilens」—— M3 明确要求 AppBar 标题
     * **描述当前页面内容**，不是品牌名（品牌名在启动页和关于页）。
     */
    TRANSLATE(
        label = "翻译",
        title = "翻译",
        iconOutlined = Icons.Outlined.Translate,
        iconFilled = Icons.Rounded.Translate,
    ),

    /** 模型商店 */
    STORE(
        label = "模型商店",
        title = "模型商店",
        iconOutlined = Icons.Outlined.Storefront,
        iconFilled = Icons.Rounded.Storefront,
    ),
    ;

    companion object {
        /** 设置图标（不是底部项，只出现在 TopAppBar） */
        val settingsIcon: ImageVector = Icons.Outlined.Settings
        val settingsIconFilled: ImageVector = Icons.Rounded.Settings
    }
}