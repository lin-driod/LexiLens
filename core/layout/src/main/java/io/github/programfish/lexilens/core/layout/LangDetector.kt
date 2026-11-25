package io.github.programfish.lexilens.core.layout

import io.github.programfish.lexilens.core.model.Lang

/**
 * 语言方向判定（见 m0/DECISIONS.md D-08）
 *
 * M0-T5 实测问题：中英混排招牌被判成 en，导致把英文又翻成中文（"禁止吸烟 禁止吸烟"）。
 * 修复：按 CJK 字符占比判定，阈值 40%。
 */
object LangDetector {

    /**
     * CJK 占比阈值。
     *
     * M0-T5 实测调优：单纯用"占比 >= 40%"不够。
     * 例如"禁止吸烟 NO SMOKING" = 4 CJK / 9 拉丁 = 31%，会被误判成英文，
     * 但人类一眼就知道这是中文招牌（附带英文）。
     *
     * 所以判定改为：**CJK 字符数 >= 最小数量** 且 **占比 >= 阈值**
     * 逻辑：只要图上有成词的中文，用户大概率想翻成英文。
     */
    private const val CJK_RATIO_THRESHOLD = 0.3

    /** 至少要有这么多个 CJK 字符才算"中文文档"（约一个词） */
    private const val MIN_CJK_COUNT = 2

    /**
     * 判定文本主语言
     * @return 主语言（决定翻译方向）
     */
    fun detect(text: String): Lang {
        val (nCjk, nLatin) = count(text)
        if (nCjk == 0 && nLatin == 0) return Lang.ZH
        if (nCjk == 0) return Lang.EN
        val ratio = nCjk.toDouble() / (nCjk + nLatin)
        return if (nCjk >= MIN_CJK_COUNT && ratio >= CJK_RATIO_THRESHOLD) Lang.ZH else Lang.EN
    }

    /** CJK 字符占比（调试/展示用） */
    fun cjkRatio(text: String): Double {
        val (nCjk, nLatin) = count(text)
        val total = nCjk + nLatin
        return if (total == 0) 0.0 else nCjk.toDouble() / total
    }

    private fun count(text: String): Pair<Int, Int> {
        var nCjk = 0
        var nLatin = 0
        for (c in text) {
            when {
                // CJK 标点（0x3000-0x303F）不计入，避免"中文，。！"被虚增
                LayoutRestorer.isCjk(c) && c.code !in 0x3000..0x303F -> nCjk++
                c in 'a'..'z' || c in 'A'..'Z' -> nLatin++
            }
        }
        return nCjk to nLatin
    }
}