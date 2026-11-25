package io.github.programfish.lexilens.core.layout

/**
 * 翻译分块器。
 *
 * ⚡ v16 重大修订：对齐开源实现 translate-now（GitHub: xsnj-9527/translate-now）
 *
 * **历史教训（v15 及之前）**
 *  - 分块阈值固定 200 **字符**，与实际 token 数完全脱节
 *  - 200 个英文字符 ≈ 57 tokens，n_ctx=1024 只用了 5.6%
 *  - 1434 字符被切成 **10 块** → 10 次独立 prefill
 *    → 用户感知为「每两三句停顿 1~2 秒」
 *
 * **本次修订（对齐 translate-now）**
 *  - n_ctx 从 1024 提到 **4096**：实测峰值 RSS 仅 742MB（不是原先以为的 2.1GB OOM）
 *  - 单块上限从 200 提到 **600 字符**（与 translate-now 一致）
 *  - 切分策略改为「先按空行分段」→ 段落内再按句子切
 *  - 效果：1434 字符 → **1 块**，一次翻完，零停顿
 */
object TextChunker {

    /** 兼容旧引用 */
    const val DEFAULT_MAX_CHARS = 200

    /**
     * 单块字符上限（对齐 translate-now 的 600）。
     * 600 英文字符 ≈ 170 tokens，而 n_ctx=4096 可容纳 ~3700 输入 token，
     * 所以这个值不是上下文上限，只是「语义完整」的切分粒度。
     */
    const val MAX_CHARS = 600

    /** 模板开销（<｜hy_begin｜><｜hy_User｜>…<｜hy_Assistant｜>）≈ 24 tokens */
    private const val TEMPLATE_TOKENS = 24

    /**
     * 估算 token 数（刻意保守，宁可高估）。
     *  - CJK 字符：1 字 ≈ 1 token
     *  - 其他（英文/标点）：按 3.5 字符/token 折算
     */
    fun estimateTokens(text: String): Int {
        var cjk = 0
        for (c in text) if (isCjk(c)) cjk++
        val latinish = text.length - cjk
        return cjk + (latinish / 3.5).toInt()
    }

    private fun isCjk(c: Char): Boolean {
        val code = c.code
        return code in 0x4E00..0x9FFF ||      // CJK 统一表意文字
                code in 0x3400..0x4DBF ||     // 扩展 A
                code in 0x3040..0x30FF ||     // 日文假名
                code in 0xAC00..0xD7AF        // 韩文
    }

    /**
     * 按上下文窗口预算分块（**推荐用法**）。
     *
     * @param text 待翻译文本
     * @param nCtx 上下文窗口（tokens），默认 4096
     * @param reserveOutput 为输出预留的 token 数（中文输出约 1 字 1 token）
     * @return 块列表；**整段能放下时返回单元素列表（一次翻完，零停顿）**
     */
    fun chunkForContext(
        text: String,
        nCtx: Int = 4096,
        reserveOutput: Int = 1200,
    ): List<String> {
        if (text.isBlank()) return emptyList()

        val inputBudget = (nCtx - TEMPLATE_TOKENS - reserveOutput).coerceAtLeast(64)

        // 整段能放下 → 不切，一次翻完（消除所有块间停顿）
        if (estimateTokens(text) <= inputBudget) return listOf(text.trim())

        // 需要切：把 token 预算折算成字符预算
        val est = estimateTokens(text).coerceAtLeast(1)
        val charsPerToken = text.length.toFloat() / est
        val charBudget = (inputBudget * charsPerToken).toInt().coerceAtLeast(MAX_CHARS)

        return chunk(text, charBudget)
    }

    /**
     * 把长文本切成若干块。
     *
     * 切分策略（对齐 translate-now 的 `segments()`）：
     *  1. **先按空行分段** —— 段落是作者主动划的语义边界，绝不跨段落切
     *  2. 段落超长 → 在句子边界切（`。！？!?;；\n`，或 `.` 后跟空白）
     *  3. 句子边界太靠前（< 1/3）→ 退而在空格处切
     *  4. 都没有 → 硬切（但不切断代理对 / emoji）
     *
     * @param maxChars 每块最大字符数
     */
    fun chunk(text: String, maxChars: Int = MAX_CHARS): List<String> {
        if (text.isBlank()) return emptyList()
        require(maxChars >= 2) { "maxChars 至少为 2" }
        if (text.length <= maxChars) return listOf(text.trim())

        val result = mutableListOf<String>()

        // 1) 先按空行分段（段落边界是硬边界）
        for (paragraph in text.trim().split(Regex("\\n[\\t ]*\\n+"))) {
            var rest = paragraph.trim()
            if (rest.isEmpty()) continue

            // 2) 段落超长 → 在 maxChars 窗口内找最佳切点
            while (rest.length > maxChars) {
                var end = maxChars

                // 找窗口内最后一个句子结束符
                val sentenceEnd = (0 until maxChars).lastOrNull { i ->
                    val c = rest[i]
                    c in "。！？!?;；\n" ||
                            (c == '.' && i + 1 < rest.length && rest[i + 1].isWhitespace())
                } ?: -1

                if (sentenceEnd >= maxChars / 3) {
                    // 句子边界足够靠后 → 用它
                    end = sentenceEnd + 1
                } else {
                    // 否则退而在空格处切
                    val space = rest.take(maxChars).indexOfLast { it.isWhitespace() }
                    if (space >= maxChars / 2) end = space + 1
                }

                // 保护代理对：别把 emoji 切成两半
                if (end > 0 && Character.isHighSurrogate(rest[end - 1])) end--

                result += rest.substring(0, end).trim()
                rest = rest.substring(end).trim()
            }
            if (rest.isNotEmpty()) result += rest
        }
        return result.filter { it.isNotBlank() }
    }
}