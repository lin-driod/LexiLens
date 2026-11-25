package io.github.programfish.lexilens.core.layout

import io.github.programfish.lexilens.core.model.TextBlock
import io.github.programfish.lexilens.core.model.TextLine

/**
 * 把 OCR 的「视觉行」还原成人类可读的段落。
 *
 * 核心问题（M0-T5 实测）：OCR 给出的是"视觉行"，直接 join("\n") 会把一句话切成碎片，
 * 而盲目的按间距合并又会把独立条目糊成一行。
 *
 * 规则（见 m0/DECISIONS.md D-07）：
 *  1. 只在「上一行未结束（非句末标点）」**且**「行间距不算大」时才合并
 *  2. 中文接中文 → 直接拼（无空格）；英文接英文 → 加空格；中文接英文 → 加空格
 *  3. 行末是 '-' → 去连字符后拼（英文折行）
 *  4. 间距 > 0.75 × 行高 → 一定是新段落
 */
object LayoutRestorer {

    /** 行间距阈值系数：gap > 行高 * 此值 → 强制断段 */
    private const val GAP_RATIO = 0.75f

    /**
     * 满行阈值：上一行右边界距图片右边距 < 图宽 * 此值 → 视为"顶到边"（可能折行）
     * 反过来，如果右边距很大，说明这一行提前结束了 → 一定是独立条目
     */
    private const val FULL_LINE_RATIO = 0.08f

    /** 句末标点（出现即视为句子结束） */
    private const val SENTENCE_END = "。！？；!?;…"

    /** 句中停顿标点（句子未结束） */
    private const val SENTENCE_PAUSE = "，、,：:"

    /**
     * @param lines OCR 视觉行（已按阅读顺序排好）
     * @param imageWidth 原图宽度，用于判断"是否满行"。传 0 则不启用满行判断
     */
    fun restore(lines: List<TextLine>, imageWidth: Int = 0): List<TextBlock> {
        if (lines.isEmpty()) return emptyList()

        val heights = lines.map { it.quad.height }.filter { it > 0f }
        val medianHeight = if (heights.isEmpty()) 20f else heights.sorted()[heights.size / 2]
        val rightEdgeThreshold =
            if (imageWidth > 0) imageWidth * FULL_LINE_RATIO else Float.MAX_VALUE

        val blocks = mutableListOf<TextBlock>()
        var buf = lines[0].text.trimEnd()
        var bufIndices = mutableListOf(0)
        var bufTop = lines[0].quad.minY
        var bufBottom = lines[0].quad.maxY
        var prev = lines[0]

        for (i in 1 until lines.size) {
            val line = lines[i]
            val gap = line.quad.minY - prev.quad.maxY
            val bigGap = gap > medianHeight * GAP_RATIO

            // 关键判断：上一行是否"满行"？
            // 不满行 → 提前结束 → 绝不可能折行，一定断段
            val rightMargin = imageWidth - prev.quad.maxX
            val prevIsFullLine = imageWidth <= 0 || rightMargin < rightEdgeThreshold

            val shouldBreak = bigGap || endsSentence(buf) || !prevIsFullLine

            if (shouldBreak) {
                blocks += TextBlock(
                    text = buf,
                    sourceLineIndices = bufIndices.toList(),
                    top = bufTop,
                    bottom = bufBottom,
                )
                buf = line.text.trimEnd()
                bufIndices = mutableListOf(i)
                bufTop = line.quad.minY
                bufBottom = line.quad.maxY
            } else {
                buf = join(buf, line.text.trim())
                bufIndices += i
                bufBottom = maxOf(bufBottom, line.quad.maxY)
            }
            prev = line
        }
        blocks += TextBlock(buf, bufIndices.toList(), bufTop, bufBottom)
        return blocks.filter { it.text.isNotBlank() }
    }

    /**
     * 判断一段文本是否已经"说完了一句话"（可以断段）
     */
    fun endsSentence(text: String): Boolean {
        val t = text.trimEnd()
        if (t.isEmpty()) return true
        val c = t.last()
        return when {
            SENTENCE_END.indexOf(c) >= 0 -> true      // 句末 → 断
            SENTENCE_PAUSE.indexOf(c) >= 0 -> false   // 逗号/顿号 → 未完
            isCjk(c) -> false                          // 中文行末（折行）→ 未完
            c.isLetter() -> false                      // 英文无标点 → 未完
            else -> true                               // 数字/符号结尾 → 断
        }
    }

    /**
     * 把两行拼接起来，自动决定分隔符
     */
    fun join(head: String, tail: String): String {
        if (head.isEmpty()) return tail
        if (tail.isEmpty()) return head
        // 英文折行：连字符
        if (head.endsWith("-")) return head.dropLast(1) + tail
        val lastChar = head.last()
        val firstChar = tail.first()
        return if (isCjk(lastChar) && isCjk(firstChar)) {
            head + tail            // 中文 + 中文：无空格
        } else if (isCjk(lastChar) && !isCjk(firstChar)) {
            head + " " + tail      // 中文 + 英文：空格
        } else if (!isCjk(lastChar) && isCjk(firstChar)) {
            head + tail            // 英文 + 中文：不加空格（中文前不留空格）
        } else {
            head + " " + tail      // 英文 + 英文：空格
        }
    }

    /**
     * 是否 CJK 字符（含中文/日文/韩文及全角标点区）
     */
    fun isCjk(c: Char): Boolean {
        val code = c.code
        return (code in 0x4E00..0x9FFF) ||   // CJK 统一汉字
                (code in 0x3400..0x4DBF) ||   // 扩展 A
                (code in 0x3000..0x303F) ||   // CJK 标点
                (code in 0xFF00..0xFFEF) ||   // 全角字符
                (code in 0x3040..0x30FF)      // 日文假名
    }

    /** 用单换行拼接（菜单类密集排版更合适） */
    fun toCompactText(blocks: List<TextBlock>): String =
        blocks.joinToString("\n") { it.text }
}