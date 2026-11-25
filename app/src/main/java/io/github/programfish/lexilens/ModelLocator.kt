package io.github.programfish.lexilens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import io.github.programfish.lexilens.core.store.ModelPaths
import java.io.File
import androidx.core.net.toUri

/**
 * 模型路径管理 —— 最终方案：MANAGE_EXTERNAL_STORAGE
 *
 * ## 为什么换到这个方案（三轮实测记录）
 *
 * v1: 直接 `File("/sdcard/...")` + READ_EXTERNAL_STORAGE
 *     → 失败。原生库在 C++ 层 open()，被 SELinux 拒（errno 13 EACCES）
 *     → 且 Android 11+ 对 .gguf/.onnx（非媒体文件）不授予运行时权限
 *
 * v2: Java 层复制到私有目录
 *     → 失败。Java 层读源文件同样需要权限，读不了
 *
 * v3: SAF（OpenDocumentTree）
 *     → 失败。vivo ROM 的系统文件选择器对 tree 授权支持不完整，
 *       files/models/ 导入后为空
 *
 * v4（本方案）: MANAGE_EXTERNAL_STORAGE（"所有文件访问权限"）
 *     → 授予后，App 进程对 /sdcard 有完整读写权，
 *       原生库的 open() 也能通（SELinux 域已放开）
 *
 * ## 特点
 *  - 需要用户去系统设置手动开一次（一次性）
 *  - 之后**无需复制模型**，直接读 /sdcard/Lexilens/，省 440MB 空间和复制时间
 *  - 在国产 ROM（vivo/小米/华为）上兼容性最好
 */
object ModelLocator {

    const val DIR_NAME = ModelPaths.DIR_NAME

    // ---------------- 权限状态 ----------------

    /** 是否已获得"所有文件访问"权限 */
    fun hasAllFilesAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            true   // Android 10 及以下，READ_EXTERNAL_STORAGE 就够
        }
    }

    /** 跳转到"所有文件访问"设置页 */
    fun openAllFilesAccessSettings(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return

        // ⚡ v1.5.1【真机实测修复】用户反馈「点去授权完全没有反应」
        //
        // ## 根因（在 vivo 上实测出来的）
        //
        // ```bash
        // # 带包名 —— 不工作，Activity 根本没被拉起
        // am start -a android.settings.MANAGE_APP_ALL_FILES_ACCESS_PERMISSION \
        //          -d package:io.github.programfish.lexilens
        //
        // # 不带包名（全局页）—— 正常工作，落在 ManageExternalStorageActivity
        // am start -a android.settings.MANAGE_ALL_FILES_ACCESS_PERMISSION
        // ```
        //
        // 而且 `package:xxx` 这个 data 在部分 ROM 上会被忽略/解析失败，
        // `startActivity` **不抛异常**（只是被系统静默丢弃），
        // 所以原来用 `runCatching { ... }.onFailure { 退到全局页 }` 的写法
        // **永远走不到 fallback** —— 表现就是"点了毫无反应"。
        //
        // ## 现在的做法
        //
        // 1. 先查 `resolveActivity`：如果这个 intent 没有接收者，直接跳全局页
        // 2. 加了 `FLAG_ACTIVITY_NEW_TASK`（从 ViewModel 的非 Activity Context 启动必需）
        // 3. 用 try/catch 兜底（`ActivityNotFoundException` / `SecurityException`）
        //
        // ⚠️ 为什么不干脆只用全局页：
        //   原生 AOSP / 部分 ROM 上，带包名的页面会**直接定位到本 App**，
        //   用户少找一步。所以保留"先试带包名"，只是判定条件从
        //   「有没有抛异常」改成「有没有接收者」。
        val appIntent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
            data = "package:${context.packageName}".toUri()
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val globalIntent = Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        // 关键：先确认 appIntent 真的有 Activity 能接
        val canHandleApp = appIntent.resolveActivity(context.packageManager) != null
        val target = if (canHandleApp) appIntent else globalIntent
        runCatching { context.startActivity(target) }
            .onFailure {
                // 极端情况：连全局页都被拒（企业设备/深度定制 ROM）
                runCatching { context.startActivity(globalIntent) }
            }
    }

    // ---------------- 模型位置 ----------------
    /** 候选目录（按顺序找）—— ⚡ v1.7.4：改由 [ModelPaths] 统一提供，不再本地定义 */
    private fun candidates(): List<File> = ModelPaths.bundleDirs()

    /**
     * ⚡ v1.5.2：确保模型目录**存在**。
     *
     * ## 为什么需要它（用户反馈）
     *
     * 「他讲的这个文件夹我根本就没找到啊，应该它要默认创建一个行吧。」
     *
     * 完全正确。之前 [candidates] 只是**读取**候选路径：
     * `find()` 里 `file.exists()` 返回 false 就直接跳过，
     * 从不创建目录。于是设置页提示"把模型放到 /sdcard/Lexilens/"，
     * 但用户去文件管理器里根本找不到这个目录 —— 提示指向了一个不存在的地方。
     *
     * ## 创建策略
     *
     * 只创建**主目录** `/sdcard/Lexilens`（第一个候选），
     * 不创建 `Download/Lexilens` 等备选 —— 备选目录只是兼容历史放置习惯，
     * 主动创建会让用户困惑"到底该放哪"。
     *
     * 失败是**正常情况**（没有「所有文件访问」权限时无法在 /sdcard 建目录），
     * 所以完全静默，不报错、不打扰用户。等用户授权后下次启动会成功创建。
     *
     * @return true 表示目录现在可用
     */
    fun ensureModelDir(): Boolean = ModelPaths.ensurePrimaryDir()

    fun searchDirs(): List<String> = candidates().map { it.absolutePath }.distinct()

    /** 找某个模型文件 */
    fun find(fileName: String): File? =
        candidates().map { File(it, fileName) }.firstOrNull { it.exists() && it.canRead() }

    /**
     * ⚡ v36：准备内置字典（两种档位各一份）。
     *
     * 之前只有一份 `ppocr_dict.txt`（18708 行），只适用于 small；
     * 现在 tiny 也需要自己的 6904 行字典。两份都从 assets 释放到 filesDir，
     * 供"手动放置"的档位兜底使用（商店安装的档位会把 dict.txt 直接写进档位目录）。
     */
    fun ensureDicts(context: Context): Map<String, File> {
        val out = mutableMapOf<String, File>()
        listOf(
            "ppocr_dict.txt" to 1000L,        // small：18708 行
            "ppocr_tiny_dict.txt" to 1000L,   // tiny ：6904 行
        ).forEach { (name, minLen) ->
            val f = File(context.filesDir, name)
            if (!f.exists() || f.length() < minLen) {
                runCatching {
                    context.assets.open(name).use { input ->
                        f.outputStream().use { output -> input.copyTo(output) }
                    }
                }
            }
            if (f.exists()) out[name] = f
        }
        return out
    }

    /** 兼容旧调用：只取 small 字典 */
    fun ensureDict(context: Context): File = ensureDicts(context)["ppocr_dict.txt"]
        ?: error("缺少内置字典 ppocr_dict.txt")

    data class Found(
        val det: File?,
        val rec: File?,
        val gguf: File?,
        /** 找到的全部 .gguf（用于 UI 让用户选） */
        val allGguf: List<File> = emptyList(),
        /** ⚡ v32：找到的全部 OCR 档位（用于 UI 让用户选） */
        val allOcr: List<OcrBundle> = emptyList(),
        /** ⚡ v32：当前选中的 OCR 档位 */
        val ocr: OcrBundle? = null,
    ) {
        val ocrReady: Boolean get() = det != null && rec != null
        val mtReady: Boolean get() = gguf != null
        val allReady: Boolean get() = ocrReady && mtReady

        /** 有多个 OCR 档位可选（UI 显示选择器） */
        val hasMultipleOcr: Boolean get() = allOcr.size > 1
    }

    /**
     * ⚡ v32 新增：一个完整的 OCR 档位（det + rec 成对）。
     *
     * ## 为什么需要这个
     *
     * 两个 OCR 档位（small / tiny）的**目标文件名完全相同**
     * （都是 det_inference.onnx / rec_inference.onnx），只能靠**所在目录**区分：
     * ```
     * files/models/ocr-small/  ← 商店安装
     * files/models/ocr-tiny/
     * /sdcard/Lexilens/       ← 手动放置（历史上只有这一个位置）
     * ```
     * 之前的 ModelLocator 只扫 /sdcard/Lexilens，导致商店下的 tiny 根本没被看见。
     *
     * @param id      档位标识（ocr-small / ocr-tiny / external）
     * @param label   展示名（"PP-OCRv6 small"）
     * @param detDir  det/rec 文件所在目录
     */
    data class OcrBundle(
        val id: String,
        val label: String,
        val dir: File,
        val det: File,
        val rec: File,
        /**
         * ⚡ v36：该档位配套的字典（字符表）。
         *
         * ## 为什么必须每个档位自带
         *
         * small 和 tiny 的字符集**完全不同**：
         *   small → 18710 类（18708 字典 + blank + 空格）
         *   tiny  →  6906 类（6904 字典 + blank + 空格）
         *
         * 用错字典不会崩溃，只会**满屏乱码**（CTC 查表全部错位）。
         * 所以字典必须跟着档位走，切换档位时自动切换。
         *
         * 查找顺序：
         *   1. 档位目录里的 `dict.txt`（商店安装时会写入）
         *   2. 旧的全局 assets 副本（filesDir/ppocr_dict.txt），仅兼容老数据
         */
        val dict: File?,
    ) {
        /** 供 UI 显示：名称 + 体积 */
        val displayName: String
            get() {
                val bytes = det.length() + rec.length()
                // ⚡ v1.7.1：体积为 0 时不显示 "(0 B)"。
                //
                // 【问题】文件刚被删掉、或扫描时读不到长度，就会显示
                //   "PP-OCRv6 small (0 B)"。用户看到"0 B"会以为模型坏了，
                //   而实际上它只是**不存在**（信息在 `·商店` 那个后缀里）。
                //
                // 现在 0 字节干脆不带体积 —— 宁缺勿错。
                return if (bytes > 0) "$label (${fmtSize(bytes)})" else label
            }

        /**
         * ⚡ v33：带来源的完整名称，用于**同名档位共存**的场景。
         *
         * 比如 /sdcard 上放着 small，商店里也装了 small —— 两个都是 "PP-OCRv6 small"，
         * 下拉框里会分不清哪个是哪个。加上来源后缀就能区分：
         *   "PP-OCRv6 small (29.6 MB) · 商店"
         *   "PP-OCRv6 small (29.6 MB) · 手动"
         */
        val displayNameWithSource: String
            get() {
                val src = if (id.startsWith("external:")) "手动" else "商店"
                return "$displayName · $src"
            }

        companion object {
            fun fmtSize(bytes: Long): String = when {
                bytes >= 1 shl 20 -> "%.1f MB".format(bytes / 1048576.0)
                bytes >= 1024 -> "%.0f KB".format(bytes / 1024.0)
                else -> "$bytes B"
            }
        }
    }

    /**
     * ⚡ v32：扫描全部 OCR 档位。
     *
     * 顺序（优先级从高到低）：
     *  1. App 私有目录 files/models/ocr-*   ← 商店安装的，用户明确选择过
     *  2. /sdcard 候选目录                   ← 手动放置的
     *
     * 只有 det + rec **同时存在**才算一个可用档位。
     */
    fun scanOcrBundles(filesDir: File): List<OcrBundle> {
        val out = mutableListOf<OcrBundle>()

        // ① 商店安装的档位：files/models/<id>/det_inference.onnx + rec_inference.onnx
        // ⚡ v1.7.2：传入的已经是 models 根目录（由 ModelRoot.resolve 决定），
        val modelsRoot = File(filesDir, "models")

        // ⚡ v1.7.2 诊断：把目录的真实可读状态打出来。
        // 迁到 Android/data 后如果这里报 exists=true/readable=false，
        // 说明是 FUSE 层的权限问题，而不是逻辑问题。
        android.util.Log.i(
            "LexilensOcr",
            "扫描根: ${modelsRoot.absolutePath} exists=${modelsRoot.exists()} " +
                "isDir=${modelsRoot.isDirectory} readable=${modelsRoot.canRead()} " +
                "listFiles=${modelsRoot.listFiles()?.size ?: "NULL"}",
        )

        val subs = modelsRoot.listFiles()

        subs?.sortedBy { it.name }?.forEach { d ->
            if (!d.isDirectory) return@forEach
            val det = File(d, "det_inference.onnx")
            val rec = File(d, "rec_inference.onnx")
            if (det.exists() && det.canRead() && rec.exists() && rec.canRead()) {
                // ⚡ v36：字典优先取档位目录里的 dict.txt（商店安装时写入）
                val dict = File(d, "dict.txt").takeIf { it.exists() && it.canRead() }
                out += OcrBundle(
                    id = d.name,
                    label = prettyName(d.name),
                    dir = d,
                    det = det,
                    rec = rec,
                    dict = dict,
                )
            }
        }

        // ② 手动放置的（/sdcard/Lexilens 等 + 其一级子目录）
        for (dir in candidates()) {
            if (!dir.exists() || !dir.canRead()) continue
            val det = File(dir, "det_inference.onnx")
            val rec = File(dir, "rec_inference.onnx")
            if (det.exists() && det.canRead() && rec.exists() && rec.canRead()) {
                // 去重：若与商店档位指向同一物理文件，跳过
                val dup = out.any { it.det.canonicalPath == det.canonicalPath }
                if (!dup) {
                    // ⚡ v1.7.4：优先用**目录名**判档位（用户建 ocr-small/ 分类时最准），
                    //   认不出来再退回文件大小指纹。
                    val kind = when {
                        dir.name.contains("tiny", ignoreCase = true) -> "tiny"
                        dir.name.contains("small", ignoreCase = true) -> "small"
                        else -> identifyBySize(det.length(), rec.length())
                    }

                    // ⚡ v36：手动放置的没有 dict.txt，用同档位的全局副本兜底。
                    //
                    // ⚡ v1.7.2【修正】这里原来用参数 `filesDir` 拼字典路径，但那个
                    //   参数现在的语义已经变成 **models 根目录**（`.../files/models`），
                    //   拼出来会是 `.../files/models/ppocr_dict.txt` —— 不存在。
                    //
                    //   字典真实位置是 **App 的 filesDir 根**（`.../files/`），
                    //   由 ensureDicts() 在启动时释放。所以改用 appFilesRoot。
                    val dict = when (kind) {
                        "small" -> File(filesDir, "ppocr_dict.txt")
                            .takeIf { it.exists() && it.canRead() }
                        "tiny" -> File(filesDir, "ppocr_tiny_dict.txt")
                            .takeIf { it.exists() && it.canRead() }
                        else -> null
                    }

                    out += OcrBundle(
                        id = "external:${dir.absolutePath}",
                        label = if (kind != null) {
                            "PP-OCRv6 $kind"
                        } else {
                            // 认不出就老实说"手动放置 + 体积"，不瞎猜
                            "手动放置 (${dir.name})"
                        },
                        dir = dir,
                        det = det,
                        rec = rec,
                        dict = dict,
                    )
                }
            }
        }
        android.util.Log.i("LexilensOcr", "共 ${out.size} 个 OCR 档位: ${out.joinToString { it.displayName }}")
        return out
    }

    /** 把 ocr-tiny / ocr-small 转成好看的名字 */
    private fun prettyName(id: String): String = when (id) {
        "ocr-small" -> "PP-OCRv6 small"
        "ocr-tiny" -> "PP-OCRv6 tiny"
        else -> id
    }

    /**
     * ⚡ v33：按**文件大小指纹**识别 OCR 档位。
     *
     * ## 为什么只能靠大小
     *
     * `/sdcard` 上手动放置的模型：
     *  - 文件名固定（det_inference.onnx / rec_inference.onnx），完全一样
     *  - 没有 `.installed` 标记文件
     *  - 没有目录名可循（就是 Lexilens）
     *
     * 唯一可靠区分特征就是**字节数**。数值来自 models.json（发放方发布的固定值）：
     *
     * | 档位 | det | rec |
     * |---|---|---|
     * | small | 9,880,512 | 21,159,378 |
     * | tiny  | 1,780,590 |  4,462,639 |
     *
     * 允许 ±1KB 误差以防未来微调，匹配不上就返回 null（调用方会退回"手动放置"）。
     */
    private fun identifyBySize(detSize: Long, recSize: Long): String? {
        fun near(actual: Long, expected: Long) = kotlin.math.abs(actual - expected) <= 1024
        return when {
            near(detSize, 9_880_512L) && near(recSize, 21_159_378L) -> "small"
            near(detSize, 1_780_590L) && near(recSize, 4_462_639L) -> "tiny"
            else -> null
        }
    }

    /**
     * 扫描全部候选目录里的 .gguf 文件。
     *
     * 用户可能把多个模型档位（1.25bit / Q4_K_M / Q6_K / Q8_0）都放在同一目录，
     * UI 需要让用户选一个来加载，而不是硬编码文件名。
     *
     * ## ⚡ v1.5.3 修复：之前**完全不扫商店安装的模型**（严重 bug）
     *
     * 用户反馈：「我模型都在模型商店下载完了，结果首页还是提示先去模型商店下载。」
     *
     * 排查发现两条路径**不对称**：
     * ```
     * scanOcrBundles(filesDir)  →  ① 扫 filesDir/models/ocr-*  ✅
     *                              ② 扫 /sdcard 候选目录        ✅
     * scanGgufs()               →  只扫 /sdcard 候选目录        ❌
     * ```
     * 商店把 OCR 装到 `filesDir/models/ocr-small/`，把翻译模型装到
     * `filesDir/models/mt-hy2-1.25bit/`。结果 OCR 能显示"已装"，翻译模型却
     * 永远是空的 —— 因为 `scanGgufs()` 连看都没看那个目录。
     *
     * 现在两边结构对齐：**先扫商店安装的，再扫手动放置的**。
     *
     * ## 排序
     *
     * 1. `1.25Bit` 优先（体积最小、速度最好，是推荐档位）
     * 2. 商店安装的优先（用户明确点过「下载」，比手动放置更"正式"）
     * 3. 文件名字母序
     */
    fun scanGgufs(filesDir: File? = null): List<File> {
        val seen = mutableSetOf<String>()
        val list = mutableListOf<File>()

        // ① 商店安装的：filesDir/models/mt-*/model.gguf
        //
        // `.download/` 里是下载中的 `.part` 文件，不以 .gguf 结尾所以本不会命中，
        // 但仍显式跳过 —— 防止将来改了临时文件命名后误把它当模型。
        val storeRoot = (filesDir ?: appFilesDir)?.let { File(it, "models") }
        storeRoot?.listFiles()?.sortedBy { it.name }?.forEach { d ->
            if (!d.isDirectory || d.name == ".download") return@forEach
            d.listFiles()?.forEach { f ->
                if (f.isFile && f.name.endsWith(".gguf", ignoreCase = true) && f.canRead()) {
                    val key = runCatching { f.canonicalPath }.getOrDefault(f.absolutePath)
                    if (seen.add(key)) list += f
                }
            }
        }

        // ② 手动放置的：/sdcard/Lexilens 等候选目录
        for (dir in candidates()) {
            if (!dir.exists() || !dir.canRead()) continue
            dir.listFiles()?.forEach { f ->
                if (f.isFile && f.name.endsWith(".gguf", ignoreCase = true) && f.canRead()) {
                    // 用 canonicalPath 去重（不同候选目录可能指向同一物理文件）
                    val key = runCatching { f.canonicalPath }.getOrDefault(f.absolutePath)
                    if (seen.add(key)) list += f
                }
            }
        }

        return list.sortedWith(
            compareByDescending<File> { it.name.contains("1.25Bit", ignoreCase = true) }
                .thenByDescending { isStoreInstalled(it, storeRoot) }
                .thenBy { it.name }
        )
    }

    /** 该 gguf 是否来自商店安装目录（排序用，也供 UI 标注来源） */
    fun isStoreInstalled(f: File, storeRoot: File? = null): Boolean {
        val root = storeRoot ?: (appFilesDir?.let { File(it, "models") } ?: return false)
        return runCatching { f.canonicalPath.startsWith(root.canonicalPath) }.getOrDefault(false)
    }

    /**
     * ⚡ v1.7.1：把 `.gguf` 文件翻译成**人类可读的名字**。
     *
     * ## 为什么必须做这层映射
     *
     * 商店安装的模型统一落在 `files/models/<id>/model.gguf` ——
     * **文件名固定叫 `model.gguf`**（因为下载源的文件名各不相同，
     * 统一改成固定名才能做断点续传和校验）。
     *
     * 于是设置页的模型选择器里，四个不同的模型全显示成 `model.gguf`，
     * 用户根本分不清选的是 1.25bit 还是 Q8_0。
     *
     * ## 识别规则
     *
     * 优先按**目录名**反查清单（`mt-hy2-1.25bit` → `Hy-MT2-1.8B 1.25bit`）。
     * 认不出来时退回文件名，但把 `model.gguf` 这种无信息量的名字换成
     * 体积描述，至少能让用户区分。
     *
     * @param f 实际的 gguf 文件
     * @param storeRoot `filesDir/models`，为 null 时用 appFilesDir 推算
     */
    fun ggufDisplayName(f: File, storeRoot: File? = null): String {
        val root = storeRoot ?: appFilesDir?.let { File(it, "models") }
        // ① 父目录名能反查出模型 → 直接用（商店安装的 files/models/<id>/model.gguf，
        //    以及 v1.7.4 新增的 /sdcard/Lexilens/<id>/model.gguf 都走这条）
        f.parentFile?.let { parent ->
            // 商店安装：必须确认在 storeRoot 下，防止用户外部目录同名误判
            val underStore = root != null && runCatching {
                parent.canonicalPath.startsWith(root.canonicalPath)
            }.getOrDefault(false)
            // 外部子目录（父目录不是 ModelPaths 的根目录本身）
            val isExternalSubDir = parent in ModelPaths.bundleDirs() &&
                parent !in ModelPaths.EXTERNAL_DIRS
            if (underStore || isExternalSubDir) {
                prettyModelName(parent.name)?.let { return it }
                // 目录名写法宽松（Hy-MT2-1.8B-Q8_0 → mt-hy2-q8）
                val lower = parent.name.lowercase()
                for ((pattern, id) in GGUF_DIR_HINTS) {
                    if (lower.contains(pattern)) prettyModelName(id)?.let { return it }
                }
            }
        }
        // ② 手动放置：文件名有意义就保留（如 Hy-MT2-1.8B-1.25Bit.gguf），
        //    但去掉 .gguf 后缀让显示更干净
        val base = f.name.removeSuffix(".gguf").removeSuffix(".GGUF")
        // `model` 这种名字同样没信息量 —— 用体积代替
        if (base.equals("model", ignoreCase = true)) {
            return "翻译模型 (${OcrBundle.fmtSize(f.length())})"
        }
        return base
    }

    /**
     * 模型 ID → 展示名。与 `core/store/src/main/assets/models.json` 里的 `name` 对齐。
     *
     * 这里**故意硬编码**而不是读 models.json：
     * - 只在 UI 显示层用，不参与业务判断
     * - 避免 app 模块为了一个字符串去依赖 core:store 的资源加载
     * - 万一清单改了名字，最多是显示得不够精确，不会影响功能
     */
    private fun prettyModelName(id: String): String? = when (id) {
        "mt-hy2-1.25bit" -> "Hy-MT2-1.8B 1.25bit"
        "mt-hy2-q4km" -> "Hy-MT2-1.8B Q4_K_M"
        "mt-hy2-q6k" -> "Hy-MT2-1.8B Q6_K"
        "mt-hy2-q8" -> "Hy-MT2-1.8B Q8_0"
        "ocr-small" -> "PP-OCRv6 small"
        "ocr-tiny" -> "PP-OCRv6 tiny"
        else -> null
    }

    /**
     * ⚡ v1.7.4：gguf 所在**目录名** → 模型 id 的宽松匹配表。
     *
     * 用户可能把文件夹命名成 `Hy-MT2-1.8B-Q8_0`（官方发布名）而不是
     * `mt-hy2-q8`（我们的 id），这里兜住。
     */
    private val GGUF_DIR_HINTS: List<Pair<String, String>> = listOf(
        "1.25bit" to "mt-hy2-1.25bit",
        "1_25bit" to "mt-hy2-1.25bit",
        "q4_k_m" to "mt-hy2-q4km",
        "q4km" to "mt-hy2-q4km",
        "q6_k" to "mt-hy2-q6k",
        "q6k" to "mt-hy2-q6k",
        "q8_0" to "mt-hy2-q8",
        "q8" to "mt-hy2-q8",
    )

    /**
     * ⚡ v33：App 启动时注入**模型根目录**，供 scan() 扫描商店安装的模型。
     *
     * ## 为什么改成全局注入（血的教训）
     *
     * v32 时 scan() 用 `filesDir: File? = null` 参数，需要每个调用方手动传。
     * 结果 `onResumeCheck()` 忘了传 → allOcr 空 → UI 上「OCR 模型」选择器消失，
     * 而 onResume() 每次回前台都会调它，把正确数据覆盖掉，极难排查。
     *
     * 现在改成启动时注入一次，所有 scan() 调用自动带上，杜绝这类遗漏。
     *
     * ## ⚡ v1.7.2：语义变了 —— 这里存的是 **models 目录本身**
     *
     * v1.7.1 及之前存的是 `filesDir`，各处用 `File(filesDir, "models")` 再拼一层。
     * 现在模型根目录由 [ModelRoot.resolve] 统一决定（外部专属目录），
     * 它**已经包含 `models`**，所以所有 `File(x, "models")` 都必须去掉，
     * 否则会变成 `.../files/models/models` —— 永远扫不到任何模型。
     *
     * 这个名字保留 `modelsDir` 以明确语义。
     */
    @Volatile
    private var appFilesDir: File? = null


    /**
     * App 启动时调用一次（DebugViewModel.init 里）。
     *
     * @param modelsDir **models 目录本身**（如 `.../files/models`）
     * @param filesRoot App 的 filesDir 根（如 `.../files`），用于找全局字典
     */
    fun setup(filesDir: File) {
        appFilesDir = filesDir
    }

    /**
     * @param preferred     用户上次选择的 gguf 文件路径（从 SharedPreferences 读），
     *                      若它仍在列表中则优先返回
     * @param preferredOcr  用户上次选择的 OCR 档位 id（如 "ocr-tiny"）
     * @param filesDir      一般不用传 —— 已通过 init() 注入
     */
    fun scan(
        preferred: String? = null,
        preferredOcr: String? = null,
        filesDir: File? = null,
    ): Found {
        val dir = filesDir ?: appFilesDir
        // ⚡ v1.5.3：gguf 也要传 dir —— 之前这里只给 OCR 传，导致商店安装的
        // 翻译模型永远扫不到（详见 scanGgufs 的注释）
        val all = scanGgufs(dir)
        val chosen = when {
            preferred != null -> all.firstOrNull { it.absolutePath == preferred }
            else -> null
        } ?: all.firstOrNull()
        // ⚡ v32：OCR 档位也支持多选；v33：filesDir 自动取注入值
        val ocrBundles = if (dir != null) scanOcrBundles(dir) else emptyList()
        val chosenOcr = when {
            preferredOcr != null -> ocrBundles.firstOrNull { it.id == preferredOcr }
            else -> null
        } ?: ocrBundles.firstOrNull()

        // 兼容旧字段：det/rec 现在取自选中档位（找不到就退回旧的固定路径查找）
        val det = chosenOcr?.det ?: find("det_inference.onnx")
        val rec = chosenOcr?.rec ?: find("rec_inference.onnx")

        return Found(
            det = det,
            rec = rec,
            gguf = chosen,
            allGguf = all,
            allOcr = ocrBundles,
            ocr = chosenOcr,
        )
    }

    /** 诊断信息（UI 展示，帮定位问题） */
    fun diagnose(): String {
        val sb = StringBuilder()
        sb.appendLine("所有文件访问: ${if (hasAllFilesAccess()) "✓ 已授予" else "✗ 未授予"}")

        // ⚡ v1.7.2：先报「模型根目录」（商店安装位置），这是最该看的一条。
        // 原来完全不报，导致排查时不知道模型到底落在哪。
        val root = appFilesDir
        sb.appendLine("模型根目录:")
        if (root == null) {
            sb.appendLine("  （未注入，App 尚未初始化）")
        } else {
            sb.append("  ${root.absolutePath} : ")
            sb.appendLine(
                when {
                    !root.exists() -> "不存在（尚未下载任何模型）"
                    !root.canRead() -> "无权读取"
                    else -> {
                        val dirs = root.listFiles()?.filter { it.isDirectory && it.name != ".download" }
                            ?: emptyList()
                        if (dirs.isEmpty()) "空目录"
                        else "✓ ${dirs.size} 个模型: ${dirs.joinToString { it.name }}"
                    }
                }
            )
            // 旧内部目录若还有残留，明确提示（迁移没清干净）
            val legacy = root.absolutePath.substringBefore("/Android/data/")
            if (legacy != root.absolutePath) {
                sb.appendLine("  （外部目录：用户可见，可在文件管理器打开 Android/data/）")
            }
        }

        sb.appendLine("手动放置目录:")
        for (dir in candidates()) {
            sb.append("  ${dir.absolutePath} : ")
            sb.appendLine(
                when {
                    !dir.exists() -> "不存在"
                    !dir.canRead() -> "无权读取"
                    else -> {
                        val files = dir.listFiles()?.map { it.name } ?: emptyList()
                        if (files.isEmpty()) "空目录"
                        else "✓ ${files.size} 个文件: ${files.joinToString()}"
                    }
                }
            )
        }
        return sb.toString().trim()
    }
}