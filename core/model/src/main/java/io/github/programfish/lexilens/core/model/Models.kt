package io.github.programfish.lexilens.core.model

/**
 * 一个点（图像坐标系，原点左上）
 */
data class Point(val x: Float, val y: Float)

/**
 * 四边形（TL, TR, BR, BL 顺序，用于透视变换）
 */
data class Quad(
    val topLeft: Point,
    val topRight: Point,
    val bottomRight: Point,
    val bottomLeft: Point,
) {
    val points: List<Point> get() = listOf(topLeft, topRight, bottomRight, bottomLeft)
    val minX: Float get() = points.minOf { it.x }
    val maxX: Float get() = points.maxOf { it.x }
    val minY: Float get() = points.minOf { it.y }
    val maxY: Float get() = points.maxOf { it.y }
    val centerY: Float get() = (minY + maxY) / 2f
    val centerX: Float get() = (minX + maxX) / 2f
    val width: Float get() = maxX - minX
    val height: Float get() = maxY - minY
}

/**
 * OCR 识别出的一"视觉行"（未经排版还原）
 */
data class TextLine(
    val text: String,
    val quad: Quad,
    val confidence: Float,
)

/**
 * 排版还原后的一段（可能由多个 TextLine 合并而来）
 */
data class TextBlock(
    val text: String,
    /** 来源行的索引（用于 UI 高亮 / 调试） */
    val sourceLineIndices: List<Int>,
    /** 该块的垂直范围，用于 UI 定位 */
    val top: Float,
    val bottom: Float,
)

/**
 * 翻译方向
 */
enum class Lang(val code: String, val displayZh: String, val displayEn: String) {
    ZH("zh", "中文", "Chinese"),
    EN("en", "英文", "English"),
    ;

    /** 用于 Hy-MT2 prompt 的目标语言全称（中文 prompt 用中文名，英文 prompt 用英文名） */
    fun promptName(promptIsChinese: Boolean): String =
        if (promptIsChinese) displayZh else displayEn

    companion object {
        fun of(code: String): Lang = entries.firstOrNull { it.code == code } ?: ZH
    }
}

/**
 * 语言对
 */
data class LangPair(val from: Lang, val to: Lang) {
    companion object {
        val ZH_TO_EN = LangPair(Lang.ZH, Lang.EN)
        val EN_TO_ZH = LangPair(Lang.EN, Lang.ZH)
    }
}

/**
 * 翻译结果
 */
data class Translation(
    val sourceText: String,
    val targetText: String,
    val pair: LangPair,
    val elapsedMs: Long,
    /**
     * ⚡ v1.0.5：本次翻译的性能明细。
     *
     * 【为什么要统计这个】用户反馈 prefill 速度不够理想（同样跑在 MNN 上的
     * 同参数模型是它的好几倍），但之前只有一个"总耗时"，看不出慢在哪：
     *   - prefill 慢 → 喂 prompt 慢（STQ 无 GEMM，只能逐 token 前向）
     *   - decode 慢  → 吐字慢（受内存带宽限制）
     * 两者优化手段完全不同，必须分开测才能判断。
     */
    val perf: MtPerf? = null,
)

/**
 * MT 推理性能明细（预填充 / 首字 / 解码）
 *
 * ## 怎么在没有 native 计时的条件下测出来
 *
 * 早期 `.so` 是预编译产物（本机 NDK 无法运行），拿不到 C++ 侧的内部计时。
 * 但可以用 **Kotlin 侧时间差**反推，原理是 llama 推理严格分段：
 *
 * ```
 * nativeTranslate() 进入
 *        ↓  ← prefill（把整个 prompt 前向一遍）
 *   第一个 onToken() 回调   ← prefill 跑完、sample 出第一个 token 才回调
 *        ↓  ← decode（每生成一个 token 前向一次）
 *   第二个、第三个… onToken()
 * ```
 *
 * ⚡ v1.3.0 起 native 已可重编（H4 打通），但**这套 Kotlin 侧计时仍然保留**：
 * 它测的是"用户真实等待时间"，包含 JNI/字符串转换等全部开销，
 * 比纯 C++ 内部计时更接近体感，两者可以互补。
 *
 * ## 单位统一成「秒」
 *
 * 旧版用毫秒，日志打印成 `342ms`、`2871ms` —— 用户反馈「毫秒看得实在太难受了」。
 * 现在**所有耗时字段一律用秒（Double）**，打印保留 2 位小数。
 *
 * 用 Double 而不是 Float：Float 只有约 7 位有效数字，大数值时会丢精度。
 *
 * ## 三个时间段的划分
 *
 * ```
 * nativeTranslate() 调用
 *        │
 *   首字时长 (timeToFirstTokenSec)   ← 用户最关心的「点了翻译要等多久」
 *        │                              = prefill + JNI 开销 + 首个 token 采样
 *        ▼
 * 第一个 onToken() 回调
 *        │
 *   decode 时长 (decodeSec)          ← 后续 token 的生成速度
 *        │
 *        ▼
 *   最后一个 onToken()
 * ```
 *
 * 两点注意：
 * - `timeToFirstTokenSec` **包含** prefill 但不等同 —— 它还含 JNI 转换、
 *   prompt tokenize、首个 token 采样。差值见 [MtPerf.firstTokenOverheadSec]。
 * - `decodeSec` 不含第一个 token，否则与 prefill 重复计算。
 *
 * ## 精度说明（必须诚实标注）
 *
 * - token 数用的是 **UTF-8 片段回调次数**，不是严格 token 数
 * - `promptTokens` 是 [io.github.programfish.lexilens.core.layout.TextChunker.estimateTokens]
 *   的 **CJK 感知估算**（中文 1 字 ≈ 1 token，英文 3.5 字符 ≈ 1 token）。
 *   v1.8.0-exp1 之前是粗暴的 `字符数 / 2.5`，中英误差方向相反（中文低估 2 倍、
 *   英文高估 1.6 倍），已废弃。
 * - **绝对值不能当基准跑分，但横向对比足够**
 */
/**
 * MT 推理性能数据 —— ⚡ v1.3.0 重构
 *
 * ## 单位统一成「秒」
 *
 * 旧版用毫秒（`prefillMs` / `decodeMs`），日志里打印成 `342ms`、`2871ms` ——
 * 用户反馈「毫秒看得实在太难受了」。人读 `0.34s` / `2.87s` 比 `342ms` / `2871ms`
 * 直观得多，尤其要横向比较几千毫秒的数值时。
 *
 * 所以这版**所有耗时字段一律用秒（Double）**，打印时统一保留 2 位小数。
 * 不用 Float 是因为 0.01s 精度对 20 tok/s 量级来说刚好够，Float 只有 7 位有效数字，
 * 大数值时会丢精度；Double 在这点开销上无所谓。
 *
 * ## 三个时间段的划分（重要）
 *
 * ```
 * nativeTranslate() 调用
 *        │
 *   首字时长 (timeToFirstTokenSec)   ← 用户最关心的「点了翻译要等多久」
 *        │                              = prefill + JNI 开销 + 首个 token 采样
 *        ▼
 * 第一个 onToken() 回调
 *        │
 *   decode 时长 (decodeSec)          ← 后续 token 的生成速度
 *        │
 *        ▼
 *   最后一个 onToken()
 * ```
 *
 * 注意两点：
 * - `timeToFirstTokenSec` **包含** prefill，但不等同 —— 它还含 JNI 转换、
 *   prompt tokenize、首个 token 的采样开销。所以两个数**不必相等**，
 *   差值就是"非 prefill 的固定开销"，也有观测价值。
 * - `decodeSec` 从第一个 token 算到最后一个，**不含**第一个 token 本身，
 *   否则会和 prefill 重复计算（`decodeTokens = tokenCount - 1`）。
 */
data class MtPerf(
    /** 本次 prompt 的估计 token 数（由字符数粗估，仅作参考） */
    val promptTokens: Int,
    /** prompt 字符数 */
    val promptChars: Int,

    /**
     * ⚡ v1.3.0 新增：**首字时长**（秒）。
     *
     * 从调用 `nativeTranslate()` 到收到第一个 token 的墙钟时间。
     * 这是用户真实感受到的「按下翻译后要等多久」。
     */
    val timeToFirstTokenSec: Double,
    /** 预填充速度（tok/s）。prefill 阶段算的是 prompt 里所有 token / 耗时 */
    val prefillTokPerSec: Double,

    /**
     * ⚡ v1.8.0-exp1 新增：**纯 prefill 估算耗时**（秒）。
     *
     * 与 [timeToFirstTokenSec] 的区别：
     * - `timeToFirstTokenSec` = 用户体感（含 JNI 转换、tokenize、采样全部开销）
     * - `prefillSec` = 只有模型跑 prompt 前向的那一段
     *
     * 【为什么要单独给这个字段】
     * v1.3.0 起，`firstTokenOverheadSec` 是靠 `timeToFirstTokenSec - promptTokens/prefillTokPerSec`
     * 反推的 —— 但 `prefillTokPerSec` 本身就是 `promptTokens/timeToFirstTokenSec` 算出来的，
     * **代进去永远是 0**（自己减自己）。日志里那行「其中固定开销 0.000s」就是这个 bug 的表现。
     *
     * 现在直接把 prefill 耗时算好存进来，不再循环推导。
     *
     * 【这个值怎么算的】
     * 目前仍是**推导值**：`prefillSec = promptTokens / prefillTokPerSec`，
     * 而 `prefillTokPerSec` 按「prompt 估算 token / 首字时长」算。
     * 严格说它和首字时长是线性关系，不是真正的独立测量。
     *
     * 真正精确的做法是让 native 侧返回 `prefillMs`（`llama_jni.cpp:270` 附近
     * 已有 `tPrefill0/tPrefill1` 计时），但那需要改 JNI 签名 + 重编 .so，
     * 列为 v1.8.0-exp2。届时这个字段会换成 native 实测值。
     */
    val prefillSec: Double,

    /** 生成阶段耗时（秒）：第一个 token → 最后一个 token */
    val decodeSec: Double,
    /** 生成 token 数（回调次数 − 1，第一个算进首字时长） */
    val decodeTokens: Int,
    /** decode 速度（tok/s） */
    val decodeTokPerSec: Double,

    /** 分成几块推理（每块独立清 KV cache） */
    val chunks: Int,

    /**
     * ⚡ v1.8.0-exp2 新增：这批数据是否来自 **native 实测**。
     *
     * - `true`  → `promptTokens` / `prefillSec` / `decodeTokens` / `decodeSec`
     *             全部来自 native（`llama_tokenize` 的真实结果 + 真实计时），
     *             一个估算都没有
     * - `false` → 加载的是旧 `.so`（`nativeLastPerf` 返回全 0），
     *             退回 exp1 的 CJK 感知估算 —— **此时数字只是近似值**
     *
     * UI 层必须把这个标志显示出来（例如「实测」/「估算」标签）。
     * 教训来自 exp1：那版明明在估算，但界面上看不出来，用户以为数字是准的。
     */
    val fromNative: Boolean = false,
) {
    /**
     * 首字时长里，扣掉纯 prefill 之后的「固定开销」（秒）。
     *
     * ⚡ v1.8.0-exp1 修复：原来用 `promptTokens / prefillTokPerSec` 反推，
     * 但那两者互为倒数关系 → **结果恒为 0**（日志里一直显示 0.000s）。
     * 现在直接减 [prefillSec]，是真正独立的两个量。
     *
     * 这个差值的含义：JNI 字符串转换 + prompt tokenize + 首个 token 采样 +
     * nativeReset 等「与 prompt 长度无关的固定开销」。
     * 它能反映「为什么短文本翻译也有 1 秒以上等待」。
     */
    val firstTokenOverheadSec: Double
        get() = (timeToFirstTokenSec - prefillSec).coerceAtLeast(0.0)

    /**
     * 兼容期字段：老代码/日志若还引用毫秒值，走这里换算。
     * 新代码请直接用秒字段。
     */
    @Deprecated("改用 timeToFirstTokenSec（秒）", ReplaceWith("timeToFirstTokenSec"))
    val prefillMs: Long get() = (timeToFirstTokenSec * 1000).toLong()

    @Deprecated("改用 decodeSec（秒）", ReplaceWith("decodeSec"))
    val decodeMs: Long get() = (decodeSec * 1000).toLong()
}

/**
 * OCR 整体结果
 */
data class OcrResult(
    val lines: List<TextLine>,
    val imageWidth: Int,
    val imageHeight: Int,
    val timing: OcrTiming,
)

data class OcrTiming(
    val detPreMs: Long = 0,
    val detInferMs: Long = 0,
    val detPostMs: Long = 0,
    val recMs: Long = 0,
    val totalMs: Long = 0,
)

/**
 * 模型档位（OCR / 翻译）
 */
enum class ModelKind { OCR_DET, OCR_REC, OCR_DICT, MT }

data class ModelSpec(
    val id: String,
    val kind: ModelKind,
    val displayName: String,
    val fileName: String,
    /** 字节数 */
    val sizeBytes: Long,
    /** 下载 URL 候选（按优先级） */
    val urls: List<String>,
    val sha256: String? = null,
    /** 需要的可用内存（MB），用于机型分级 */
    val requiredRamMb: Int = 0,
    val description: String = "",
    val experimental: Boolean = false,
)