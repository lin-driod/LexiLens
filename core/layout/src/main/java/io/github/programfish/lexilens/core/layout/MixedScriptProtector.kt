package io.github.programfish.lexilens.core.layout

import io.github.programfish.lexilens.core.model.Lang

/**
 * 中英混排保护器（占位符方案）
 *
 * ## 为什么需要
 * 英译中时，英文段落里可能夹着中文（阅读题的中文提示、人名地名、注释等）。
 * 直接交给 1.8B 小模型会出三种事故：
 *  1. 把中文音译成拼音（杭州 → Hangzhou）
 *  2. 判定"已是中文"直接吞掉
 *  3. 中文被改写成别的词
 *
 * ## 做法
 * 把待保留片段抽出来换成 `{{0}}` `{{1}}`，让模型**看不到**它们，
 * 翻译完再把占位符换回原文。这样不依赖模型的指令遵循能力。
 *
 * ## 护栏
 * - 单片段长度 <= [MAX_SEGMENT_LEN]：整段中文不该保护，否则模型没东西可翻
 * - 保护总长度 <= 原文的 [MAX_PROTECT_RATIO]：占比过高说明本就该翻中文
 * - 仅 EN→ZH 方向保护中文；ZH→EN 暂不保护（避免把该翻的英文也锁住）
 */
object MixedScriptProtector {

    /** 单个片段最大长度（字符） */
    private const val MAX_SEGMENT_LEN = 50

    /** 保护片段总长度占原文的最大比例 */
    private const val MAX_PROTECT_RATIO = 0.35

    /** 中文汉字最短数量（单字容易是误识别或孤立标点） */
    private const val MIN_CJK_SEGMENT = 2

    /** 占位符格式：{{0}} */
    private fun placeholder(index: Int) = "{{" + index.toString() + "}}"

    /**
     * 匹配 {{0}} / {{ 12 }} 这类占位符。
     * ⚠️ 注意：ART (Android) 的正则引擎是 ICU4C，对未转义的裸 `{`、`}` 比 JVM 严格
     * （裸 `}` 在 JVM 容许、在 ART 上 PatternSyntaxException），
     * 所以所有花括号都必须转义。此处用普通字符串拼接，避免原始字符串歧义。
     */
    private val PLACEHOLDER_REGEX: Regex =
        Regex("\\{\\{\\s*(\\d+)\\s*\\}\\}")

    data class Protected(
        /** 掩码后的文本（送模型用） */
        val masked: String,
        /** 按索引保存的原文片段 */
        val segments: List<String>,
    ) {
        val isEmpty: Boolean get() = segments.isEmpty()
    }

    sealed interface Restore {
        data class Ok(val text: String) : Restore
        data class Partial(val text: String, val missingIndices: List<Int>) : Restore
        data class Failed(val text: String) : Restore
    }

    /**
     * 生成保护后的文本
     * 片段纯度要求：只含汉字（可含汉字间的间隔），遇到标点/英文/数字即断开。
     */
    fun protect(text: String, from: Lang, to: Lang): Protected {
        if (text.isBlank()) return Protected(text, emptyList())
        // 只在「英译中」时保护中文
        if (from != Lang.EN || to != Lang.ZH) return Protected(text, emptyList())

        // 1) 找出所有"纯汉字片段"的区间（标点/字母/数字都会打断）
        val ranges = findCjkRanges(text)
            .filter { isPureHanSegment(text, it.first, it.second) }
            .filter { it.second - it.first in MIN_CJK_SEGMENT..MAX_SEGMENT_LEN }

        if (ranges.isEmpty()) return Protected(text, emptyList())

        // 2) 护栏：保护总量占比不能太高（否则这本就是中文文本）
        val totalProtected = ranges.sumOf { it.second - it.first }
        if (totalProtected.toDouble() / text.length > MAX_PROTECT_RATIO) {
            return Protected(text, emptyList())
        }

        // 3) 拼接掩码文本
        val segments = mutableListOf<String>()
        val sb = StringBuilder()
        var cursor = 0
        for ((start, end) in ranges) {
            if (start > cursor) sb.append(text, cursor, start)
            segments += text.substring(start, end)
            sb.append(placeholder(segments.size - 1))
            cursor = end
        }
        if (cursor < text.length) sb.append(text, cursor, text.length)

        return Protected(sb.toString(), segments)
    }

    /** 片段内部除汉字外只允许空白（不允许标点） */
    private fun isPureHanSegment(text: String, start: Int, end: Int): Boolean {
        var hanCount = 0
        for (i in start until end) {
            val c = text[i]
            if (isHan(c)) hanCount++
            else if (!c.isWhitespace()) return false
        }
        return hanCount >= MIN_CJK_SEGMENT
    }

    /**
     * 把译文里的占位符还原成原文
     */
    fun restore(translated: String, protected: Protected): Restore {
        if (protected.isEmpty) return Restore.Ok(translated)

        val found = mutableSetOf<Int>()
        val restored = PLACEHOLDER_REGEX.replace(translated) { m ->
            val i = m.groupValues[1].toIntOrNull()
            if (i != null && i in protected.segments.indices) {
                found += i
                protected.segments[i]
            } else {
                m.value
            }
        }

        val missing = protected.segments.indices.filter { it !in found }
        return when {
            missing.isEmpty() -> Restore.Ok(restored.trim())
            missing.size == protected.segments.size -> Restore.Failed(restored.trim())
            else -> Restore.Partial(restored.trim(), missing)
        }
    }

    /**
     * 部分还原的补救：把丢失的片段追加到句末（尽量不丢信息）
     */
    fun salvage(translated: String, protected: Protected, missing: List<Int>): String {
        val lost = missing.mapNotNull { protected.segments.getOrNull(it) }
        if (lost.isEmpty()) return translated
        return translated.trimEnd() + " " + lost.joinToString("、")
    }

    // ---------- 内部：找汉字片段 ----------

    /**
     * 返回所有连续汉字区间。
     * 注意：全角逗号等 CJK 标点**不算**汉字，会打断片段。
     */
    internal fun findCjkRanges(text: String): List<Pair<Int, Int>> {
        val out = mutableListOf<Pair<Int, Int>>()
        var start = -1
        for (i in text.indices) {
            if (isHan(text[i])) {
                if (start < 0) start = i
            } else {
                if (start >= 0) {
                    out += start to i
                    start = -1
                }
            }
        }
        if (start >= 0) out += start to text.length
        return out
    }

    private fun isHan(c: Char): Boolean {
        val code = c.code
        return code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF
    }
}