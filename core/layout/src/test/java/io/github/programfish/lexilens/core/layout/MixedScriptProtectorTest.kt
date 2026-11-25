package io.github.programfish.lexilens.core.layout

import io.github.programfish.lexilens.core.model.Lang
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * MixedScriptProtector 单测
 * 场景：英译中时，英文段落里夹着中文（阅读题提示词）
 */
class MixedScriptProtectorTest {

    private val EN = Lang.EN
    private val ZH = Lang.ZH

    @Test
    fun `纯英文不保护`() {
        val p = MixedScriptProtector.protect(
            "According to the passage, the author is happy.",
            EN, ZH,
        )
        assertTrue(p.isEmpty)
        assertEquals("According to the passage, the author is happy.", p.masked)
    }

    @Test
    fun `英文中的中文片段被替换为占位符`() {
        val src = "According to the passage, the author's hometown is 杭州."
        val p = MixedScriptProtector.protect(src, EN, ZH)
        assertEquals(1, p.segments.size)
        assertEquals("杭州", p.segments[0])
        assertEquals("According to the passage, the author's hometown is {{0}}.", p.masked)
    }

    @Test
    fun `多个中文片段按顺序编号`() {
        val src = "He lived in 北京 for years, then moved to 上海."
        val p = MixedScriptProtector.protect(src, EN, ZH)
        assertEquals(listOf("北京", "上海"), p.segments)
        assertEquals("He lived in {{0}} for years, then moved to {{1}}.", p.masked)
    }

    @Test
    fun `还原占位符`() {
        val src = "He lived in 北京."
        val p = MixedScriptProtector.protect(src, EN, ZH)
        val restored = MixedScriptProtector.restore("他住在{{0}}。", p)
        assertTrue(restored is MixedScriptProtector.Restore.Ok)
        assertEquals("他住在北京。", (restored as MixedScriptProtector.Restore.Ok).text)
    }

    @Test
    fun `多个占位符全部还原`() {
        val src = "He lived in 北京 for years, then moved to 上海."
        val p = MixedScriptProtector.protect(src, EN, ZH)
        val r = MixedScriptProtector.restore("他住在{{0}}多年，后来搬到了{{1}}。", p)
        assertTrue(r is MixedScriptProtector.Restore.Ok)
        assertEquals("他住在北京多年，后来搬到了上海。", (r as MixedScriptProtector.Restore.Ok).text)
    }

    @Test
    fun `占位符部分丢失返回Partial`() {
        val src = "He lived in 北京 for years, then moved to 上海."
        val p = MixedScriptProtector.protect(src, EN, ZH)
        // 模型把 {{1}} 弄丢了
        val r = MixedScriptProtector.restore("他住在{{0}}多年，后来搬走了。", p)
        assertTrue(r is MixedScriptProtector.Restore.Partial)
        assertEquals(listOf(1), (r as MixedScriptProtector.Restore.Partial).missingIndices)
    }

    @Test
    fun `占位符全部丢失返回Failed`() {
        val src = "He lived in 北京."
        val p = MixedScriptProtector.protect(src, EN, ZH)
        val r = MixedScriptProtector.restore("他住在那儿。", p)
        assertTrue(r is MixedScriptProtector.Restore.Failed)
    }

    @Test
    fun `占位符被加了空格也能还原`() {
        val src = "He lived in 北京."
        val p = MixedScriptProtector.protect(src, EN, ZH)
        // 模型输出了 {{ 0 }}
        val r = MixedScriptProtector.restore("他住在{{ 0 }}。", p)
        assertTrue(r is MixedScriptProtector.Restore.Ok)
        assertEquals("他住在北京。", (r as MixedScriptProtector.Restore.Ok).text)
    }

    @Test
    fun `单字中文不保护`() {
        // 单字容易是误识别，不保护
        val src = "The answer is A or B 中."
        val p = MixedScriptProtector.protect(src, EN, ZH)
        assertTrue(p.isEmpty)
    }

    @Test
    fun `中文占比过高的文本不保护`() {
        // 中文占大头 → 这本就是中文内容，保护起来模型没东西可翻
        val src = "这是一段完全中文的文本，里面的内容本来就是中文，不应该被保护。" +
                "Only a little English here."
        val p = MixedScriptProtector.protect(src, EN, ZH)
        assertTrue(p.isEmpty)
    }

    @Test
    fun `少量中文嵌入大量英文时保护`() {
        // 这正是用户的阅读题场景：英文为主 + 一两个中文提示词
        val src = "According to the passage, the author's hometown is 杭州 " +
                "and he has lived there for many years since he was a child."
        val p = MixedScriptProtector.protect(src, EN, ZH)
        assertTrue(!p.isEmpty)
        assertEquals(listOf("杭州"), p.segments)
    }

    @Test
    fun `中文超长片段不保护`() {
        val longCjk = "很".repeat(60)
        val src = "Some English $longCjk more English."
        val p = MixedScriptProtector.protect(src, EN, ZH)
        assertTrue(p.isEmpty)
    }

    @Test
    fun `中译英方向不保护`() {
        // ZH -> EN 时，中文是待翻译的，不该保护
        val src = "作者的家乡是杭州。"
        val p = MixedScriptProtector.protect(src, ZH, EN)
        assertTrue(p.isEmpty)
        assertEquals(src, p.masked)
    }

    @Test
    fun `空文本直接返回`() {
        val p = MixedScriptProtector.protect("", EN, ZH)
        assertTrue(p.isEmpty)
        assertEquals("", p.masked)
    }

    @Test
    fun `保存失败时可追加丢失片段`() {
        val src = "He lived in 北京 for years, then moved to 上海."
        val p = MixedScriptProtector.protect(src, EN, ZH)
        val r = MixedScriptProtector.restore("他住在{{0}}多年，后来搬走了。", p)
        assertTrue(r is MixedScriptProtector.Restore.Partial)
        val partial = r as MixedScriptProtector.Restore.Partial
        val salvaged = MixedScriptProtector.salvage(partial.text, p, partial.missingIndices)
        assertTrue(salvaged.contains("上海"))
    }

    @Test
    fun `中文片段边界正确`() {
        val src = "a杭州b上海c"
        val ranges = MixedScriptProtector.findCjkRanges(src)
        assertEquals(2, ranges.size)
        assertEquals("杭州", src.substring(ranges[0].first, ranges[0].second))
        assertEquals("上海", src.substring(ranges[1].first, ranges[1].second))
    }

    @Test
    fun `中文标点会打断片段`() {
        // 注意："英文"也是汉字，所以这里用拉丁字母代替，避免干扰
        val src = "abc 北京，上海 xyz"
        val ranges = MixedScriptProtector.findCjkRanges(src)
        // "北京" 和 "上海" 应被全角逗号分开，共 2 段
        assertEquals(2, ranges.size)
        assertEquals("北京", src.substring(ranges[0].first, ranges[0].second))
        assertEquals("上海", src.substring(ranges[1].first, ranges[1].second))
    }
}