package io.github.programfish.lexilens

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.programfish.lexilens.core.layout.LangDetector
import io.github.programfish.lexilens.core.layout.LayoutRestorer
import io.github.programfish.lexilens.core.layout.MixedScriptProtector
import io.github.programfish.lexilens.core.layout.TextChunker
import io.github.programfish.lexilens.core.model.Lang
import io.github.programfish.lexilens.core.model.LangPair
import io.github.programfish.lexilens.core.ocr.PaddleOcrEngine
import io.github.programfish.lexilens.core.mt.LlamaTranslator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.core.content.edit

/**
 * 验证 APK 的状态与流程编排
 */
class DebugViewModel(app: Application) : AndroidViewModel(app) {

    data class LogLine(val time: String, val text: String)

    data class UiState(
        val modelsFound: ModelLocator.Found? = null,
        val ocrLoaded: Boolean = false,
        val mtLoaded: Boolean = false,
        /**
         * ⚡ v1.1：加载失败标记（用于首页徽章显示红色）。
         *
         * 【为什么不能只看 error 字段】`error` 是所有错误的公共通道
         * （翻译失败、图片读取失败都会写进去），无法区分"是引擎加载失败"。
         * 而且 `error` 会在下次成功时被清空，失败状态也就丢了。
         *
         * 【为什么要区分 FAILED 和 UNLOADED】只靠 `ocrLoaded: false` 的话，
         * 「还没点加载」和「点了但炸了」长得一模一样，用户不知道该怎么办。
         */
        val ocrLoadFailed: Boolean = false,
        val mtLoadFailed: Boolean = false,
        val loading: Boolean = false,
        val importing: Boolean = false,
        val hasStoragePermission: Boolean = false,
        val busy: Boolean = false,
        /**
         * ⚡ v1.0.2：**翻译**是否正在跑。
         *
         * 【为什么不能复用 [busy]】原来 `busy` 是"全局忙"，OCR 和翻译共用一个标志。
         * 结果：只点「识别文字」时，翻译按钮上的转圈也开始转 ——
         * 用户以为翻译在跑（其实根本没开始），观感像卡死。
         *
         * 现在：
         *   - `busy`       → 页面整体是否在忙（用于统一禁用按钮）
         *   - `translating`→ 只有翻译任务会让翻译按钮显示"翻译中…"
         */
        val translating: Boolean = false,
        val imageBitmap: Bitmap? = null,
        val imageInfo: String = "",
        // ---------------- ⚡ v38：裁切 ----------------
        /** 是否有已落盘的原图（= 可裁切） */
        val hasSource: Boolean = false,
        /** 原图像素尺寸 */
        val sourceWidth: Int = 0,
        val sourceHeight: Int = 0,
        /** 裁切框（**归一化** 0~1，相对原图）。null = 未裁切，用整图 */
        val cropRect: RectF? = null,
        /** 是否正在裁切界面 */
        val cropping: Boolean = false,
        // OCR
        val ocrLines: List<String> = emptyList(),
        val ocrRawText: String = "",
        val ocrTiming: String = "",
        // 排版还原
        val restoredText: String = "",
        // 翻译
        val translation: String = "",
        val mtTiming: String = "",
        val langPair: LangPair = LangPair.EN_TO_ZH,
        /** 手动输入文本：直连翻译测试用，与 OCR 结果互不干扰 */
        val manualText: String = "",
        val logs: List<LogLine> = emptyList(),
        val error: String? = null,
        /**
         * ⚡ v1.0.2：一次性提示消息（Snackbar 用）。
         *
         * 【为什么要单独一个字段】原来 releaseOcr/releaseMt 只往 `logs` 里写一行，
         * 而日志面板藏在「设置 → 调试日志」且默认折叠 —— 用户点完释放按钮，
         * **屏幕上什么都没变**，不知道成功还是失败。
         *
         * 用 `id` 而不是靠文本比较：同一条消息连续触发两次（比如连点两下
         * "释放 OCR"）时，文本相同，`LaunchedEffect(text)` 不会重新触发 →
         * 第二次点就没有提示。带上自增 id 才能保证每次都弹。
         */
        val toast: ToastMessage? = null,
    ) {
        /** 一次性提示。消费后置 null。 */
        data class ToastMessage(val id: Long, val text: String)
        val canOcr: Boolean get() = ocrLoaded && hasSource && !busy
        val canTranslate: Boolean get() = mtLoaded && (manualText.isNotBlank() || restoredText.isNotBlank()) && !busy

        /**
         * 可选的翻译模型。
         *
         * ⚡ v1.7.1：从 `List<String>`（只有文件名）改成带**唯一标识**的结构。
         *
         * 【为什么必须改】商店安装的模型在磁盘上全叫 `model.gguf`，
         * 只传名字的话四个量化版本在 UI 上完全无法区分，
         * 选中匹配也会永远命中第一个。
         *
         * 现在 `label` 用于显示（"Hy-MT2-1.8B 1.25bit"），
         * `path` 用于标识（唯一），两者彻底分离。
         */
        data class GgufOption(val label: String, val path: String)

        /** 可选的翻译模型列表 */
        val ggufOptions: List<GgufOption>
            get() = modelsFound?.allGguf?.map {
                GgufOption(
                    label = ModelLocator.ggufDisplayName(it),
                    path = it.absolutePath,
                )
            } ?: emptyList()

        /**
         * 当前选中的模型展示名。
         *
         * ⚡ v1.7.1：原来直接 `gguf.name` → 商店安装的全叫 `model.gguf`，
         * 用户看不出自己选的是哪个量化版本。现在走 [ModelLocator.ggufDisplayName]。
         */
        val selectedGgufName: String
            get() = modelsFound?.gguf?.let { ModelLocator.ggufDisplayName(it) } ?: "—"

        /** 当前选中模型的路径（UI 用它判断哪个 chip 是选中的） */
        val selectedGgufPath: String?
            get() = modelsFound?.gguf?.absolutePath

        /** 有多个模型可选（UI 显示选择器） */
        val hasMultipleGguf: Boolean get() = ggufOptions.size > 1

        // ---------------- ⚡ v32：OCR 档位选择 ----------------

        /** 可选的 OCR 档位（显示名，含体积 + 来源） */
        val ocrOptions: List<String>
            get() = modelsFound?.allOcr?.map { it.displayNameWithSource } ?: emptyList()

        /** 当前选中的 OCR 档位显示名 */
        val selectedOcrName: String
            get() = modelsFound?.ocr?.displayNameWithSource ?: "—"

        /** 有多个 OCR 档位可选（UI 显示选择器） */
        val hasMultipleOcr: Boolean get() = ocrOptions.size > 1
    }

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    /** 保存用户选择的模型（简单的 SharedPreferences，不需要 DataStore 的复杂度） */
    private val prefs = app.getSharedPreferences("lexilens", android.content.Context.MODE_PRIVATE)

    companion object {
        private const val KEY_SELECTED_GGUF = "selected_gguf_path"

        /** ⚡ v32：用户上次选择的 OCR 档位 id（ocr-small / ocr-tiny / external:...） */
        private const val KEY_SELECTED_OCR = "selected_ocr_id"

        // ---------------- ⚡ v1.0：外观设置 ----------------
        /** 主题模式：system / light / dark */
        private const val KEY_THEME_MODE = "theme_mode"

        /** 是否启用动态取色（Material You） */
        private const val KEY_DYNAMIC_COLOR = "dynamic_color"
    }

    private var ocrEngine: PaddleOcrEngine? = null
    private var mtEngine: LlamaTranslator? = null

    /**
     * 原图（供 OCR 使用）。
     *
     * ⚡ v27：不再放进 UiState —— UI 只需要缩略图。
     *   一张 4000x3000 的 Bitmap 是 **48MB**，常驻 UiState 就是白白占着。
     *   OCR 跑完立刻置 null，让它成为垃圾。
     */
    private var fullBitmap: Bitmap? = null

    init {
        // ⚡ v33：注入 filesDir，让 ModelLocator.scan() 无论谁调都能扫到商店安装的 OCR 档位
        ModelLocator.setup(getApplication<Application>().filesDir)
        // ⚡ v1.7.4：确保 /sdcard/Lexilens 目录**真的存在**。
        //
        // 【bug】`ensureModelDir()` 从 v1.5.2 就写好了，但**从来没人调用过** ——
        //   设置页提示「把模型放到 /sdcard/Lexilens/」，而那个目录压根没被创建，
        //   用户去文件管理器找不到。注释里写「已在启动时创建」，实际没有。
        ModelLocator.ensureModelDir()
        refreshModels()
    }

    // ---------------- 日志 ----------------

    /**
     * ⚡ v1.3.0：把毫秒格式化成秒字符串。
     *
     * 用户反馈「毫秒看得实在太难受了」——`2871ms` 要心算才知道是 2.9 秒，
     * `2.87s` 一眼就懂。所有日志里的耗时统一走这个函数，保证口径一致：
     *
     * - `< 0.005s` → `"0.00s"`（不显示 `-0.00` 之类的怪值）
     * - 其他       → 保留 2 位小数
     *
     * 为什么用 Double 接收而不是 Long：调用点有的给 Long 毫秒、有的给 Double 秒，
     * 统一在这里除以 1000.0，避免每个调用点各写一遍 `x / 1000.0`。
     */
    private fun sec(ms: Long): String = "%.2f".format(ms.coerceAtLeast(0) / 1000.0) + "s"

    /** 已经是秒的 Double，直接格式化 */
    private fun secOf(seconds: Double): String =
        "%.2f".format(seconds.coerceAtLeast(0.0)) + "s"

    private fun log(msg: String) {
        val t = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
            .format(java.util.Date())
        _state.update { it.copy(logs = (it.logs + LogLine(t, msg)).takeLast(200)) }
    }

    /**
     * ⚡ v1.7.1：供外部（如 MainActivity 播报商店卸载结果）弹提示。
     *
     * 把内部 `toast()` 包一层公开方法，而不是把 `toast()` 本身改成 public ——
     * 这样 ViewModel 内部仍可自由使用私有实现，对外只暴露这一个明确入口。
     */
    fun toastPublic(msg: String) = toast(msg)

    /**
     * ⚡ v1.0.2：弹一次 Snackbar。
     *
     * 自增 id 保证**同一条消息连续触发两次也能各自弹出**（见 [UiState.toast] 的说明）。
     */
    private fun toast(msg: String) {
        _state.update { it.copy(toast = UiState.ToastMessage(nextToastId++, msg)) }
    }

    private var nextToastId = 1L

    /** UI 消费完提示后调用，避免重复弹出 */
    fun consumeToast(id: Long) {
        _state.update { if (it.toast?.id == id) it.copy(toast = null) else it }
    }

    /**
     * ⚡ v37：对外暴露的日志入口。
     *
     * UI 层有时会捕获到 VM 内部看不到的错误（比如相机 Intent 启动失败，
     * 那是 Activity 层面的事），需要一个能写进同一个日志面板的口子。
     */
    fun logPublic(msg: String) = log(msg)

    // ---------------- ⚡ v1.0：外观设置 ----------------

    /**
     * 当前主题模式。
     *
     * 默认 **DARK**：拍照识别常发生在弱光/夜间，深色界面不刺眼；
     * 而且首版就是从深色 UI 走过来的，用户已有预期。
     * 用户可在设置里改成「跟随系统」或「浅色」。
     */
    fun themeMode(): String = prefs.getString(KEY_THEME_MODE, "dark") ?: "dark"

    fun setThemeMode(mode: String) {
        prefs.edit { putString(KEY_THEME_MODE, mode) }
        // 主题是 Compose 层的事，这里只需把"设置变了"这个事实通知出去。
        // 用 StateFlow 触发重组，避免 MainActivity 去读 prefs。
        _appearance.update { it.copy(themeMode = mode) }
        log("主题模式：$mode")
    }

    /** 动态取色默认**关闭**（原因见 ui/theme/Theme.kt 的注释） */
    fun dynamicColor(): Boolean = prefs.getBoolean(KEY_DYNAMIC_COLOR, false)

    fun setDynamicColor(on: Boolean) {
        prefs.edit { putBoolean(KEY_DYNAMIC_COLOR, on) }
        _appearance.update { it.copy(dynamicColor = on) }
        log("动态取色：${if (on) "开启" else "关闭"}")
    }

    /**
     * 外观状态单独一个 StateFlow。
     *
     * 为什么不塞进 UiState：主题变化会触发**整个树重组**，
     * 而 UiState 每次日志、每次进度都会变 —— 放一起会导致
     * "日志一变，主题也跟着重算"，白白浪费。
     */
    private val _appearance = MutableStateFlow(
        Appearance(
            themeMode = prefs.getString(KEY_THEME_MODE, "dark") ?: "dark",
            dynamicColor = prefs.getBoolean(KEY_DYNAMIC_COLOR, false),
        )
    )
    val appearance: StateFlow<Appearance> = _appearance.asStateFlow()

    data class Appearance(val themeMode: String, val dynamicColor: Boolean)

    /** 清空日志（设置页的「清空」按钮） */
    fun clearLogs() {
        _state.update { it.copy(logs = emptyList()) }
    }

    // ---------------- 模型扫描 ----------------

    fun refreshModels() {
        // ⚡ v1.5.2：先确保模型目录存在，再做扫描。
        //
        // 顺序很重要：必须先建目录再 scan —— 否则 scan 里 candidates() 全部
        // `exists()` 失败，日志会显示"没有找到任何模型目录"，而用户去文件管理器
        // 也确实找不到该目录（因为从来没人创建过）。
        //
        // 没有「所有文件访问」权限时 ensureModelDir 会静默失败，
        // 此时 scan 仍按老逻辑走（只扫得到 App 私有目录里的模型）。
        val dirReady = ModelLocator.ensureModelDir()
        if (dirReady && !prefs.getBoolean("pref_dir_created_logged", false)) {
            prefs.edit { putBoolean("pref_dir_created_logged", true) }
            log("已创建模型目录：${ModelLocator.searchDirs().first()}")
        }
        // 读取用户上次选择的模型路径（若存在且仍可用则沿用）
        val preferred = prefs.getString(KEY_SELECTED_GGUF, null)
        val preferredOcr = prefs.getString(KEY_SELECTED_OCR, null)
        val filesDir = getApplication<Application>().filesDir
        val found = ModelLocator.scan(preferred, preferredOcr, filesDir)
        val hasPerm = ModelLocator.hasAllFilesAccess()
        _state.update { it.copy(modelsFound = found, hasStoragePermission = hasPerm) }

        log("── 模型诊断 ──")
        ModelLocator.diagnose().lines().forEach { log("  $it") }
        if (found.allGguf.size > 1) {
            log("发现 ${found.allGguf.size} 个翻译模型可选：")
            // ⚡ v1.7.1：日志也用展示名，否则四条全是 "model.gguf"，看了等于没看
            found.allGguf.forEach {
                log("  · ${ModelLocator.ggufDisplayName(it)}（${it.length() / 1048576} MB）")
            }
            log("当前选中：" + (found.gguf?.let { ModelLocator.ggufDisplayName(it) } ?: "无"))
        }
        // ⚡ v32：OCR 档位诊断
        if (found.allOcr.size > 1) {
            log("发现 ${found.allOcr.size} 个 OCR 档位可选：")
            found.allOcr.forEach { log("  · ${it.displayName}  →  ${it.dir.absolutePath}") }
            log("当前选中：${found.ocr?.displayName ?: "无"}")
        }
        log("就绪：OCR=${found.ocrReady} MT=${found.mtReady}")

        if (!hasPerm) {
            _state.update { it.copy(error = "缺少「所有文件访问」权限，点上方按钮授权") }
        } else if (!found.allReady) {
            _state.update { it.copy(error = "模型未找到，请确认已下载模型或在 /sdcard/Lexilens/ 放置") }
        } else {
            _state.update { it.copy(error = null) }
        }
    }

    /**
     * ⚡ v32 新增：切换当前使用的 OCR 档位。
     *
     * ⚠️ 与 selectGguf 同理 —— 必须先卸载已加载的 OCR 引擎，
     *    否则两套 ONNX Session 同时驻留（tiny 6MB + small 31MB，加上中间张量会很可观）。
     */
    fun selectOcr(displayName: String) = viewModelScope.launch {
        val all = _state.value.modelsFound?.allOcr ?: return@launch
        // ⚡ v33：UI 传的是带来源的名称（"PP-OCRv6 small (29.6 MB) · 手动"），
        //   所以匹配也要用 displayNameWithSource，否则匹配不上。
        val target = all.firstOrNull { it.displayNameWithSource == displayName } ?: run {
            log("找不到 OCR 档位：$displayName")
            return@launch
        }

        // 换档前先释放旧引擎
        if (_state.value.ocrLoaded) {
            log("切换 OCR 档位：先卸载当前引擎…")
            withContext(Dispatchers.IO) { ocrEngine?.release() }
            ocrEngine = null
            _state.update { it.copy(ocrLoaded = false) }
            System.gc()
        }

        prefs.edit { putString(KEY_SELECTED_OCR, target.id) }
        // 重新指向新档位（同时更新兼容字段 det/rec）
        //
        // ⚡ v1.7.0【崩溃修复】原来是 `_state.value.modelsFound!!.copy(...)`。
        //
        // `modelsFound` 的类型是 `ModelLocator.Found?`（可空）。虽然正常流程下
        // `init { refreshModels() }` 会先赋值，但有两种情况它会是 null：
        //   ① `refreshModels()` 里 `ModelLocator.scan()` 抛异常被吞掉
        //   ② 进程被系统回收后恢复，UiState 重建但 init 还没跑完
        // 此时用户点「切换 OCR 档位」→ `!!` 抛 KotlinNullPointerException → **崩溃**。
        //
        // 现在改成 null 时重新 scan 一次兜底，彻底消除这个崩溃点。
        val found = (_state.value.modelsFound ?: ModelLocator.scan(
            prefs.getString(KEY_SELECTED_GGUF, null),
            prefs.getString(KEY_SELECTED_OCR, null),
            getApplication<Application>().filesDir,
        )).copy(
            ocr = target,
            det = target.det,
            rec = target.rec,
        )
        _state.update { it.copy(modelsFound = found, ocrLines = emptyList(), ocrRawText = "", restoredText = "", ocrTiming = "") }

        log("已选择 OCR 档位：${target.displayName}")
        log("  目录：${target.dir.absolutePath}")
        log("请点「加载 OCR」重新加载")
    }

    /**
     * 切换当前使用的翻译模型。
     *
     * ⚠️ 必须先卸载已加载的模型引擎，否则会同时驻留两份模型（内存爆掉）。
     *
     * ⚡ v1.7.1【关键改动】参数从「文件名」改成「文件绝对路径」。
     *
     * 【为什么】v1.7.0 之前 UI 传的是 `File.name`，而商店安装的模型全叫
     * `model.gguf` —— 四个不同量化版本**名字完全一样**，`firstOrNull { it.name == fileName }`
     * 永远只会匹配到第一个。用户选 Q8_0 实际装的是 1.25bit。
     *
     * 现在 UI 传 `absolutePath`（唯一），显示名由 [ModelLocator.ggufDisplayName] 生成，
     * **显示与标识彻底分离**。
     */
    fun selectGguf(path: String) = viewModelScope.launch {
        val all = _state.value.modelsFound?.allGguf ?: return@launch
        val target = all.firstOrNull { it.absolutePath == path } ?: run {
            log("找不到模型：$path")
            return@launch
        }

        // 关键：换模型前先释放旧的
        if (_state.value.mtLoaded) {
            log("切换模型：先卸载当前引擎…")
            withContext(Dispatchers.IO) { mtEngine?.release() }
            mtEngine = null
            _state.update { it.copy(mtLoaded = false) }
        }

        prefs.edit { putString(KEY_SELECTED_GGUF, target.absolutePath) }
        // 重新扫描，让 gguf 指向新选的（保持 allGguf 不变）
        //
        // ⚡ v1.7.0【崩溃修复】同 selectOcr：`modelsFound!!` 在 null 时会崩溃，
        // 改为 null 时重新 scan 兜底。
        val found = (_state.value.modelsFound ?: ModelLocator.scan(
            null,
            prefs.getString(KEY_SELECTED_OCR, null),
            getApplication<Application>().filesDir,
        )).copy(gguf = target)
        _state.update { it.copy(modelsFound = found, translation = "", mtTiming = "") }

        log("已选择模型：${ModelLocator.ggufDisplayName(target)}（${target.length() / 1048576} MB）")
        log("请点「加载翻译」重新加载")
    }

    /** 跳转系统设置申请「所有文件访问」权限 */
    fun requestStoragePermission() {
        val ctx = getApplication<Application>()
        log("跳转设置页申请「所有文件访问」权限…")
        ModelLocator.openAllFilesAccessSettings(ctx)
    }

    /** 从设置页回来后重新检查 */
    fun onResumeCheck() {
        // ⚡ v33【致命修复】原来这里调 ModelLocator.scan() **不带参数**，
        //   → filesDir=null → allOcr 直接返回 emptyList()
        //   而 onResume() 每次回到前台都会调它，把 refreshModels() 刚填好的
        //   OCR 档位列表**覆盖成空**，于是 UI 上永远看不到「OCR 模型」选择器。
        //
        //   翻译模型没受影响，因为 gguf 是从 /sdcard 扫的，不依赖 filesDir。
        //   这就是"只有翻译模型选项、没有 OCR 选项"的根因。
        val preferred = prefs.getString(KEY_SELECTED_GGUF, null)
        val preferredOcr = prefs.getString(KEY_SELECTED_OCR, null)
        val filesDir = getApplication<Application>().filesDir
        // ⚡ v1.5.3：授权状态可能在这期间变了（用户刚点了「去授权」并打开开关），
        // 所以这里也要尝试建目录 —— 否则即使授权成功，目录也要等到下次
        // refreshModels() 才出现，用户会以为"授权了还是没生效"。
        ModelLocator.ensureModelDir()
        val found = ModelLocator.scan(preferred, preferredOcr, filesDir)
        val hasPerm = ModelLocator.hasAllFilesAccess()
        val before = _state.value.hasStoragePermission

        _state.update {
            it.copy(
                modelsFound = found,
                hasStoragePermission = hasPerm,
                error = when {
                    !hasPerm -> "缺少「所有文件访问」权限"
                    !found.allReady -> "模型未找到"
                    else -> null
                },
            )
        }

        // 只在状态变化时打日志，避免每次 onResume 都刷屏
        if (hasPerm && !before) {
            log("✓ 已获得「所有文件访问」权限")
            log("模型：OCR=${found.ocrReady} MT=${found.mtReady}")
            if (!found.allReady) {
                ModelLocator.diagnose().lines().forEach { log("  $it") }
            }
        }
    }

    // ---------------- 加载引擎 ----------------

    fun loadOcr() = viewModelScope.launch {
        val ctx = getApplication<Application>()
        val found = _state.value.modelsFound ?: return@launch
        val det = found.det ?: run { log("缺 det 模型"); return@launch }
        val rec = found.rec ?: run { log("缺 rec 模型"); return@launch }

        _state.update { it.copy(loading = true, error = null) }
        try {
            // ⚡ v36【乱码根治】用**该档位配套的字典**，而不是全局固定那一份。
            //
            // 【问题】small 和 tiny 的字符集完全不同：
            //   small → 18710 类  需要 18708 行字典
            //   tiny  →  6906 类  需要 6904 行字典
            // 之前永远用同一份 18708 行字典，加载 tiny 时 CTC 查表全部错位 → 满屏乱码。
            //
            // 【现在】字典跟着档位走（OcrBundle.dict）：
            //   1. 商店安装的档位 → 档位目录里的 dict.txt
            //   2. 手动放置的     → filesDir 里同名档位的全局副本
            //   切换档位时字典自动跟着切。
            val bundle = found.ocr
            val dict = withContext(Dispatchers.IO) {
                // 先把两份内置字典释放到 filesDir（供手动放置的档位兜底）
                ModelLocator.ensureDicts(ctx)
                bundle?.dict
                    ?: run {
                        // 兜底：按 rec 文件大小猜档位
                        val kind = when {
                            rec.length() in 4_400_000..4_500_000 -> "tiny"
                            else -> "small"
                        }
                        val f = java.io.File(
                            ctx.filesDir,
                            if (kind == "tiny") "ppocr_tiny_dict.txt" else "ppocr_dict.txt",
                        )
                        if (f.exists()) f else null
                    }
                    ?: error("找不到该 OCR 档位配套的字典（字符表）")
            }

            val engine = PaddleOcrEngine(det.absolutePath, rec.absolutePath, dict.absolutePath)
            val t0 = System.currentTimeMillis()
            engine.load()
            val dt = System.currentTimeMillis() - t0
            ocrEngine = engine
            _state.update { it.copy(ocrLoaded = true, loading = false, ocrLoadFailed = false) }
            log("OCR 引擎加载完成，耗时 ${sec(dt)}")
            log("  档位=${
                found.ocr?.displayNameWithSource ?: "未知"
            }  字典=${dict.name}（${dict.readLines().size} 项）")
        } catch (e: Throwable) {
            _state.update { it.copy(loading = false, ocrLoadFailed = true, error = "OCR 加载失败: ${e.message}") }
            log("OCR 加载失败: ${e.message}")
        }
    }

    fun loadMt() = viewModelScope.launch {
        val found = _state.value.modelsFound ?: return@launch
        val gguf = found.gguf ?: run { log("缺 gguf 模型"); return@launch }

        _state.update { it.copy(loading = true, error = null) }
        try {
            val engine = LlamaTranslator(gguf.absolutePath)
            val t0 = System.currentTimeMillis()
            engine.load()
            val dt = System.currentTimeMillis() - t0
            mtEngine = engine
            _state.update { it.copy(mtLoaded = true, loading = false, mtLoadFailed = false) }
            log("MT 引擎加载完成，耗时 ${sec(dt)}  n_ctx=${LlamaTranslator.DEFAULT_N_CTX} threads=${LlamaTranslator.DEFAULT_N_THREADS}")
        } catch (e: Throwable) {
            _state.update { it.copy(loading = false, mtLoadFailed = true, error = "MT 加载失败: ${e.message}") }
            log("MT 加载失败: ${e.message}")
        }
    }

    // ---------------- 释放引擎 ----------------

    /**
     * 释放 MT 引擎，归还内存。
     *
     * 真机上 1.25bit 常驻 ~740MB、Q4_K_M ~1.3GB，长时间不用时释放很有价值
     * （尤其 OCR + MT 同时加载时，加起来能吃掉 1GB+）。
     *
     * ⚠️ 注意 LlamaTranslator.release() 内部是**延迟释放**（等后台预热退出），
     *    所以这里不能马上把 mtLoaded 置 false 后立刻又 load —— 会与在途的
     *    nativeFree 抢同一块内存。因此释放期间禁用加载按钮（loading 标志）。
     */
    fun releaseMt() = viewModelScope.launch {
        if (mtEngine == null) {
            log("MT 引擎本来就未加载")
            toast("翻译引擎本来就没加载")
            return@launch
        }
        _state.update { it.copy(loading = true) }
        try {
            withContext(Dispatchers.IO) { mtEngine?.release() }
            mtEngine = null
            _state.update {
                it.copy(mtLoaded = false, loading = false, mtLoadFailed = false, translation = "", mtTiming = "")
            }
            // ⚡ v27：llama.cpp 的 mmap 权重 + KV cache 是 native 内存，
            //   release() 之后要等 native 析构才真正归还；GC 一次能加快这个过程。
            System.gc()
            log("MT 引擎已释放，内存归还")
            logMem("释放 MT 后")
            // ⚡ v1.0.2：给用户一个看得见的反馈（原来只写进折叠的日志面板）
            toast("翻译引擎已释放")
        } catch (e: Throwable) {
            _state.update { it.copy(loading = false) }
            log("MT 释放失败: ${e.message}")
            toast("翻译引擎释放失败：${e.message ?: "未知错误"}")
        }
    }

    /** 释放 OCR 引擎 */
    fun releaseOcr() = viewModelScope.launch {
        if (ocrEngine == null) {
            log("OCR 引擎本来就未加载")
            toast("OCR 引擎本来就没加载")
            return@launch
        }
        _state.update { it.copy(loading = true) }
        try {
            withContext(Dispatchers.IO) { runCatching { ocrEngine?.release() } }
            ocrEngine = null
            // ⚡ v35：顺便丢掉原图和识别中间结果，否则 "释放了还占着" 很难解释
            dropFullBitmap()
            _state.update {
                it.copy(
                    ocrLoaded = false, loading = false, ocrLoadFailed = false,
                    ocrLines = emptyList(), ocrRawText = "", ocrTiming = "", restoredText = "",
                )
            }
            System.gc()
            log("OCR 引擎已释放，内存归还")
            logMem("释放 OCR 后")
            toast("OCR 引擎已释放")
        } catch (e: Throwable) {
            _state.update { it.copy(loading = false) }
            log("OCR 释放失败: ${e.message}")
            toast("OCR 引擎释放失败：${e.message ?: "未知错误"}")
        }
    }

    /** 打点当前内存（便于用户直观看到释放效果） */
    private fun logMem(tag: String) {
        val rt = Runtime.getRuntime()
        val usedMb = (rt.totalMemory() - rt.freeMemory()) / 1048576
        val maxMb = rt.maxMemory() / 1048576
        // native 堆（Bitmap、ORT、llama.cpp 都在这），Android 8+ 可读
        val nativeMb = runCatching {
            val dbg = android.os.Debug.getNativeHeapAllocatedSize() / 1048576
            dbg.toString()
        }.getOrDefault("?")
        log("📊 [$tag] Java堆 ${usedMb}MB / 上限 ${maxMb}MB ｜ native ${nativeMb}MB")
    }

    /**
     * ⚡ v35：内存自检 —— 点一下就能看到进程真实占用。
     *
     * 为什么需要这个：用户报「启动 230MB，加载+释放后 290MB」，
     * 但 `Runtime.totalMemory()-freeMemory()` 只反映 **Java 堆**，
     * 看不到 native 混合（ONNX Runtime arena、llama.cpp mmap、Bitmap 像素）。
     *
     * 这里同时读：
     *  - Java 堆
     *  - native heap（Debug.getNativeHeapAllocatedSize）
     *  - **整个进程 RSS**（/proc/self/status 的 VmRSS）← 这才是用户看到的数
     *  - PSS（dumpsys meminfo 的口径）
     */
    fun checkMemory() = viewModelScope.launch {
        withContext(Dispatchers.IO) {
            val rt = Runtime.getRuntime()
            val javaUsedMb = (rt.totalMemory() - rt.freeMemory()) / 1048576
            val javaMaxMb = rt.maxMemory() / 1048576

            // native heap（Java 侧可见部分，不含 mmap 的 gguf）
            val nativeMb = runCatching {
                android.os.Debug.getNativeHeapAllocatedSize() / 1048576
            }.getOrDefault(-1L)

            // 整个进程 RSS —— 用户感知的"内存占用"
            var rssMb = -1L
            var hwmMb = -1L
            runCatching {
                java.io.File("/proc/self/status").readLines().forEach { line ->
                    when {
                        line.startsWith("VmRSS:") ->
                            rssMb = line.filter { it.isDigit() }.toLong() / 1024
                        line.startsWith("VmHWM:") ->
                            hwmMb = line.filter { it.isDigit() }.toLong() / 1024
                    }
                }
            }

            // mmap 的文件映射（gguf 权重，不算在 native heap 里）
            var rssFileMb = -1L
            runCatching {
                java.io.File("/proc/self/status").readLines().forEach { line ->
                    if (line.startsWith("RssFile:"))
                        rssFileMb = line.filter { it.isDigit() }.toLong() / 1024
                }
            }

            withContext(Dispatchers.Main) {
                log("════ 内存自检 ════")
                log("🌏 进程 RSS   ${rssMb}MB（峰值 ${hwmMb}MB）  ← 系统设置里看到的就是这个")
                log("📁 其中文件映射 ${rssFileMb}MB（mmap 的 gguf 权重等）")
                log("🔧 native 堆   ${nativeMb}MB（ORT / Bitmap / allocator）")
                log("☕ Java 堆     ${javaUsedMb}MB / 上限 ${javaMaxMb}MB")
                log("引擎状态：OCR=${if (_state.value.ocrLoaded) "已加载" else "未加载"} " +
                    "MT=${if (_state.value.mtLoaded) "已加载" else "未加载"}")
                log("═══════════════════")
            }
        }
    }

    /** 全部释放（排查内存问题时最有用） */
    fun releaseAll() = viewModelScope.launch {
        val hadMt = mtEngine != null
        val hadOcr = ocrEngine != null
        // ⚡ v1.1：没有引擎但有过加载失败（红点）时，扫把按钮也要有作用 ——
        //   把失败标记清掉，让徽章从红回到灰，用户才能重新试。
        val hadFailMark = _state.value.ocrLoadFailed || _state.value.mtLoadFailed
        if (!hadMt && !hadOcr) {
            if (hadFailMark) {
                _state.update { it.copy(ocrLoadFailed = false, mtLoadFailed = false) }
                log("已清除加载失败标记")
                toast("已重置状态：OCR / 翻译")
                return@launch
            }
            log("没有已加载的引擎")
            toast("没有已加载的引擎")
            return@launch
        }
        _state.update { it.copy(loading = true) }
        try {
            withContext(Dispatchers.IO) {
                runCatching { mtEngine?.release() }
                runCatching { ocrEngine?.release() }
            }
            mtEngine = null
            ocrEngine = null
            // ⚡ v27：顺便丢掉原图和识别中间结果，让内存真正回落
            dropFullBitmap()
            _state.update {
                it.copy(
                    ocrLoaded = false, mtLoaded = false, loading = false,
                    ocrLoadFailed = false, mtLoadFailed = false,
                    translation = "", mtTiming = "",
                )
            }
            // 建议 GC + 打点，便于用户看到释放效果
            System.gc()
            log("全部引擎已释放（MT=$hadMt OCR=$hadOcr）")
            logMem("释放全部后")
            toast("已释放：${if (hadMt) "翻译" else ""}${if (hadMt && hadOcr) "+" else ""}${if (hadOcr) "OCR" else ""}引擎")
        } catch (e: Throwable) {
            _state.update { it.copy(loading = false) }
            log("释放失败: ${e.message}")
            toast("释放失败：${e.message ?: "未知错误"}")
        }
    }

    // ---------------- 选图 ----------------

    /**
     * 选图。
     *
     * ⚡ v27【内存优化】拆成两份：
     *   - imageBitmap（缩略图）：只用于 UI 预览，长边 ≤ 720px，约 1~2MB
     *   - fullBitmap（原图）：只给 OCR 用，识别完立刻丢弃
     *
     * 【原问题】把 4000x3000 的原图（**48MB**）直接放进 UiState，
     *   UI 只是画一个 180dp 高的预览，却要常驻 48MB 到下次选图为止。
     *   而且 Compose 的 Image() 每次重组都会再生成一份 ImageBitmap 包装。
     */
    fun pickImage(uri: Uri) = viewModelScope.launch {
        loadImage("相册") { ctx -> PhotoSource.decode(ctx, uri) }
    }

    /**
     * ⚡ v37：相机拍完回来了。
     *
     * 与 [pickImage] 的唯一区别是解码走 File（已知绝对路径），
     * 少一次 contentResolver 查询，并且同样带 EXIF 方向矫正。
     */
    fun onPhotoCaptured(file: java.io.File?) = viewModelScope.launch {
        if (file == null || !file.exists() || file.length() == 0L) {
            log("相机未返回照片（可能取消了拍摄）")
            return@launch
        }
        loadImage("相机") { _ -> PhotoSource.decode(file) }
    }

    /**
     * 图片加载的公共流程：解码 → **转正后落盘** → 生成小预览 → 更新状态。
     *
     * ⚡ v38 大改：原图现在**存盘**而不是常驻内存。
     *
     * 【以前】`fullBitmap = bmp`（48MB 常驻），OCR 后才 `recycle()`。
     *   增加了裁切功能后，这个做法行不通了：裁切要能反复来，
     *   意味着原图得一直可用 —— 48MB 一直挂着，再加上裁切产生的中间 Bitmap，
     *   在 4GB 机器上非常危险。
     *
     * 【现在】原图 `compress` 到 `filesDir/photos/source.jpg`，
     *   然后**立刻 recycle**。内存只留一张长边 1280 的小预览（约 5MB）。
     *   裁切时用 `BitmapRegionDecoder` 只解裁切框那块像素。
     */
    private suspend fun loadImage(source: String, decoder: (Context) -> Bitmap?) {
        try {
            val ctx = getApplication<Application>() as Context
            val bmp = withContext(Dispatchers.IO) { decoder(ctx) }
                ?: run { log("$source 图片解码失败（文件损坏或格式不支持）"); return }

            val info = "${bmp.width} x ${bmp.height}"

            // ⚡ v38：落盘 + 小预览（在 IO 线程做，compress 是重活）
            val prepared = withContext(Dispatchers.IO) { PhotoSource.prepareSource(ctx, bmp) }
            // 原图使命完成，立刻回收（像素在 native 堆，不 recycle 要等 finalizer）
            runCatching { if (!bmp.isRecycled) bmp.recycle() }

            if (prepared == null) {
                log("$source 图片处理失败（无法写入临时文件）")
                return
            }
            val (preview, srcW, srcH) = prepared
            fullBitmap = null

            _state.update {
                it.copy(
                    imageBitmap = preview,
                    imageInfo = "$info → 原图 ${srcW}x$srcH",
                    hasSource = true,
                    sourceWidth = srcW,
                    sourceHeight = srcH,
                    cropRect = null,          // 新图默认不裁切
                    cropping = false,
                    ocrLines = emptyList(), ocrRawText = "", ocrTiming = "",
                    restoredText = "", translation = "", mtTiming = "",
                    manualText = "",
                )
            }
            log("已从$source 载入图片 $info → 原图已落盘，预览 ${preview.width}x${preview.height}")
            log("可点「✂ 裁切」框选需要识别的区域（不裁切则识别全图）")
        } catch (e: Throwable) {
            log("载入图片失败: ${e.message}")
        }
    }

    // ---------------- ⚡ v38：裁切 ----------------

    /** 进入裁切界面 */
    fun startCrop() {
        if (!_state.value.hasSource) { log("没有可裁切的图片"); return }
        _state.update { it.copy(cropping = true) }
    }

    /** 取消裁切（保留已有裁切框，不改变结果） */
    fun cancelCrop() {
        _state.update { it.copy(cropping = false) }
    }

    /**
     * 确认裁切框。
     *
     * @param rect 归一化坐标（0~1），相对**原图**。由 UI 把屏幕上的 dp 框换算过来。
     *
     * 传 null 表示「用整图」。
     */
    fun applyCrop(rect: RectF?) {
        val s = _state.value
        if (!s.hasSource) { log("没有可裁切的图片"); return }

        if (rect == null) {
            _state.update { it.copy(cropRect = null, cropping = false) }
            log("已取消裁切，将识别整图")
            return
        }

        // 归一化值收敛到 (0,1]，并保证至少有 1px
        val l = rect.left.coerceIn(0f, 0.999f)
        val t = rect.top.coerceIn(0f, 0.999f)
        val r = rect.right.coerceIn(l + 0.001f, 1f)
        val b = rect.bottom.coerceIn(t + 0.001f, 1f)
        val norm = RectF(l, t, r, b)

        val px = toPixelRect(norm, s.sourceWidth, s.sourceHeight)
        _state.update { it.copy(cropRect = norm, cropping = false) }
        log("已设定裁切区域：${px.width()} x ${px.height()} px（原图 ${s.sourceWidth}x${s.sourceHeight}）")
    }

    /** 恢复整图（清除裁切） */
    fun clearCrop() {
        _state.update { it.copy(cropRect = null, cropping = false) }
        log("已恢复整图")
    }

    /**
     * ⚡ v1.0.2：一键清空输入框 + 译文 + OCR 结果 + 图片。
     *
     * 【为什么需要】新版首页输入框是主场，用户翻完一段话想换个内容时，
     * 如果没有"清空"，得先手动全选删除文字、再去处理残留的图片和译文。
     *
     * 【为什么保留引擎】清空的是"这一轮的输入输出"，不是"环境"。
     * 顺手释放引擎会让下次翻译又要重新加载 —— 那是"清空"之外的事，
     * 交给设置页的"释放引擎"去做。
     */
    fun clearAll() {
        dropFullBitmap()
        _state.update {
            it.copy(
                manualText = "",
                translation = "",
                mtTiming = "",
                ocrLines = emptyList(),
                ocrRawText = "",
                ocrTiming = "",
                restoredText = "",
                imageBitmap = null,
                imageInfo = "",
                hasSource = false,
                sourceWidth = 0,
                sourceHeight = 0,
                cropRect = null,
                cropping = false,
                error = null,
            )
        }
        log("已清空输入、译文与图片")
    }

    /**
     * ⚡ v1.4.3：只删掉图片，**保留**已识别的文字与译文。
     *
     * ## 为什么不复用 `clearAll()`
     *
     * `clearAll()` 的语义是「清空一切」—— 文字、译文、图片全没了。
     * 但用户从图片区点「删除」，期望的是**只把这张照片拿掉**：
     * 如果照片已经 OCR 过，取到的文字还在输入框里，
     * 那些文字不应该被一起抹掉（用户可能正是想改用文字继续翻）。
     *
     * ## 保留哪些字段
     *
     * 保留：`manualText`（OCR 结果会填进来）、`translation`、`ocrLines`（如果有用）、
     *       `restoredText`（原文备份）
     * 清空：图片相关的全部（bitmap / 尺寸 / 裁切框 / info / hasSource）
     *
     * `ocrLines` 保留是因为界面上"识别结果"区块展示的是它；
     * 图片没了但识别结果还在，逻辑上是自洽的 —— 图是图，字是字。
     */
    fun clearImage() {
        dropFullBitmap()
        _state.update {
            it.copy(
                imageBitmap = null,
                imageInfo = "",
                hasSource = false,
                sourceWidth = 0,
                sourceHeight = 0,
                cropRect = null,
                cropping = false,
                error = null,
            )
        }
        log("已删除图片（识别结果与译文保留）")
    }

    /**
     * 归一化框 → 原图像素框。
     *
     * ⚠️ 必须做边界收敛：`Rect` 一旦超出图范围，`decodeRegion` 会抛
     * `IllegalArgumentException: rectangle is outside the image`。
     */
    private fun toPixelRect(n: RectF, w: Int, h: Int): Rect {
        val l = (n.left * w).toInt().coerceIn(0, w - 1)
        val t = (n.top * h).toInt().coerceIn(0, h - 1)
        val r = (n.right * w).toInt().coerceIn(l + 1, w)
        val b = (n.bottom * h).toInt().coerceIn(t + 1, h)
        return Rect(l, t, r, b)
    }

    /**
     * 按当前裁切设定取出**送给 OCR 的图**。
     *
     * 未裁切 → 解整图；已裁切 → 只解裁切框那块像素。
     */
    private suspend fun loadForOcr(): Bitmap? {
        val s = _state.value
        val ctx = getApplication<Application>() as Context
        return withContext(Dispatchers.IO) {
            val rect = s.cropRect
            if (rect == null) {
                PhotoSource.decodeStraight(PhotoSource.sourceFile(ctx))
            } else {
                PhotoSource.cropRegion(ctx, toPixelRect(rect, s.sourceWidth, s.sourceHeight))
            }
        }
    }

    /**
     * 丢弃原图引用（释放引擎时调用）。
     *
     * ⚡ v35：原来只做 `fullBitmap = null`，但 Bitmap 的像素**在 native 堆**，
     *   Java 引用置空后要等 GC + finalizer 才真正还给系统。
     *   一张 4000×3000 的图占 48MB，不及时 recycle 会让我们"释放了还占 48MB"。
     *
     * ⚡ v38 重要变更：**不再删除 `source.jpg`**。
     *
     *   v37 时这里会 `clearCaptures()` 把临时照片全删。但裁切功能上线后，
     *   `source.jpg` 是"原图存档"——用户可能刚裁完想再改，或者换 OCR 档位重识别。
     *   如果释放引擎就把它删了，"重新裁切"按钮会突然失效，体验很怪。
     *
     *   现在两个文件职责分离：
     *     - `capture.jpg`（相机原始输出）→ 用完即删
     *     - `source.jpg`（转正后原图）→ **随图片生命周期**，换图时才删
     *
     *   两者合计最多几 MB，而"能不能重裁"直接影响可用性，这个代价值得。
     */
    private fun dropFullBitmap() {
        val b = fullBitmap
        fullBitmap = null
        // 安全前提：UI 里用的是另一份缩略图（imageBitmap），这份没有别处持有
        runCatching { if (b != null && !b.isRecycled) b.recycle() }
    }

    // ---------------- OCR ----------------

    fun runOcr() = viewModelScope.launch {
        val engine = ocrEngine ?: run { log("OCR 未加载"); return@launch }
        if (!_state.value.hasSource) { log("没有可识别的图片，请先拍照或选图"); return@launch }

        // ⚡ v38：不再从 fullBitmap 取，改为**按裁切设定从磁盘取**
        val bmp = loadForOcr()
        if (bmp == null) { log("图片读取失败（临时文件可能已被清理）"); return@launch }

        _state.update { it.copy(busy = true, error = null) }
        try {
            val t0 = System.currentTimeMillis()
            val res = engine.recognize(bmp)
            val total = System.currentTimeMillis() - t0

            val lines = res.lines.map { it.text }
            val raw = lines.joinToString("\n")

            // 排版还原（满行判断需要图宽）
            val blocks = LayoutRestorer.restore(res.lines, res.imageWidth)
            val restored = if (blocks.size == res.lines.size) {
                // 没有合并，直接用原始行（菜单场景更合理）
                raw
            } else {
                LayoutRestorer.toCompactText(blocks)
            }

            val timing = "总 ${sec(total)}｜det 预处理 ${sec(res.timing.detPreMs)} + 推理 ${sec(res.timing.detInferMs)} + 后处理 ${sec(res.timing.detPostMs)}｜rec ${sec(res.timing.recMs)}"
            // ⚡ v26：同时打一份到 logcat，便于 adb 侧分析瓶颈（UI 里那行会被截断看不清）
            // ⚡ v1.3.0：logcat 这行**故意保留毫秒** —— 它是给 adb 侧做整数
            //   离线统计用的，毫秒整数比 "1.23s" 更好做脚本解析；UI 展示层才用秒。
            android.util.Log.i(
                "LexilensOCR",
                "timing total=${total}ms detPre=${res.timing.detPreMs} detInf=${res.timing.detInferMs} " +
                    "detPost=${res.timing.detPostMs} rec=${res.timing.recMs} lines=${res.lines.size} " +
                    "img=${res.imageWidth}x${res.imageHeight}",
            )

            _state.update {
                it.copy(
                    busy = false,
                    ocrLines = lines,
                    ocrRawText = raw,
                    restoredText = restored,
                    // ⚡ v23：OCR 结果**直接灌进可编辑文本框**（用户可改成正式版形态）
                    //   之前只写 restoredText，文本框是空的，用户还得手动复制粘贴。
                    //   现在识别完就能直接在框里改错别字/断行，然后点翻译。
                    manualText = restored,
                    ocrTiming = timing,
                )
            }
            log("OCR 完成：${res.lines.size} 行，$timing")
            log("已把识别结果填入文本框（${restored.length} 字符，可手动修改）")
            blocks.forEachIndexed { i, b -> log("  段${i + 1}: ${b.text.take(40)}") }

            // ⚡ v27【内存关键】OCR 结束后主动回收大对象
            //
            // 峰值来源（以 4000x3000 图、30 行文本为例）：
            //   rgb 46MB + scaled 46MB + detInput 10MB + prob 3.5MB
            //   + crops 全部(~50MB) + rec logits(~200MB) ≈ 350MB
            // recognize() 返回后这些都成了垃圾，但 JVM 不会立刻回收，
            // 用户看到的就是"跑完 OCR 内存还是 1GB"。
            //
            // 这里建议一次 GC —— 用户主动点的重操作，值得。
            //
            // ⚡ v38：这次要回收的是「按裁切解出来的那张图」。
            //   source.jpg 必须**留着**（用户可能想重裁），所以不能走 clearCaptures。
            runCatching { if (bmp !== _state.value.imageBitmap && !bmp.isRecycled) bmp.recycle() }
            fullBitmap = null
            System.gc()
            logMem("OCR 完成后")
        } catch (e: Throwable) {
            _state.update { it.copy(busy = false, error = "OCR 失败: ${e.message}") }
            log("OCR 异常: ${e.message}")
        }
    }

    // ---------------- 翻译 ----------------

    fun toggleDirection() {
        _state.update { it.copy(langPair = LangPair(it.langPair.to, it.langPair.from)) }
        log("方向切换为 ${_state.value.langPair.from.code} -> ${_state.value.langPair.to.code}")
    }

    fun autoDetectLang() {
        val text = _state.value.restoredText.ifBlank { _state.value.ocrRawText }
        if (text.isBlank()) return
        val lang = LangDetector.detect(text)
        val pair = if (lang == Lang.ZH) LangPair.ZH_TO_EN else LangPair.EN_TO_ZH
        _state.update { it.copy(langPair = pair) }
        log("自动检测主语言=$lang → 方向 ${pair.from.code}->${pair.to.code}（CJK占比 ${"%.0f".format(LangDetector.cjkRatio(text) * 100)}%）")
    }

    /** 更新手动输入文本（正式版形态：文本框直连翻译，OCR 结果也可导入编辑） */
    fun updateManualText(t: String) {
        _state.update { it.copy(manualText = t) }
    }

    fun runTranslate() = viewModelScope.launch {
        val engine = mtEngine ?: run { log("MT 未加载"); return@launch }
        // 优先手动输入框，其次 OCR 排版结果
        val src = _state.value.manualText.ifBlank { _state.value.restoredText.ifBlank { _state.value.ocrRawText } }
        if (src.isBlank()) return@launch
        val source = if (_state.value.manualText.isNotBlank()) "手动输入" else "OCR"
        log("翻译来源：$source（${src.length} 字符）")

        _state.update { it.copy(busy = true, translating = true, translation = "", mtTiming = "", error = null) }
        try {
            val pair = _state.value.langPair

            log("① 保护原文本…")
            // 中英混排保护（仅 EN→ZH）
            val prot = MixedScriptProtector.protect(src, pair.from, pair.to)
            if (!prot.isEmpty) log("混排保护：${prot.segments.size} 段中文已锁定")

            // ⚡ v15：按 token 预算分块，而不是固定 200 字符
            // 之前 1434 字符被切成 10 块 → 10 次独立 prefill → 每两三句停顿 1~2 秒
            val estTokens = TextChunker.estimateTokens(prot.masked)
            val chunks = TextChunker.chunkForContext(
                text = prot.masked,
                nCtx = LlamaTranslator.DEFAULT_N_CTX,
                reserveOutput = 420,
            )
            log("② 分块：${chunks.size} 块（估算 ${estTokens} tokens，${prot.masked.length} 字符）")
            if (chunks.size > 1) log("   各块字符数：${chunks.map { it.length }}")
            val t0 = System.currentTimeMillis()
            log("③ 调用引擎翻译（首块开始）…")
            val result = engine.translate(chunks, pair) { partial ->
                // 流式：把占位符还原后展示
                val shown = when (val r = MixedScriptProtector.restore(partial, prot)) {
                    is MixedScriptProtector.Restore.Ok -> r.text
                    is MixedScriptProtector.Restore.Partial ->
                        MixedScriptProtector.salvage(r.text, prot, r.missingIndices)
                    is MixedScriptProtector.Restore.Failed -> r.text
                }
                _state.update { it.copy(translation = shown) }
            }
            log("④ 引擎返回，长度=${result.targetText.length}")
            val total = System.currentTimeMillis() - t0

            // 最终结果：检查占位符还原情况
            val finalText = when (val r = MixedScriptProtector.restore(result.targetText, prot)) {
                is MixedScriptProtector.Restore.Ok -> r.text
                is MixedScriptProtector.Restore.Partial -> {
                    log("注意：${r.missingIndices.size} 个占位符丢失，已追加")
                    MixedScriptProtector.salvage(r.text, prot, r.missingIndices)
                }
                is MixedScriptProtector.Restore.Failed -> {
                    log("警告：占位符全部丢失，建议关保护重翻")
                    r.text
                }
            }

            val timing = "总 ${sec(total)}｜${chunks.size} 块"
            _state.update { it.copy(busy = false, translating = false, translation = finalText, mtTiming = timing) }
            log("翻译完成：$timing")

            // ⚡ v1.3.0：三段数据全部改用「秒」，并新增首字时长。
            //
            // 【为什么写进日志而不是只写 logcat】用户要在 App 里自己看，
            // 日志面板（设置 → 调试日志）是他唯一能随手翻到的地方。
            //
            // 【为什么分三行】首字时长 / prefill 速度 / decode 速度是三件不同的事：
            //   - 首字时长 = 用户体感（点了翻译到看见第一个字）
            //   - prefill 速度 = 模型处理输入的能力（决定长文本的等待）
            //   - decode 速度 = 模型生成输出的能力（决定译文"打字"的快慢）
            // 混在一行会看不清哪个指标在变差。
            result.perf?.let { p ->
                /**
                 * ⚡ v1.8.0-exp2：文案改为区分「实测」与「估算」。
                 *
                 * exp1 的教训：那版明明仍在估算，界面上看起来却像真数据，
                 * 用户无法判断该不该信。这一版把来源**明确打出来**。
                 *
                 * - `p.fromNative == true`  → 数字来自 native 的 llama_tokenize + 真实计时
                 * - `p.fromNative == false` → 加载的是旧 .so，退回估算（仅近似）
                 */
                val src = if (p.fromNative) "实测" else "估算"
                val perTokMs = if (p.promptTokens > 0) {
                    p.timeToFirstTokenSec * 1000.0 / p.promptTokens
                } else 0.0
                log(
                    "⚡ 首字时长 ${secOf(p.timeToFirstTokenSec)}" +
                        "（prompt ${p.promptChars} 字符，$src ${p.promptTokens} tok，" +
                        "平均 ${"%.2f".format(perTokMs)} ms/tok）",
                )
                /**
                 * Prefill 速度。
                 *
                 * - 实测模式下，分子是真实 token 数、分母是纯 prefill 耗时
                 *   → 这就是模型处理输入的**真实能力**，可与 llama.cpp 官方基准对比
                 * - 估算模式下分母含 JNI/tokenize 开销，是**保守下界**
                 */
                log(
                    "⚡ Prefill 速度 ${"%.1f".format(p.prefillTokPerSec)} tok/s" +
                        if (p.fromNative) {
                            "（$src：纯 prefill 耗时 ${secOf(p.prefillSec)}）"
                        } else {
                            "（估算：含 JNI/tokenize 开销，为保守下界）"
                        },
                )
                log(
                    "⚡ Decode 速度 ${"%.1f".format(p.decodeTokPerSec)} tok/s" +
                        "（$src 生成 ${p.decodeTokens} tok，耗时 ${secOf(p.decodeSec)}）",
                )
                // 固定开销 = 首字时长 − 纯 prefill。只有实测模式才有意义
                if (p.fromNative) {
                    log("⚡ 固定开销 ${secOf(p.firstTokenOverheadSec)}（JNI+tokenize+首 token 采样）")
                }
                // 一次翻译总共花了多久 —— 把上面三段串起来看更直观
                log("⚡ 端到端总耗时 ${sec(result.elapsedMs)}（分 ${p.chunks} 块推理）")
            } ?: log("⚡ 性能统计：本次 token 太少，无法计算速率")
        } catch (e: Throwable) {
            _state.update { it.copy(busy = false, translating = false, error = "翻译失败: ${e.message}") }
            log("翻译异常: ${e::class.java.name}: ${e.message}")
            e.stackTrace.take(8).forEach { log("  at $it") }
        }
    }

    override fun onCleared() {
        super.onCleared()
        ocrEngine?.release()
        mtEngine?.release()
    }
}