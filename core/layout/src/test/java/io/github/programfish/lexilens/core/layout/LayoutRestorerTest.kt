package io.github.programfish.lexilens.core.layout

import io.github.programfish.lexilens.core.model.Point
import io.github.programfish.lexilens.core.model.Quad
import io.github.programfish.lexilens.core.model.TextLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * LayoutRestorer 单测 —— 用例全部来自 M0-T5 实测暴露的真实场景
 */
class LayoutRestorerTest {

    private val IMG_W = 1200

    /**
     * 构造一行
     * @param fullLine true = 顶到右边距（可能折行）；false = 提前结束（独立条目）
     */
    private fun line(
        text: String,
        y: Float,
        h: Float = 40f,
        x: Float = 60f,
        fullLine: Boolean = false,
    ): TextLine {
        val w = if (fullLine) (IMG_W - x).toFloat() else 500f
        return TextLine(
            text = text,
            quad = Quad(
                topLeft = Point(x, y),
                topRight = Point(x + w, y),
                bottomRight = Point(x + w, y + h),
                bottomLeft = Point(x, y + h),
            ),
            confidence = 0.99f,
        )
    }

    // ---------- endsSentence ----------

    @Test
    fun `中文句号结尾应断句`() {
        assertTrue(LayoutRestorer.endsSentence("请勿在公园内投喂动物。"))
    }

    @Test
    fun `中文逗号结尾不应断句`() {
        assertFalse(LayoutRestorer.endsSentence("营业时间：早上九点，"))
    }

    @Test
    fun `中文汉字结尾不应断句_可能折行`() {
        assertFalse(LayoutRestorer.endsSentence("招牌菜推荐"))
    }

    @Test
    fun `英文句号结尾应断句`() {
        assertTrue(LayoutRestorer.endsSentence("Please keep your receipt."))
    }

    @Test
    fun `英文单词结尾不应断句_可能折行`() {
        assertFalse(LayoutRestorer.endsSentence("Welcome to Green Garden"))
    }

    @Test
    fun `数字结尾应断句`() {
        assertTrue(LayoutRestorer.endsSentence("红烧牛肉面 38"))
    }

    // ---------- join ----------

    @Test
    fun `中文接中文无空格`() {
        assertEquals("招牌菜推荐", LayoutRestorer.join("招牌菜", "推荐"))
    }

    @Test
    fun `英文接英文有空格`() {
        assertEquals("Green Garden", LayoutRestorer.join("Green", "Garden"))
    }

    @Test
    fun `中文接英文有空格`() {
        assertEquals("营业时间 OPEN", LayoutRestorer.join("营业时间", "OPEN"))
    }

    @Test
    fun `英文连字符折行去连字符`() {
        assertEquals("reservation", LayoutRestorer.join("reser-", "vation"))
    }

    // ---------- restore 核心场景 ----------

    @Test
    fun `独立条目不应被合并_菜单场景`() {
        // M0-T5 真实错例：招牌菜推荐 + 营业时间 被糊成一行
        // 关键：这些行都没顶到右边距 → 不可能折行 → 必须各自独立
        val lines = listOf(
            line("绿园餐厅", 0f),
            line("招牌菜推荐", 40f),
            line("营业时间：早上九点至晚上十点", 80f),
        )
        val blocks = LayoutRestorer.restore(lines, IMG_W)
        assertEquals(3, blocks.size)
        assertEquals("绿园餐厅", blocks[0].text)
        assertEquals("招牌菜推荐", blocks[1].text)
        assertEquals("营业时间：早上九点至晚上十点", blocks[2].text)
    }

    @Test
    fun `同一句被折行应合并_英文`() {
        // 上一行顶到右边距，且末尾是单词 → 折行 → 合并
        val lines = listOf(
            line("The museum is closed on Mondays", 0f, fullLine = true),
            line("and public holidays.", 40f, fullLine = false),
        )
        val blocks = LayoutRestorer.restore(lines, IMG_W)
        assertEquals(1, blocks.size)
        assertEquals("The museum is closed on Mondays and public holidays.", blocks[0].text)
    }

    @Test
    fun `中文长句折行应无空格合并`() {
        val lines = listOf(
            line("使用前请仔细阅读说明书，请勿将壶体", 0f, fullLine = true),
            line("浸入水中。", 40f, fullLine = false),
        )
        val blocks = LayoutRestorer.restore(lines, IMG_W)
        assertEquals(1, blocks.size)
        assertEquals("使用前请仔细阅读说明书，请勿将壶体浸入水中。", blocks[0].text)
    }

    @Test
    fun `间距过大应强制断段`() {
        val lines = listOf(
            line("红烧牛肉面 38元", 0f, h = 40f, fullLine = true),
            line("宫保鸡丁 42元", 100f, h = 40f, fullLine = true),  // gap=60 > 30
        )
        val blocks = LayoutRestorer.restore(lines, IMG_W)
        assertEquals(2, blocks.size)
    }

    @Test
    fun `紧凑标题加内容_标题独立`() {
        // 真实场景：菜单标题后紧跟菜品。标题不满行 → 独立
        val lines = listOf(
            line("Menu 菜单", 0f),
            line("Black Pepper Beef  黑椒牛柳  ￥48", 50f),
            line("Sweet and Sour Pork  糖醋里脊  ￥42", 100f),
        )
        val blocks = LayoutRestorer.restore(lines, IMG_W)
        assertEquals(3, blocks.size)
        assertEquals("Menu 菜单", blocks[0].text)
    }

    @Test
    fun `空输入返回空列表`() {
        assertTrue(LayoutRestorer.restore(emptyList(), IMG_W).isEmpty())
    }

    @Test
    fun `单行输入返回单块`() {
        val blocks = LayoutRestorer.restore(listOf(line("Hello", 0f)), IMG_W)
        assertEquals(1, blocks.size)
        assertEquals("Hello", blocks[0].text)
    }

    @Test
    fun `来源行索引正确记录`() {
        val lines = listOf(
            line("The museum is closed on Mondays", 0f, fullLine = true),
            line("and public holidays.", 40f, fullLine = false),
            line("营业时间", 100f, fullLine = false),
        )
        val blocks = LayoutRestorer.restore(lines, IMG_W)
        assertEquals(listOf(0, 1), blocks[0].sourceLineIndices)
        assertEquals(listOf(2), blocks[1].sourceLineIndices)
    }

    // ---------- 边界场景 ----------

    @Test
    fun `不传图宽时退化为句末判定`() {
        val lines = listOf(
            line("第一行结束。", 0f),
            line("第二行开始。", 40f),
        )
        val blocks = LayoutRestorer.restore(lines)   // 不传图宽
        assertEquals(2, blocks.size)
    }

    @Test
    fun `菜单价格列表应逐条独立`() {
        val lines = listOf(
            line("红烧牛肉面………38元", 0f),
            line("宫保鸡丁…………42元", 40f),
            line("麻婆豆腐………28元", 80f),
            line("温馨提示：如需发票请提前告知", 120f),
        )
        val blocks = LayoutRestorer.restore(lines, IMG_W)
        assertEquals(4, blocks.size)
    }

    @Test
    fun `两行都是满行且都未完则合并为一`() {
        val lines = listOf(
            line("第一部分内容，", 0f, fullLine = true),
            line("第二部分内容。", 40f, fullLine = false),
        )
        val blocks = LayoutRestorer.restore(lines, IMG_W)
        assertEquals(1, blocks.size)
        assertEquals("第一部分内容，第二部分内容。", blocks[0].text)
    }
}