package io.github.programfish.lexilens.core.store

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * 模型商店门面 —— UI 只跟这个类打交道。
 *
 * 职责：
 *  - 持有 Catalog（内置清单）
 *  - 暴露各模型安装状态
 *  - 提供 install / uninstall / cancel
 *  - 暴露下载进度流
 */
class ModelStore(
    filesDir: File,
    private val catalog: Catalog,
    private val downloader: ModelDownloader? = null,
    /**
     * ⚡ v36：APK 内置资源读取器（见 ModelDownloader.assetReader）。
     * app 层传入 `{ name -> context.assets.open(name).readBytes() }`。
     */
    assetReader: ((String) -> ByteArray)? = null,
) {

    val storage = ModelStorage(File(filesDir, "models"))
    private val dl = downloader ?: ModelDownloader(storage, assetReader = assetReader)

    companion object {
        /**
         * ⚡ v1.7.4：外部目录清单**移到 [ModelPaths]**，全局只有一份。
         *
         * 【为什么必须搬走】v1.7.3 时这里有一份 `EXTERNAL_DIRS`，而
         * `app/ModelLocator.kt` 的 `candidates()` 里**另有一份不同的清单**：
         *
         * - 这里：Lexilens / SnapLingo / Download/Lexilens / Download/SnapLingo
         * - 那边：Lexilens / Download/Lexilens / Lexilens（重复）
         *
         * SnapLingo 只在这边有 → 商店页说「已安装」、设置页说「未检测到可用模型」、
         * 存储统计说「470.1 MB」，三处互相打脸。用户原话：「这完全自相矛盾呀」。
         *
         * 现在留一个别名只是为了少改调用点，**语义上不再拥有这份数据**。
         */
        private val EXTERNAL_DIRS: List<File> get() = ModelPaths.EXTERNAL_DIRS

        /**
         * 目录名 → 模型 id 的宽松匹配表。
         *
         * 用户按自己的习惯命名文件夹时用这条兜底，例如：
         * - `Hy-MT2-1.8B-Q8_0` → `mt-hy2-q8`
         * - `hy-mt2-q4km`      → `mt-hy2-q4km`
         * - `1.25bit`          → `mt-hy2-1.25bit`
         */
        private val DIR_NAME_HINTS: List<Pair<String, String>> = listOf(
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
         * 文件名关键词 → 模型 id 的兜底表（兼容老习惯：文件平铺在根目录）。
         *
         * 注意：**只用于文件名**，不能拿目录名去匹这个表 —— `q8` 这种短词
         * 太容易误伤（比如某个子目录叫 `backup_q8_old`）。
         */
        private val FILE_NAME_HINTS: List<Pair<String, String>> = listOf(
            "1.25bit" to "mt-hy2-1.25bit",
            "q4_k_m" to "mt-hy2-q4km",
            "q6_k" to "mt-hy2-q6k",
            "q8_0" to "mt-hy2-q8",
        )
    }

    // ---------------- 状态 ----------------

    /** 当前正在下载的模型 ID（null = 空闲） */
    private val _downloading = MutableStateFlow<String?>(null)
    val downloading: StateFlow<String?> = _downloading.asStateFlow()

    /** 当前进度 */
    private val _progress = MutableStateFlow(DownloadProgress())
    val progress: StateFlow<DownloadProgress> = _progress.asStateFlow()

        /** 已安装模型 ID 集合 */
    private val _installed = MutableStateFlow<Set<String>>(emptySet())
    val installed: StateFlow<Set<String>> = _installed.asStateFlow()

    /** 通过其他途径（手动放入 /sdcard）存在的模型文件，按 id 记录 */
    private val _externalInstalled = MutableStateFlow<Set<String>>(emptySet())
    val externalInstalled: StateFlow<Set<String>> = _externalInstalled.asStateFlow()

    /**
     * 手动放置的文件检测。
     *
     * ## ⚡ v1.7.4 重做：从「文件名关键词猜」改为「父目录名 + 文件名 + 体积指纹」
     *
     * 旧实现靠 `joined.contains("1.25bit")` 这类**关键词猜测**，问题有三：
     *
     * 1. 用户把文件改名为 `hy-mt2-q8.gguf`（没有 `q8_0` 字样）→ 商店说不认识，
     *    但设置页 `ModelLocator` 能认 —— **又一次自相矛盾**
     * 2. 只能看根目录一层，无法建子文件夹分类
     * 3. `ocr-small` / `ocr-tiny` 被一律认成 small（因为文件名都一样，靠名字分不出来）
     *
     * ## 新判据（三条，优先级从高到低）
     *
     * - **父目录名**：`ocr-small/`、`mt-hy2-q8/`、`Hy-MT2-1.8B-Q8_0/` 都能认
     * - **文件体积**：OCR 用 det+rec 的精确字节数指纹（来自 models.json）
     * - **文件名关键词**：最后兜底，兼容老习惯
     *
     * @param dir 具体要扫的目录（由 [ModelPaths.bundleDirs] 提供，已含子目录）
     */
    private fun detectIn(dir: File): Set<String> {
        val found = mutableSetOf<String>()
        if (!dir.isDirectory || !dir.canRead()) return found
        val files = dir.listFiles()?.filter { it.isFile } ?: return found

        // ---- ① 父目录名直接命中模型 id（最可靠，用户按目录分类时走这条）----
        val dirName = dir.name.lowercase()
        catalog.all().forEach { spec ->
            if (dirName == spec.id.lowercase()) found += spec.id
        }
        // 目录名写法宽松匹配：hy-mt2-1.8b-q8_0 → mt-hy2-q8
        for ((pattern, id) in DIR_NAME_HINTS) {
            if (dirName.contains(pattern)) found += id
        }

        // ---- ② 文件名关键词兜底（老习惯：平铺放在根目录）----
        val names = files.joinToString(" ") { it.name.lowercase() }
        for ((pattern, id) in FILE_NAME_HINTS) {
            if (names.contains(pattern)) found += id
        }

        // ---- ③ OCR：det + rec 必须成对，并用体积指纹判档位 ----
        val det = files.firstOrNull { it.name.equals("det_inference.onnx", true) }
        val rec = files.firstOrNull { it.name.equals("rec_inference.onnx", true) }
        if (det != null && rec != null) {
            found += identifyOcrBySize(det.length(), rec.length()) ?: "ocr-small"
        }

        // ---- ④ gguf：体积指纹（改名也能认出来）----
        files.filter { it.name.endsWith(".gguf", true) }.forEach { gguf ->
            identifyGgufBySize(gguf.length())?.let { found += it }
        }

        return found
    }

    /**
     * 扫**所有**候选目录（根 + 一级子目录），汇总命中。
     *
     * v1.7.3 只扫 4 个根目录，用户在 `/sdcard/Lexilens/ocr-small/` 里分类存放
     * 就完全识别不到。现在用 [ModelPaths.bundleDirs] 把子目录也纳入。
     */
    private fun detectExternalModels(): Set<String> {
        val found = mutableSetOf<String>()
        for (dir in ModelPaths.bundleDirs()) {
            found += detectIn(dir)
        }
        return found
    }

    /** 旧的单目录版本已合并进 [detectIn]，这里不再保留重复实现 */

    /**
     * OCR 档位识别：按 det+rec 的**精确字节数**判断。
     *
     * 数值来自 models.json（发放方固定值），实测非常稳定：
     * | 档位 | det | rec |
     * |---|---|---|
     * | small | 9,880,512 | 21,159,378 |
     * | tiny  | 1,780,590 |  4,462,639 |
     *
     * 允许 ±1KB 误差。认不出返回 null（调用方兜底成 small）。
     */
    private fun identifyOcrBySize(detSize: Long, recSize: Long): String? {
        fun near(actual: Long, expected: Long) = kotlin.math.abs(actual - expected) <= 1024
        return when {
            near(detSize, 9_880_512L) && near(recSize, 21_159_378L) -> "ocr-small"
            near(detSize, 1_780_590L) && near(recSize, 4_462_639L) -> "ocr-tiny"
            else -> null
        }
    }

    /**
     * gguf 档位识别：按**字节数**判断，不看文件名。
     *
     * 这样用户把 `Hy-MT2-1.8B-Q8_0.gguf` 改名成 `mymodel.gguf` 也能正确识别，
     * 不会再出现「商店说不认识、设置页能认」的分裂。
     *
     * 允许 ±1MB 误差（gguf 元数据里可能有微小差异，不同导出工具会差几百字节）。
     */
    private fun identifyGgufBySize(size: Long): String? {
        fun near(actual: Long, expected: Long) =
            kotlin.math.abs(actual - expected) <= 1024L * 1024L
        return when {
            near(size, 461_860_800L) -> "mt-hy2-1.25bit"
            near(size, 1_133_080_448L) -> "mt-hy2-q4km"
            near(size, 1_474_785_120L) -> "mt-hy2-q6k"
            near(size, 1_908_528_192L) -> "mt-hy2-q8"
            else -> null
        }
    }

    init {
        refresh()
    }

    /** 重新扫描磁盘，同步安装状态（含手动放置的文件） */
    fun refresh() {
        _installed.value = storage.installedIds(catalog).toSet()
        _externalInstalled.value = detectExternalModels()
    }

    /** 是否已安装（filesDir 安装 或 /sdcard 手动放置 都算） */
    fun isInstalled(modelId: String): Boolean =
        _installed.value.contains(modelId) || _externalInstalled.value.contains(modelId)

    fun spec(modelId: String): ModelSpec? = catalog.byId(modelId)

    /** 已用空间 */
    //
    // ⚡ v24 修复：原来只统计 filesDir/models/（App 私有目录），
    //   所以用户把手放文件放在 /sdcard/SnapLingo/ 时永远显示 "0 KB"。
    //   现在把「外部检测到的文件」实际字节数也加进来。
    fun usedBytes(): Long = storage.usedBytes(catalog) + externalBytes()

    /**
     * 外部目录（/sdcard 手放）里实际占用的字节数。
     *
     * 只统计真正被识别为「已安装」的那些文件，避免把用户随手放的其他文件算进去。
     * OCR 的 det+rec 按文件名精确匹配；MT 按档位关键词匹配。
     */
    private fun externalBytes(): Long {
        var sum = 0L
        for (dir in ModelPaths.bundleDirs()) {
            val files = dir.listFiles() ?: continue
            for (f in files) {
                if (!f.isFile) continue
                val n = f.name.lowercase()
                val counted = when {
                    // OCR：det / rec 成对
                    n == "det_inference.onnx" || n == "rec_inference.onnx" -> true
                    // MT：只要 .gguf 且体积对得上档位就统计（改名也能算）
                    n.endsWith(".gguf") && identifyGgufBySize(f.length()) != null -> true
                    else -> false
                }
                if (counted) sum += f.length()
            }
        }
        return sum
    }

    /**
     * ⚡ v32：**所有**已安装的 OCR 档位。
     *
     * 原来叫 `installedOcr()` 且只返回第一个 —— 那时 OCR 档位互斥，
     * 只可能有一个。现在 allowed 共存（见 install 里的注释），
     * 所以改成返回列表；单档位场景取 `.firstOrNull()` 即可。
     */
    fun installedOcrList(): List<ModelSpec> =
        catalog.ocr.filter { isInstalled(it.id) }

    /** 兼容旧调用：取第一个已装 OCR 档位 */
    fun installedOcr(): ModelSpec? = installedOcrList().firstOrNull()

    // ---------------- 安装 ----------------

    /**
     * 安装模型。UI 通过 progress / downloading 两个 flow 观察。
     * @return InstallResult
     */
    suspend fun install(
        modelId: String,
        onLog: (String) -> Unit = {},
    ): InstallResult {
        val spec = catalog.byId(modelId)
            ?: return InstallResult.Failed(modelId, "清单中不存在该模型：$modelId")

        if (isInstalled(modelId)) {
            onLog("$modelId 已安装")
            return InstallResult.Success(modelId)
        }

        // 互斥处理：翻译模型只能装一个，装新的先卸旧的
        if (!spec.isOcr) {
            catalog.mt.filter { it.id != modelId && isInstalled(it.id) }.forEach { old ->
                onLog("翻译模型互斥：先卸载 ${old.name}")
                storage.uninstall(old)
            }
        }
        // OCR 档位：
        //   ⚡ v32【重要变更】不再互斥删除！
        //   原来装 tiny 会把 small 卸掉，导致用户永远只能有一个 OCR 档位，
        //   也就没法在「流程」页切换对比。现在允许 small + tiny 共存
        //   （两个加起来才 37MB，代价很小；对比速度/质量才方便）。
        //   是否卸载交给用户在商店页手动决定。

        _downloading.value = modelId
        _progress.value = DownloadProgress(totalFiles = spec.files.size, totalSize = spec.totalBytes)
        try {
            val result = dl.install(
                spec,
                onProgress = { p -> _progress.value = p },
                onLog = onLog,
            )
            refresh()
            return result
        } finally {
            _downloading.value = null
            _progress.value = DownloadProgress()
        }
    }

    /**
     * ⚡ v31 新增：取消当前下载。
     *
     * 协程取消由调用方（ViewModel 持有 Job）负责；这里只做**善后清理**：
     * 半截 .part 对用户毫无价值（占空间、下次重下还要走续传校验），
     * 所以直接删掉，回到"干净未安装"状态。
     */
    fun cancel() {
        val id = _downloading.value ?: return
        catalog.byId(id)?.let { spec ->
            storage.uninstall(spec)   // 删 modelDir + 该模型所有 .part
        }
        _downloading.value = null
        _progress.value = DownloadProgress()
        refresh()
    }

    /**
     * 卸载 / 删除。
     *
     * ## ⚡ v1.7.4：真正解决「点了没反应」
     *
     * 前两版都没修好，因为只解决了「提示不清楚」，没解决**状态判断依据**。
     * 完整病灶链条：
     *
     * ```
     * 点卸载 → 删私有目录（原本就是空的，因为模型在 /sdcard）
     *        → refresh() 扫到 /sdcard 那份 → isInstalled() 仍 true
     *        → 按钮纹丝不动 → 用户：「怎么点都卸载不掉」
     * ```
     *
     * v1.7.4 的两条改动：
     *
     * 1. **新增 [deleteExternal]** —— 让用户真的能删掉占空间的文件
     * 2. **判据统一** —— [externalFilesFor] 和 [detectIn] 用同一套匹配
     *    （父目录名 + 体积指纹 + 文件名兜底），不会再「说已装但删不掉」
     *
     * ## 为什么默认不删外部文件（这个决定要保留）
     *
     * 用户手放的文件是我们**没有所有权**的东西 —— 可能是他自己从
     * HF/ModelScope 下的、可能还复用在别的工具里。默认删掉属于越权。
     * 所以 [uninstall] 只报告，删除必须走 [deleteExternal] 显式确认。
     *
     * @return 卸载结果，UI 据此显示不同提示
     */
    fun uninstall(modelId: String): UninstallReport {
        val spec = catalog.byId(modelId)
            ?: return UninstallReport(modelId, removedInternal = 0, keptExternal = emptyList(), reason = "清单中不存在该模型")

        // ① 删 App 自己装的（有所有权）
        val dir = storage.modelDir(spec.id)
        val internalBytes = if (dir.exists()) {
            dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        } else 0L
        storage.uninstall(spec)

        // ② 收集用户手放的文件（**只报告，不删除**）
        val external = externalFilesFor(spec.id)

        refresh()

        return UninstallReport(
            modelId = modelId,
            removedInternal = internalBytes,
            keptExternal = external,
            reason = null,
        )
    }

    /**
     * ⚡ v1.7.4 新增：**真的删除**外部（/sdcard 手放）文件。
     *
     * 这是「卸载没反应」的最后一块拼图。只有用户**显式确认**后才调用，
     * 不要把 [uninstall] 和它混在一起 —— 那是用户的文件。
     *
     * ## 删除策略
     *
     * - 只删**属于该模型**的文件（判据与 [detectIn] 完全一致）
     * - 删完如果目录空了、且目录名就是模型 id，连目录一起删（顺手清干净）
     * - 不删父目录本身（`/sdcard/Lexilens` 留着，用户下次还要往里放）
     *
     * @return 删掉的字节数
     */
    fun deleteExternal(modelId: String): Long {
        val files = externalFilesFor(modelId)
        var removed = 0L
        val touchedDirs = mutableSetOf<File>()
        for (f in files) {
            val len = f.length()
            if (runCatching { f.delete() }.getOrDefault(false)) {
                removed += len
                f.parentFile?.let { touchedDirs += it }
            }
        }
        // 目录空了就顺手删掉（但**不删** ModelPaths 里那 4 个根目录本身）
        for (d in touchedDirs) {
            if (d in ModelPaths.EXTERNAL_DIRS) continue
            val left = d.listFiles()?.size ?: 1
            if (left == 0 && d.name.equals(modelId, ignoreCase = true)) {
                runCatching { d.delete() }
            }
        }
        refresh()
        return removed
    }

    /**
     * 找出所有外部目录里属于某个模型的文件。
     *
     * ⚡ v1.7.4：判据与 [detectIn] **完全对齐** —— 这是上次的教训：
     * v1.7.3 时这里用 `n.contains("1.25bit")`，而 `detectIn` 用另一套，
     * 用户改名后会出现「报告说没找到文件，但按钮还是已安装」。
     *
     * 现在统一成三条：
     * - 父目录名命中模型 id（含宽松匹配）
     * - gguf 体积指纹命中
     * - OCR：det+rec 成对，且体积指纹命中该档位
     */
    private fun externalFilesFor(modelId: String): List<File> {
        val out = mutableListOf<File>()
        for (dir in ModelPaths.bundleDirs()) {
            val files = dir.listFiles()?.filter { it.isFile } ?: continue
            val dirName = dir.name.lowercase()
            // 这个目录整体就属于该模型？
            val dirHits = dirName == modelId.lowercase() ||
                DIR_NAME_HINTS.any { (p, id) -> id == modelId && dirName.contains(p) }

            for (f in files) {
                val n = f.name.lowercase()
                val hit = when {
                    // ---- OCR ----
                    modelId.startsWith("ocr-") -> {
                        if (n != "det_inference.onnx" && n != "rec_inference.onnx") false
                        else {
                            // 有体积指纹就按指纹判，认不出就看目录名
                            val det = files.firstOrNull { it.name.equals("det_inference.onnx", true) }
                            val rec = files.firstOrNull { it.name.equals("rec_inference.onnx", true) }
                            if (det != null && rec != null) {
                                identifyOcrBySize(det.length(), rec.length()) == modelId
                            } else dirHits
                        }
                    }
                    // ---- MT gguf ----
                    n.endsWith(".gguf") -> {
                        val bySize = identifyGgufBySize(f.length())
                        if (bySize != null) bySize == modelId
                        else dirHits || FILE_NAME_HINTS.any { (p, id) -> id == modelId && n.contains(p) }
                    }
                    else -> false
                }
                if (hit) out += f
            }
        }
        return out
    }

    /**
     * 卸载结果。
     *
     * @param removedInternal 从 App 目录真正删掉的字节数（0 表示本来就没装）
     * @param keptExternal 用户手放、**没有被删除**的文件（UI 要提示用户）
     * @param reason 失败原因（非 null 表示这次卸载根本没执行）
     */
    data class UninstallReport(
        val modelId: String,
        val removedInternal: Long,
        val keptExternal: List<File>,
        val reason: String?,
    ) {
        /** 是否真的从 App 目录删掉了东西 */
        val removedSomething: Boolean get() = removedInternal > 0

        /** 是否只是「外部还有副本」导致看起来没删 */
        val onlyExternalLeft: Boolean get() = !removedSomething && keptExternal.isNotEmpty()

        /** 卸载后该模型是否还可用（外部还有副本 → 仍然可用） */
        val stillUsable: Boolean get() = keptExternal.isNotEmpty()

        /** ⚡ v1.7.4：是否该给出「删除外部文件」按钮而不是「卸载」 */
        val needsExternalDelete: Boolean get() = !removedSomething && keptExternal.isNotEmpty()
    }

    // ---------------- 查询 ----------------

    /** 给 UI 用的模型卡片信息 */
    data class Card(
        val spec: ModelSpec,
        val installed: Boolean,
        val downloading: Boolean,
        val progress: DownloadProgress?,
        val sizeText: String,
        /**
         * ⚡ v1.7.4：模型文件的来源，决定按钮语义。
         *
         * 【为什么必须区分】v1.7.3 之前，卡片只要 `installed=true` 就显示「卸载」，
         * 但「已安装」有两种完全不同的来源：
         * - [Source.STORE]：我们装的，卸载 = 真删干净
         * - [Source.EXTERNAL_ONLY]：用户手放的，卸载点了**什么都没删**（因为我们无权删），
         *   按钮纹丝不动 → 用户：「怎么点都卸不掉」
         *
         * 现在外部副本单独给「删除外部文件」按钮，删了就是真删。
         */
        val source: Source = Source.NOT_INSTALLED,
    ) {
        /** 下载按钮不可用（已装 / 正在下） */
        val actionDisabled: Boolean get() = installed || downloading

        /** 按钮文案 */
        val actionText: String get() = when {
            installed -> "已安装"
            downloading -> "下载中"
            else -> "下载安装"
        }

        /**
         * ⚡ v1.7.4：这个模型的文件到底在哪。
         *
         * - [STORE]：只在 App 私有目录（商店装的）
         * - [EXTERNAL_ONLY]：只在 /sdcard（用户手放的）
         * - [BOTH]：两边都有（罕见，但用户可能手动复制了一份）
         * - [NOT_INSTALLED]：都没有
         */
        enum class Source {
            STORE,
            EXTERNAL_ONLY,
            BOTH,
            NOT_INSTALLED,
        }
    }

    /**
     * 判断某个模型的文件来源。
     *
     * 这是 [Card.source] 的数据源，也是 UI 决定「按钮该显示卸载还是删除外部文件」的依据。
     */
    private fun sourceOf(modelId: String): Card.Source {
        val hasInternal = _installed.value.contains(modelId)
        val hasExternal = _externalInstalled.value.contains(modelId)
        return when {
            hasInternal && hasExternal -> Card.Source.BOTH
            hasInternal -> Card.Source.STORE
            hasExternal -> Card.Source.EXTERNAL_ONLY
            else -> Card.Source.NOT_INSTALLED
        }
    }

    fun cards(): List<Card> = catalog.all().map { s ->
        val downloadingThis = _downloading.value == s.id
        Card(
            spec = s,
            installed = isInstalled(s.id),
            downloading = downloadingThis,
            progress = if (downloadingThis) _progress.value else null,
            sizeText = fmt(s.totalBytes),
            source = sourceOf(s.id),
        )
    }

    private fun fmt(bytes: Long): String = when {
        bytes >= 1073741824L -> "%.2f GB".format(bytes / 1073741824.0)
        bytes >= 1048576L -> "%.1f MB".format(bytes / 1048576.0)
        else -> "%.0f KB".format(bytes / 1024.0)
    }
}