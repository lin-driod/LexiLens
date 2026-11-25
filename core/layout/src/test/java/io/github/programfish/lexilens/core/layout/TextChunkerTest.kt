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

    // ============ v1.8.0-exp1：证明旧的 prompt length 除以 2.5 有多离谱 ============
    //
    // 背景：LlamaTranslator 曾用 `prompt.length / 2.5f` 估算 prompt token 数，
    // 导致 prefill 速度（tok/s）这个显示值在两个语言方向上误差**方向相反**：
    //   - 中文：实际约 1.24 字符/token，但公式当 2.5 → 分子算小了约一半 → 显示速度偏低
    //   - 英文：实际约 4.06 字符/token，但公式当 2.5 → 分子算大了约 1.6 倍 → 显示速度偏高
    // 于是「中译英 prefill 慢一半」成了纯粹的显示假象（用户实测总耗时只差 1 秒多）。
    //
    // 下面三个测试把这个差距量化，防止将来有人「优化」回除以 2.5。

    @Test
    fun `旧公式会低估中文 token 数约一半`() {
        // 用户实测的真实样本：485 个中文字符 → 日志显示 248 tok
        // 说明旧公式（485/2.5 = 194）与真实值（约 500）差了一半以上
        val chinese = "中".repeat(485)
        val newEst = TextChunker.estimateTokens(chinese)   // 485（1 字 = 1 tok）
        val oldEst = (chinese.length / 2.5f).toInt()       // 194

        assertTrue(
            "新估算（$newEst）应比旧公式（$oldEst）更接近真实的 ~500",
            newEst > oldEst * 2,
        )
        assertTrue(
            "中文估算误差应在 15% 以内，实际 $newEst vs 真实 ~485",
            kotlin.math.abs(newEst - 485) <= 485 * 0.15,
        )
    }

    @Test
    fun `旧公式会高估英文 token 数约 1_6 倍`() {
        // 用户实测样本：约 1623 个英文字符 → 日志显示 649 tok
        val english = "a".repeat(1623)
        val newEst = TextChunker.estimateTokens(english)   // 1623/3.5 ≈ 463
        val oldEst = (english.length / 2.5f).toInt()       // 649

        assertTrue(
            "旧公式（$oldEst）确实比新估算（$newEst）高估",
            oldEst > newEst,
        )
        // 真实值约 400（日志 649 本身是旧公式算的，不是真实值）
        assertTrue(
            "英文估算误差应在 20% 以内，实际 $newEst vs 真实 ~400",
            kotlin.math.abs(newEst - 400) <= 400 * 0.20,
        )
    }

    @Test
    fun `同一段文本的新旧估算差距正好解释了显示假象`() {
        // 关键论证：新估算下，中→英的 token 数**不比英→中少**，
        // 所以「中译英 prefill 慢」不能归因于 token 数算错 —— 是旧公式把两边算反了。
        val zh485 = TextChunker.estimateTokens("中".repeat(485))        // ≈ 485
        val en1623 = TextChunker.estimateTokens("a".repeat(1623))       // ≈ 463

        // 中文 485 字 ≈ 485 tok vs 英文 1623 字符 ≈ 463 tok
        // → 中文 prompt 的 token 数其实**更多**（信息密度高）
        assertTrue(
            "中文 token 数($zh485) 应不少于英文($en1623)",
            zh485 >= en1623,
        )
        // 而旧公式给的是 zh=194 / en=649，完全颠倒 → 这才是 bug 的真身
        assertTrue(
            "旧公式下中英顺序被颠倒（zh ${(485 / 2.5f).toInt()} < en ${(1623 / 2.5f).toInt()}）",
            (485 / 2.5f).toInt() < (1623 / 2.5f).toInt(),
        )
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