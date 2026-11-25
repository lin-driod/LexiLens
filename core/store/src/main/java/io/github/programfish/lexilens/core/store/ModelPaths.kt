package io.github.programfish.lexilens.core.store

import java.io.File

/**
 * ⚡ v1.7.4：模型路径的**单一真相源**。
 *
 * ## 为什么必须有这个类（v1.7.3 的血的教训）
 *
 * v1.7.3 之前，「手动放置目录」这份清单在**两个模块各写了一遍**：
 *
 * | 位置 | 清单内容 |
 * |---|---|
 * | `ModelStore.EXTERNAL_DIRS` | Lexilens / **SnapLingo** / Download/Lexilens / Download/SnapLingo |
 * | `ModelLocator.candidates()` | Lexilens / Download/Lexilens / Lexilens（重复） |
 *
 * 于是同一个 App 里出现了**三种互相矛盾的结论**（用户实测截图）：
 *
 * - 商店页：「已安装」+ 卸载按钮 —— 因为 ModelStore 认 `/sdcard/SnapLingo` 里那 470MB
 * - 设置页：「未检测到可用模型」—— 因为 ModelLocator 不认 SnapLingo，扫出来 0 个档位
 * - 设置页存储：「470.1 MB」—— 又是按 ModelStore 的算法统计的
 *
 * 用户的原话是「这完全自相矛盾呀」，本质就是**两套判据打对台**。
 * 更严重的是卸载：点卸载 → 删私有目录 → refresh() 又把 SnapLingo 那份扫回来
 * → `isInstalled()` 仍为 true → 按钮纹丝不动 → 用户看到「按了毫无反应」。
 *
 * 现在只在这里定义一次。任何模块要外部路径都必须引用 [EXTERNAL_DIRS]，
 * 从结构上杜绝第三次分叉。
 *
 * ## 支持子目录（v1.7.4 新增）
 *
 * 以前只能平铺放在根目录，文件名还必须一字不差。现在允许：
 *
 * ```
 * /sdcard/Lexilens/
 *   ├── det_inference.onnx              ← 老的平铺方式，仍然支持
 *   ├── rec_inference.onnx
 *   ├── ocr-small/                      ← 新增：子目录，两个 OCR 档位可以共存
 *   │     ├── det_inference.onnx
 *   │     └── rec_inference.onnx
 *   └── mt-hy2-q8/                      ← 新增：子目录
 *         └── model.gguf
 * ```
 *
 * [bundleDirs] 会返回「根目录 + 每个一级子目录」，调用方逐个当作候选。
 * 只递归一层 —— 再深就容易把用户的无关文件误认成模型。
 */
object ModelPaths {

    /** 主目录名（App 从 SnapLingo 改名后统一用这个） */
    const val DIR_NAME = "Lexilens"

    /**
     * 「手动放置」的模型目录，按优先级排序。
     *
     * ## 语义（**只读，不归本 App 管**）
     *
     * 用户自己从 HF / ModelScope 下载后丢进来的文件。
     * 我们能读、能用于推理、能在商店里显示「已安装」，
     * 但**卸载时不能默认删掉它** —— 那是用户的文件，不是我们装的。
     * 用户要删得显式点「删除外部文件」并二次确认。
     *
     * ## 为什么还留着 SnapLingo
     *
     * App 原名 SnapLingo，老用户的模型就在那儿。突然不认等于模型凭空消失。
     * 保留兼容的成本只是多扫两个目录，几乎为零。
     */
    val EXTERNAL_DIRS: List<File> = listOf(
        File("/sdcard/$DIR_NAME"),
        File("/sdcard/SnapLingo"),
        File("/sdcard/Download/$DIR_NAME"),
        File("/sdcard/Download/SnapLingo"),
    )

    /** 主目录（用户今后手动放应该用这个） */
    fun primaryDir(): File = EXTERNAL_DIRS.first()

    /**
     * 确保主目录存在。
     *
     * 以前设置页提示「把模型放到 /sdcard/Lexilens/」，但那个目录**从未被创建**，
     * 用户去文件管理器根本找不到 —— 提示指向了一个不存在的地方。
     *
     * 只创建主目录，不创建 Download/Lexilens 等备选 ——
     * 备选目录只是兼容历史放置习惯，主动创建会让用户困惑「到底该放哪」。
     *
     * 失败是**正常情况**（没有「所有文件访问」权限时无法在 /sdcard 建目录），
     * 所以完全静默，等用户授权后下次启动会成功创建。
     *
     * @return true 表示目录现在可用
     */
    fun ensurePrimaryDir(): Boolean {
        val primary = primaryDir()
        if (primary.isDirectory) return true
        return runCatching { primary.mkdirs() || primary.isDirectory }.getOrDefault(false)
    }

    /**
     * 所有「可能装着模型」的目录：**根目录 + 每个一级子目录**。
     *
     * 跳过隐藏目录（`.` 开头，比如 `.download`、`.thumbnails`），
     * 也跳过不可读的 —— 有些 ROM 的某些子目录会因 SELinux 而不可读。
     *
     * 返回顺序稳定（根目录在前，子目录按名字排序），便于日志对账。
     */
    fun bundleDirs(): List<File> = EXTERNAL_DIRS.flatMap { root ->
        if (!root.isDirectory || !root.canRead()) return@flatMap emptyList()
        val subDirs = root.listFiles()
            ?.filter { it.isDirectory && it.canRead() && !it.name.startsWith(".") }
            ?.sortedBy { it.name }
            ?: emptyList()
        listOf(root) + subDirs
    }

    /** 诊断用：把每个候选目录的实际状态拼成一段可读文本 */
    fun describe(): String = buildString {
        for (dir in EXTERNAL_DIRS) {
            append(dir.absolutePath)
            append(" : ")
            appendLine(
                when {
                    !dir.exists() -> "不存在"
                    !dir.canRead() -> "无权读取"
                    else -> {
                        val files = dir.listFiles()?.map { it.name } ?: emptyList()
                        if (files.isEmpty()) "空目录"
                        else "✓ ${files.size} 项: ${files.joinToString()}"
                    }
                }
            )
        }
    }.trim()
}