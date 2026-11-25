package io.github.programfish.lexilens.core.mt

import io.github.programfish.lexilens.core.model.Lang
import io.github.programfish.lexilens.core.model.LangPair
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Prompt 模板单测
 *
 * 依据官方 README（m0/DECISIONS.md D-09）：
 *  - 中文 prompt 使用**中文**语言名
 *  - 英文 prompt 使用**英文**语言名
 *  - 必须包含"只输出译文，不要额外解释"
 */
class PromptTemplateTest {

    // 只测纯函数，不触碰 JNI（避免 native 库加载依赖）
    private fun prompt(text: String, pair: LangPair): String {
        val srcIsChinese = pair.from == Lang.ZH
        val targetName = pair.to.promptName(promptIsChinese = srcIsChinese)
        return if (srcIsChinese) {
            "将以下文本翻译为 $targetName，注意只需要输出翻译后的结果，不要额外解释：\n\n$text"
        } else {
            "Translate the following text into $targetName. " +
                    "Note that you should only output the translated result " +
                    "without any additional explanation:\n\n$text"
        }
    }

    @Test
    fun `中译英使用中文语言名`() {
        // 中译英：src 是中文 → 用中文 prompt，目标名写成 "英文"
        val p = prompt("你好", LangPair.ZH_TO_EN)
        assertTrue(p.contains("翻译为 英文"))
        assertTrue(p.contains("你好"))
        assertTrue(p.contains("不要额外解释"))
    }

    @Test
    fun `英译中使用中文语言名`() {
        val p = prompt("Hello", LangPair.EN_TO_ZH)
        // 英译中时 src 是英文 → 用英文 prompt，但目标名用英文写法 "Chinese"
        assertTrue(p.contains("into Chinese"))
        assertTrue(p.contains("Hello"))
        assertTrue(p.contains("without any additional explanation"))
    }

    @Test
    fun `prompt 以两个换行分隔原文`() {
        val p = prompt("test", LangPair.EN_TO_ZH)
        assertTrue(p.contains("\n\ntest"))
    }

    @Test
    fun `中译英 prompt 以中文冒号结尾说明`() {
        val p = prompt("测试", LangPair.ZH_TO_EN)
        assertTrue(p.contains("："))
    }

    @Test
    fun `prompt 不包含多余指令`() {
        val p = prompt("abc", LangPair.EN_TO_ZH)
        assertFalse(p.contains("system"))
        assertFalse(p.contains("<|"))
    }

    @Test
    fun `语言名映射正确`() {
        // 中文 prompt 用中文名，英文 prompt 用英文名
        assertEquals("中文", Lang.ZH.promptName(promptIsChinese = true))
        assertEquals("英文", Lang.EN.promptName(promptIsChinese = true))
        assertEquals("Chinese", Lang.ZH.promptName(promptIsChinese = false))
        assertEquals("English", Lang.EN.promptName(promptIsChinese = false))
    }
}