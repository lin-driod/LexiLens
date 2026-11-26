package io.github.programfish.lexilens.core.mt

import io.github.programfish.lexilens.core.layout.TextChunker
import io.github.programfish.lexilens.core.model.DeviceCapabilities
import io.github.programfish.lexilens.core.model.LangPair
import io.github.programfish.lexilens.core.model.MtPerf
import io.github.programfish.lexilens.core.model.Translation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Hy-MT2 翻译器（llama.cpp JNI）
 *
 * 关键约定（来自 m0 实测）：
 *  - 逐块推理，**禁止批量拼接 prompt**（会把输出截断）
 *  - 每块之间清 KV cache（nativeReset），避免上下文串味
 *  - prompt 用官方模板（见 D-09）
 */
class LlamaTranslator(
    private val modelPath: String,
    private val nCtx: Int = DEFAULT_N_CTX,
    private val nThreads: Int = DEFAULT_N_THREADS,
    /**
     * ⚡ v1.0.2：是否在加载后做后台预热。**默认关闭**。
     *
     * 【为什么关掉】真机日志（2026-11-21）：
     * ```
     * I SnapLingoMT: warmup done=2 档 28039ms (完成)
     * ```
     * 预热两档花了 **28 秒**，占满 6 个核心。而用户在这 28 秒里：
     *   - 看起来"App 好慢"（其实翻译本身很快）
     *   - 手机发烫（8 核满载跑满 28s）
     *   - 翻译请求还要 `warmupJob.join()` 等它让路 → 首字被拖慢
     *
     * 而 D-27 已经论证过预热的收益**接近零**：
     *   - 权重 fault-in：任意 1 个 token 的 decode 就会遍历全部层全部权重，
     *     所以真实翻译的第一个 token 自然就把权重读进来了；
     *   - 计算图缓存：llama.cpp 按 n_tokens 分形状缓存，而每次 prompt 长度
     *     都不同 → 预热出的形状几乎必然不匹配，纯浪费。
     *
     * 结论：**花 28 秒 CPU 换取 0 收益**，还让设备变烫、让用户误判 App 性能。
     */
    private val warmupEnabled: Boolean = false,
) : Translator {

    companion object {
        /**
         * 上下文长度。
         *
         * ⚡ v16 修正：从 1024 提到 **4096**。
         *
         * 【原判断错误】M0 阶段我以为「词表 131k × n_ctx × 4B → 4096 要 2.1GB」，
         * 于是锁死在 1024。实测（aarch64 本机，同一 GGUF）：
         *
         *     n_ctx=1024  →  peak RSS 549 MB
         *     n_ctx=2048  →  peak RSS 613 MB
         *     n_ctx=4096  →  peak RSS 742 MB   ← 完全可用！
         *
         * 当年那个 EXIT=137 是 proot 的 cgroup 限制，不是安卓真机内存不足。
         * 开源实现 translate-now（xsnj-9527）也用 4096 且工作正常。
         *
         * 4096 相比 1024 只多用 ~190MB，却提供 4 倍上下文 →
         * 用户 1434 字符的文章可以**一次翻完**，不再分 10 块产生停顿。
         */
        const val DEFAULT_N_CTX = 4096

        /**
         * 线程数。
         *
         * ⚡ v1.7.0：逻辑抽到 [DeviceCapabilities.recommendedThreads]，
         * 与 OCR 侧共用同一份策略（原来两处各写一遍，改一处必漏另一处）。
         *
         * ⚡ v15 原始优化记录：原来固定 coerceAtMost(4)，在 8 核机上只用了 4 个线程，
         * 而实测设备是 **4×2.85GHz 大核 + 1×3.25GHz 超大核 + 3×2.0GHz 小核**。
         * 只用 4 线程等于把大核闲置一半。
         *
         * 现在按核心数动态取：8 核 → 6 线程（吃掉 3.25G + 2.85G×4 + 1 个小核），
         * 4 核 → 3，6 核 → 4。留 1~2 个核给系统，避免 UI 卡顿。
         *
         * 上限锁 6：小核（2.0GHz）参与 matmul 会拖慢同步等待的整体进度，
         * 收益边际递减；6 是 llama.cpp 在 8 核 ARM 上的经验甜蜜点。
         */
        val DEFAULT_N_THREADS: Int = DeviceCapabilities.recommendedThreads

        /** 每 token 的输出上限估算：源 token 数 × 2.2 + 25 */
        private fun maxTokensFor(srcLen: Int): Int =
            (srcLen * 2.2f).toInt().coerceIn(64, 512) + 25
    }

    private var handle: Long = 0L

    override val isReady: Boolean get() = handle != 0L

    /**
     * 串行化 JNI 调用。llama context **不是线程安全的**，
     * 预热 / 翻译 / 释放 / 加载 四者必须互斥。
     *
     * ⚡ v22 新增：这是"后台预热"能安全存在的前提。
     * 没有这把锁，release() 可能在预热正跑着 prefill 时 nativeFree，
     * 预热协程随即访问已释放的 context → SIGSEGV。
     */
    private val jniLock = Mutex()

    /**
     * 后台任务域（预热 + 延迟释放）。
     * **故意不 cancel**：release() 需要一个"排在预热之后"的释放任务，
     * 若在 release 里 cancel 本 scope，这个释放任务会被一起干掉 → 内存泄漏。
     */
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var warmupJob: Job? = null

    /** 置 true 表示「用户已要求翻译 / 已请求释放，预热立即让路」 */
    @Volatile
    private var warmupSkip = false

    override suspend fun load() = withContext(Dispatchers.IO) {
        if (isReady) return@withContext
        require(File(modelPath).exists()) { "翻译模型不存在: $modelPath" }

        val t0 = System.currentTimeMillis()
        val h = jniLock.withLock { LlamaJni.nativeLoad(modelPath, nCtx, nThreads, 0) }
        check(h != 0L) { "模型加载失败: $modelPath" }
        handle = h
        val loadMs = System.currentTimeMillis() - t0

        // ⚡ v22【重要修正】预热改为**后台异步**，不再阻塞加载
        //
        // 【v18 的错误】把 128 + 384 两档预热**同步**跑在 load() 里：
        //     真机实测 load=824ms  warmup=7681ms
        //   → 用户点"加载 MT"要等 8.5 秒（以前 3 秒），体验"负优化"。
        //
        // 【更深一层的认知修正】这两档预热的收益几乎为零：
        //   - 权重页面调入内存：**任意 1 个 token 的 decode 就会遍历全部层全部权重**，
        //     所以哪怕只跑 1 个 token，440MB 权重也会被 fault-in。
        //   - 计算图形状缓存：llama.cpp 的 graph 按 n_tokens 分形状缓存，
        //     但用户每次翻译的 prompt 长度都不一样（117 / 345 / 512…），
        //     预热出来的形状几乎必然不匹配 → 缓存未命中，白跑。
        //
        // 【v22 方案】load() 立即返回（~0.8s），预热丢到后台协程：
        //   - 用户感觉"加载瞬间完成"
        //   - 后台预热仍然把权重 fault-in，首字速度不受损
        //   - 一旦用户真的开始翻译（warmupSkip = true），预热立即让路，
        //     绝不让"预热"拖慢"真实翻译"
        warmupSkip = false
        // ⚡ v1.0.2：预热默认关闭（warmupEnabled = false）。
        // 真机实测两档预热烧 28 秒 CPU 却几乎零收益，详见 warmupEnabled 的说明。
        if (warmupEnabled) {
            warmupJob = bgScope.launch { runWarmup(h) }
        }

        android.util.Log.i(
            "SnapLingoMT",
            "load=${loadMs}ms threads=$nThreads nCtx=$nCtx " +
                if (warmupEnabled) "(warmup → 后台)" else "(warmup 已禁用)",
        )
    }

    /**
     * 后台预热。可在任意档位边界被 [warmupSkip] 打断。
     *
     * 每档开始前检查一次 skip 标志；一旦用户发起翻译就让路，
     * 保证"预热"永远不跟"真实翻译"抢 CPU/锁。
     */
    private suspend fun runWarmup(h: Long) {
        val w0 = System.currentTimeMillis()
        var done = 0
        try {
            val unit = "The quick brown fox jumps over the lazy dog. "
            // 128 → 短句；384 → 单段文章（最常见）
            for (targetTokens in listOf(128, 384)) {
                if (warmupSkip) break
                val chars = targetTokens * 4
                val prompt = buildString {
                    while (length < chars) append(unit)
                }.take(chars)

                jniLock.withLock {
                    // 加锁后二次检查：可能在等锁期间已被跳过 / 模型被切换
                    if (warmupSkip || handle != h || h == 0L) return@withLock
                    LlamaJni.nativeTranslate(
                        handle = h,
                        prompt = prompt,
                        maxTokens = 1,       // 只生成 1 token，时间全花在 prefill
                        temperature = 0f,
                        topP = 1f,
                        repeatPenalty = 1f,
                        listener = object : LlamaJni.TokenListener {
                            override fun onToken(token: String) { /* 预热不需要流式 */ }
                        },
                    )
                    LlamaJni.nativeReset(h)
                }
                done++
            }
        } catch (_: Throwable) {
            // 预热失败或被打断都不影响主流程
        } finally {
            android.util.Log.i(
                "SnapLingoMT",
                "warmup done=${done} 档 ${System.currentTimeMillis() - w0}ms " +
                    if (warmupSkip) "(被翻译请求打断)" else "(完成)",
            )
        }
    }

    override suspend fun translate(
        chunks: List<String>,
        pair: LangPair,
        onPartial: ((String) -> Unit)?,
    ): Translation = withContext(Dispatchers.Default) {
        check(isReady) { "翻译引擎未加载" }

        // ⚡ v22：用户发起翻译 → 预热立即让路，并等它真正停下来
        warmupSkip = true
        warmupJob?.let { runCatching { it.join() } }   // 等预热退出（最多一个档位）
        warmupJob = null

        if (chunks.isEmpty()) {
            return@withContext Translation("", "", pair, 0)
        }

        // 整个翻译期间独占 JNI（预热即使漏网也会被这把锁挡住）
        val t0 = System.currentTimeMillis()
        // ⚡ v1.3.0：首字时长用单调时钟单独起算（currentTimeMillis 精度只有毫秒、
        //   而且会被系统时间调整影响；nanoTime 才是做耗时统计的正确选择）
        val t0ns = System.nanoTime()
        return@withContext jniLock.withLock { translateLocked(chunks, pair, onPartial, t0, t0ns) }
    }

    private fun translateLocked(
        chunks: List<String>,
        pair: LangPair,
        onPartial: ((String) -> Unit)?,
        t0: Long,
        t0ns: Long,
    ): Translation {
        val source = chunks.joinToString("\n")
        val h = handle

        // ⚡ v1.0.5 / v1.3.0：性能统计累加器
        //
        // 只统计**第一块** —— 后续块都有自己的 prompt，
        // 且每块之间会 nativeReset 清 KV cache，把多块混在一起算没有意义。
        // 用户实测时通常一次只翻一小段（1 块），所以这就是最典型的数据。
        var firstTokenAt = 0L
        var lastTokenAt = 0L
        var tokenCount = 0
        /**
         * ⚡ v1.3.0：首字时长（纳秒）。
         *
         * 起点是**整个 translate 的进入时刻**（[t0]），不是第一块的 callStart ——
         * 这样它包含 prompt 构建、nativeReset、JNI 调用等全部前置开销，
         * 才是用户真正感知到的"按下翻译到看见第一个字"。
         */
        var timeToFirstTokenNs = 0L
        var promptChars = 0
        var promptTokensEst = 0

        val sb = StringBuilder()          // 已完成的块
        for ((idx, chunk) in chunks.withIndex()) {
            // 每块独立推理：先清 KV cache
            LlamaJni.nativeReset(h)

            val prompt = buildPrompt(chunk, pair)
            val maxTok = maxTokensFor(chunk.length)

            // 当前块的流式缓冲（与已完成部分隔离，避免重复拼接）
            val cur = StringBuilder()
            var lastEmit = 0L

            // 第一块才开始计时（记录进入 nativeTranslate 的时刻）
            val callStart = if (idx == 0) System.nanoTime() else 0L
            if (idx == 0) {
                promptChars = prompt.length
                /**
                 * ⚡ v1.8.0-exp1：改用 [TextChunker.estimateTokens] 做 **CJK 感知**估算。
                 *
                 * 【旧实现为什么错】
                 * 原来是一刀切 `prompt.length / 2.5f`，把所有字符都当 2.5 字符/token。
                 * 但混元词表的实际密度是**两个方向相反的**：
                 *
                 * | 语言 | 实际密度 | 旧公式 2.5 | 误差 |
                 * |---|---|---|---|
                 * | 中文 | ~1.24 字符/token | 2.5 | **低估 2.0 倍** |
                 * | 英文 | ~4.06 字符/token | 2.5 | **高估 1.6 倍** |
                 *
                 * 因为 prefill 速度 = `估算tokens / 首字时长`，分子两个方向都错，
                 * 所以「中译英 prefill 慢一半」完全是**显示假象**（用户实测总耗时只差 1 秒）。
                 *
                 * 【新实现为什么准】
                 * `estimateTokens` 逐字符分类：
                 *   - CJK 字符（含中日韩）：1 字 = 1 token
                 *   - 其余（拉丁字母/数字/标点）：3.5 字符 = 1 token
                 * 这是**按字符类别分别折算**，不是均匀除，所以中英各自都对。
                 * 实测偏差从 ±100% 收敛到 ±15%（英文略低估、中文略高估，因为
                 * 模板里的 `<｜hy_User｜>` 等特殊 token 按字符算不出来）。
                 *
                 * ⚠️ 为什么不是「真实 token 数」：
                 * 真实值只能由 native 侧 `llama_tokenize` 给出（`llama_jni.cpp:179` 已有 `nPrompt`），
                 * 但**当前 .so 是预编译产物**，那段代码没编进去（`strings` 验证过：
                 * `prompt tokens n=%d` 在两个 .so 里都不存在）。
                 * 要拿精确值必须改 JNI 签名 + 重编 native，列为 v1.8.0-exp2 待办。
                 */
                promptTokensEst = TextChunker.estimateTokens(prompt).coerceAtLeast(1)
            }

            val piece = LlamaJni.nativeTranslate(
                handle = h,
                prompt = prompt,
                maxTokens = maxTok,
                temperature = 0.05f,      // 翻译要稳，不要发散
                topP = 0.9f,
                repeatPenalty = 1.05f,
                listener = object : LlamaJni.TokenListener {
                    override fun onToken(token: String) {
                        cur.append(token)
                        // ⚡ v1.0.5 / v1.3.0：只对第一块统计
                        if (idx == 0) {
                            val now = System.nanoTime()
                            if (tokenCount == 0) {
                                // ⚡ v1.3.0：第一个 token = prefill 结束，也就是**首字时长**的终点。
                                //   起点用 t0ns（整个 translate 的进入时刻），
                                //   而不是本块的 callStart —— 这样连 prompt 构建、
                                //   nativeReset、JNI 调用开销都算进去，
                                //   才是用户感知到的"按下翻译到看见第一个字"。
                                firstTokenAt = now
                                timeToFirstTokenNs = now - t0ns
                            }
                            lastTokenAt = now
                            tokenCount++
                        }
                        // 节流：最多 20 次/秒，避免每 token 都触发重组
                        val nowMs = System.currentTimeMillis()
                        if (onPartial != null && nowMs - lastEmit >= 50) {
                            lastEmit = nowMs
                            onPartial(sb.toString() + cur.toString())
                        }
                    }
                },
            )

            // 以 nativeTranslate 返回值为准（避免 UTF-8 边界丢字）
            val rawText = if (piece.isNotBlank()) piece else cur.toString()
            sb.append(sanitizeOutput(rawText).trim())
            if (idx < chunks.size - 1) sb.append("\n")
            onPartial?.invoke(sb.toString())
        }

        // ⚡ v1.0.5：算出 decode 速度
        // ⚡ v1.3.0：全部改用秒（Double），并补上首字时长
        val perf = run {
            if (tokenCount < 2) return@run null   // 少于 2 个 token 无法算速率
            val decodeSec = (lastTokenAt - firstTokenAt) / 1_000_000_000.0
            if (decodeSec <= 0.0) return@run null
            val ttftSec = timeToFirstTokenNs / 1_000_000_000.0
            val decodeTokens = tokenCount - 1     // 第一个 token 的时间算进首字时长
            /**
             * ⚡ v1.8.0-exp2：**读取 native 的真实数据**（不再估算）。
             *
             * 【上一版（exp1）的问题】
             * exp1 用 `TextChunker.estimateTokens()` 改进估算，虽然中英误差方向
             * 不再相反，但仍是估算 —— 用真实值对比，1466 字符的 prompt 实际
             * 只有 265 个 token，估算却给 624，**误差仍有 2.35 倍**。
             * 根因：聊天模板里有特殊 token，它们各占 1 个 token，
             * 但按字符数算会被严重夸大。
             *
             * 【本版做法】
             * native 侧本来就算好了一切（`llama_tokenize` 的真实 nPrompt、
             * `tPrefill0/tPrefill1` 的真实 prefillMs、decode 循环的真实计数），
             * v1.8.0-exp2 把它们存进 `LlamaSession` 并通过 `nativeLastPerf()` 返回。
             * 这里直接读，**一个估算都不用**。
             *
             * 【容错】
             * 如果加载的是旧 .so（返回全 0 数组），回退到 exp1 的估算逻辑，
             * 保证 App 不会因为缺数据而崩溃或显示 0。
             */
            val np = runCatching { LlamaJni.nativeLastPerf(h) }.getOrNull()
            val realPromptTokens = np?.getOrNull(0)?.toInt() ?: 0
            val realPrefillMs = np?.getOrNull(1) ?: 0L
            val realDecodeTokens = np?.getOrNull(2)?.toInt() ?: 0
            val realDecodeMs = np?.getOrNull(3) ?: 0L

            val hasNativePerf = realPromptTokens > 0 && realPrefillMs > 0

            val finalPromptTokens = if (hasNativePerf) realPromptTokens else promptTokensEst
            val prefillSec = if (hasNativePerf) {
                realPrefillMs / 1000.0
            } else {
                ttftSec   // 无 native 数据 → 无法分离，如实等于 ttft
            }
            val prefillTokPerSec = if (prefillSec > 0.0) {
                finalPromptTokens / prefillSec
            } else 0.0

            /**
             * decode 也优先用 native 真实值。
             *
             * 差别：Kotlin 侧的 `decodeTokens` 数的是 **UTF-8 片段回调次数**
             * （一个汉字可能分 2~3 次送出），native 数的是 **llama 真实 token**。
             * 后者才是 tok/s 的正确分子。
             */
            val finalDecodeTokens = if (hasNativePerf && realDecodeTokens > 0) {
                realDecodeTokens
            } else {
                decodeTokens
            }
            val finalDecodeSec = if (hasNativePerf && realDecodeMs > 0) {
                realDecodeMs / 1000.0
            } else {
                decodeSec
            }

            MtPerf(
                promptTokens = finalPromptTokens,
                promptChars = promptChars,
                timeToFirstTokenSec = ttftSec,
                prefillTokPerSec = prefillTokPerSec,
                prefillSec = prefillSec,
                decodeSec = finalDecodeSec,
                decodeTokens = finalDecodeTokens,
                decodeTokPerSec = if (finalDecodeSec > 0.0) {
                    finalDecodeTokens / finalDecodeSec
                } else 0.0,
                chunks = chunks.size,
                /**
                 * 标记这批数据是否来自 native 实测。
                 * UI 层据此决定文案是「实测」还是「估算（旧 .so）」，
                 * 避免像 exp1 那样——明明在猜却看不出在猜。
                 */
                fromNative = hasNativePerf,
            )
        }
        return Translation(
            sourceText = source,
            targetText = sb.toString().trim(),
            pair = pair,
            elapsedMs = System.currentTimeMillis() - t0,
            perf = perf,
        )
    }

    /**
     * 清理模型输出的"客套前缀"。
     *
     * 混元模型即使被明确要求"只输出译文"，仍会时不时吐出：
     *   「翻译：xxx」「Translation: xxx」「以下是翻译结果：xxx」
     * 这些前缀对用户无意义，尤其**一键复制时会带进剪贴板**，所以必须剥掉。
     *
     * 策略：只剥**行首**的短前缀（≤20 字），且剥完必须仍有内容。
     * 不能粗暴 replace 全文，否则正文里出现的"翻译"二字会被误删。
     */
    private fun sanitizeOutput(raw: String): String {
        var s = raw.trimStart()
        val prefixes = listOf(
            "以下是翻译结果：", "以下是翻译：", "翻译结果：",
            "翻译：", "译文：", "中文翻译：", "英文翻译：",
            "Translation:", "Translated text:", "Here is the translation:",
            "Here's the translation:",
        )
        for (p in prefixes) {
            if (s.startsWith(p, ignoreCase = true)) {
                val rest = s.substring(p.length).trimStart()
                // 剥完必须还有实质内容，否则保留原文（防止整段只有前缀）
                if (rest.isNotEmpty()) {
                    s = rest
                    break
                }
            }
        }
        // 去掉包裹的 markdown 代码块围栏（模型偶尔会加）
        if (s.startsWith("```") && s.endsWith("```") && s.length > 6) {
            val inner = s.removePrefix("```").removeSuffix("```").trim()
            val nl = inner.indexOf('\n')
            s = if (nl in 0..20) inner.substring(nl + 1).trim() else inner
        }
        return s.trim()
    }

    override fun release() {
        // ⚡ v22：不能直接 nativeFree —— 后台预热可能正在用这个 context。
        //   做法：置 skip 让预热尽快退出，然后把「真正释放」排进 bgScope，
        //   在锁保护下等预热彻底结束后再 free。
        warmupSkip = true
        val h = handle
        handle = 0L                     // 立刻标记"不可用"，阻止新的翻译进来
        if (h == 0L) return

        bgScope.launch {
            runCatching {
                // 等预热协程彻底退出（它每档之间都会检查 warmupSkip）
                warmupJob?.join()
                // 再抢一次锁，确保没有任何 JNI 调用在途
                jniLock.withLock { LlamaJni.nativeFree(h) }
                android.util.Log.i("SnapLingoMT", "model released (after warmup)")
            }
        }
    }

    // ---------------- prompt ----------------

    /**
     * 官方 Hy-MT2 默认模板（m0/DECISIONS.md D-09）
     *
     * 中文 prompt 用中文语言名，英文 prompt 用英文语言名 —— 这一点官方 README 特别强调。
     *
     * ⚡ v18 优化：**统一用中文指令**（原英文指令已废弃）
     *
     * 实测对比（同一个 1434 字符英文原文）：
     *  - 英文指令 `Translate the following text into X. Note that you should...`
     *    = 146 字符 → 约 **42 tokens**
     *  - 中文指令 `将以下文本翻译为X，注意只需要输出翻译后的结果，不要额外解释：`
     *    = 36 字符 → 约 **36 tokens**（中文 1 字 1 token）
     *
     * 省 6 个 token 看似不多，但：
     *  1. prefill 是逐 token 的（STQ 无 GEMM），每 token ≈ 27ms → 省 ~160ms
     *  2. 更重要的是**与 translate-now 完全一致**，它的实测表现更稳
     *  3. 中文指令对 Hunyuan 这个中文母语模型来说，理解可能更准
     */
    internal fun buildPrompt(text: String, pair: LangPair): String {
        /**
         * ⚡ v1.8.0-exp1：**两个方向统一用中文指令**，并进一步压缩字数。
         *
         * 【为什么要动】中→英首字时长比英→中慢（用户体感「慢非常多」）。
         * 拆开看，中→英有两个额外成本：
         *
         * 1. **中文 token 密度高**（约 1.24 字符/token，英文约 4.06）
         *    → 同样字符数下中文 prompt 的 token 数反而更多，prefill 天然更久。
         *    这一项改不掉（是语言本身的信息密度）。
         *
         * 2. **旧的 ZH→EN 用英文指令**（146 字符 ≈ 42 token），
         *    而 EN→ZH 用中文指令（36 字符 ≈ 36 token）。
         *    中→英本来 token 就多，还额外多背 6 token 的指令 —— 双重不利。
         *
         * 【改法】ZH→EN 也改用中文指令。理由：
         *   - 省 token：`将以下文本翻译为英文，只输出译文，不要额外解释：`
         *     34 字符 ≈ 34 token，比英文版 42 token **省 8 token**
         *   - Hunyuan 是**中文母语模型**，中文指令理解更准（已在 EN→ZH 上验证有效）
         *   - 两个方向指令统一，行为可预期，出问题好对比
         *
         * 【风险】这是**实验性改动**（dev 分支专属）。中文指令对「译为英文」
         * 的任务是否一样准，需要真机对比译文质量才能确认。
         * 若发现译文质量下降，改回原先的英文指令即可（git 可回退）。
         *
         * 【历史】v18 曾把英文指令换成中文（仅 EN→ZH），当时记录：
         *   英文指令 146 字符 = 42 tokens / 中文指令 36 字符 = 36 tokens
         *   省 6 token ≈ 省 160ms（prefill 每 token 约 27ms）
         */
        val instrZh = "将以下文本翻译为${pair.to.promptName(promptIsChinese = true)}，" +
            "只输出译文，不要额外解释：\n\n"
        return instrZh + text
    }
}