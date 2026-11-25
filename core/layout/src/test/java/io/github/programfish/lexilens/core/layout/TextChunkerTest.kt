package io.github.programfish.lexilens.core.layout

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TextChunker 单测。
 *
 * 背景演进：
 *  - M0-D4：1.8B 模型长文本会崩，且批量拼接 prompt 不可靠 → 必须切块逐条推理
 *  - v16：对齐 translate-now，改为「先按空行分段 → 段落内按句子切」，阈值 600 字符
 *  - v16：新增 `chunkForContext`，按 token 预算判断，能装下就**不切**
 */
class TextChunkerTest {

    // ==================== 基础行为 ====================

    @Test
    fun `短文本不切`() {
        val chunks = TextChunker.chunk("Hello world")
        assertEquals(1, chunks.size)
        assertEquals("Hello world", chunks[0])
    }

    @Test
    fun `空文本返回空列表`() {
        assertTrue(TextChunker.chunk("").isEmpty())
        assertTrue(TextChunker.chunk("   ").isEmpty())
        assertTrue(TextChunker.chunk("\n\n\n").isEmpty())
    }

    @Test
    fun `单行短文本整段保留`() {
        val text = "绿园餐厅\n红烧牛肉面 38元"
        val chunks = TextChunker.chunk(text, maxChars = 100)
        assertEquals(1, chunks.size)
    }

    // ==================== 分段策略（v16 新行为）====================

    @Test
    fun `未超长时空行分段也整段保留`() {
        val text = "第一段内容。\n\n第二段内容。"
        val chunks = TextChunker.chunk(text, maxChars = 100)
        assertEquals(1, chunks.size)
    }

    @Test
    fun `超长时先按空行分段_段落边界不被跨越`() {
        val p1 = "A".repeat(300) + "。"
        val p2 = "B".repeat(300) + "。"
        val text = "$p1\n\n$p2"
        val chunks = TextChunker.chunk(text, maxChars = 400)
        assertEquals(2, chunks.size)
        assertTrue("第一块应是 A 段落", chunks[0].startsWith("A"))
        assertTrue("第二块应是 B 段落", chunks[1].startsWith("B"))
    }

    @Test
    fun `单个换行不算段落边界`() {
        val text = "第一行\n第二行"
        val chunks = TextChunker.chunk(text, maxChars = 100)
        assertEquals(1, chunks.size)
    }

    // ==================== 切分质量 ====================

    @Test
    fun `超长单行按句号切`() {
        val sentence = "这是一句完整的话。"
        val text = sentence.repeat(30)
        val chunks = TextChunker.chunk(text, maxChars = 100)
        assertTrue("应切成多块", chunks.size >= 3)
        assertTrue("每块不超长", chunks.all { it.length <= 100 })
        assertEquals(
            text.replace(" ", ""),
            chunks.joinToString("").replace(" ", "").replace("\n", ""),
        )
    }

    @Test
    fun `超长无标点硬切`() {
        val text = "a".repeat(500)
        val chunks = TextChunker.chunk(text, maxChars = 100)
        assertEquals(5, chunks.size)
        assertTrue(chunks.all { it.length <= 100 })
    }

    @Test
    fun `所有块都不为空`() {
        val text = (1..50).joinToString("\n") { "第${it}行内容" }
        val chunks = TextChunker.chunk(text, maxChars = 40)
        assertTrue(chunks.isNotEmpty())
        assertTrue(chunks.none { it.isBlank() })
    }

    @Test
    fun `切分后内容无丢失`() {
        val text = "第一段内容。第二段内容，还有更多。第三段。"
        val chunks = TextChunker.chunk(text, maxChars = 15)
        val joined = chunks.joinToString("").replace("\n", "").replace(" ", "")
        val orig = text.replace("\n", "").replace(" ", "")
        assertEquals(orig, joined)
    }

    @Test
    fun `句子边界优先`() {
        val text = "This is a sentence that ends here. " + "x".repeat(200)
        val chunks = TextChunker.chunk(text, maxChars = 100)
        assertTrue("第一块应以句号结尾", chunks[0].endsWith("."))
    }

    @Test
    fun `不切断 emoji 代理对`() {
        val text = "😀".repeat(100)
        val chunks = TextChunker.chunk(text, maxChars = 11)
        chunks.forEach { c ->
            assertTrue(
                "块不应以孤立代理结尾",
                !Character.isHighSurrogate(c.last()),
            )
        }
    }

    // ==================== token 估算 ====================

    @Test
    fun `纯英文 token 估算约为字符数除以 3_5`() {
        val text = "a".repeat(350)
        assertEquals(100, TextChunker.estimateTokens(text))
    }

    @Test
    fun `中文 token 估算约等于字数`() {
        assertEquals(100, TextChunker.estimateTokens("中".repeat(100)))
    }

    @Test
    fun `中英混合按各自规则折算`() {
        val text = "中".repeat(10) + "a".repeat(35)
        assertEquals(20, TextChunker.estimateTokens(text))
    }

    // ==================== chunkForContext（v16 核心）====================

    @Test
    fun `1434 字符英文文章在 4096 上下文下不切块`() {
        // 复现用户实际场景：约 1500 字符英文文章（每句 63 字符 × 24）
        val article = "Whether these results can be generalized to humans is unknown. ".repeat(24)
        assertTrue("测试文本应超过 1400 字符，实际 ${article.length}", article.length > 1400)

        val chunks = TextChunker.chunkForContext(article, nCtx = 4096)
        assertEquals("应该整段一次翻完，不切块", 1, chunks.size)
    }

    @Test
    fun `相同文本在 1024 上下文下会被切块`() {
        val article = "Whether these results can be generalized to humans is unknown. ".repeat(24)
        val chunks = TextChunker.chunkForContext(article, nCtx = 1024)
        assertTrue("1024 上下文下必须切块", chunks.size > 1)
    }

    @Test
    fun `超长文本在 4096 上下文下仍会切块`() {
        val huge = "a".repeat(20000)
        val chunks = TextChunker.chunkForContext(huge, nCtx = 4096)
        assertTrue("超长必须切", chunks.size > 1)
        chunks.forEach {
            assertTrue(
                "单块 token 超预算",
                TextChunker.estimateTokens(it) <= 2900,
            )
        }
    }

    @Test
    fun `chunkForContext 对空文本返回空`() {
        assertTrue(TextChunker.chunkForContext("").isEmpty())
        assertTrue(TextChunker.chunkForContext("   ").isEmpty())
    }
}