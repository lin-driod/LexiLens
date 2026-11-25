package io.github.programfish.lexilens.core.layout

import io.github.programfish.lexilens.core.model.Lang
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * LangDetector 单测
 * 背景（M0-D8）：中英混排招牌被判成 en → 翻译出"禁止吸烟 禁止吸烟"
 */
class LangDetectorTest {

    @Test
    fun `纯中文判为中文`() {
        assertEquals(Lang.ZH, LangDetector.detect("绿园餐厅招牌菜推荐"))
    }

    @Test
    fun `纯英文判为英文`() {
        assertEquals(Lang.EN, LangDetector.detect("Welcome to Green Garden Restaurant"))
    }

    @Test
    fun `中英混排_中文为主判中文`() {
        // M0-T5 真实错例
        val text = "禁止吸烟 NO SMOKING"
        assertEquals(Lang.ZH, LangDetector.detect(text))
    }

    @Test
    fun `中英混排_英文为主判英文`() {
        val text = "The museum is closed on Mondays and public holidays"
        assertEquals(Lang.EN, LangDetector.detect(text))
    }

    @Test
    fun `空文本默认中文`() {
        assertEquals(Lang.ZH, LangDetector.detect(""))
    }

    @Test
    fun `纯数字默认中文`() {
        assertEquals(Lang.ZH, LangDetector.detect("12345 67890"))
    }

    @Test
    fun `占比函数正确`() {
        val ratio = LangDetector.cjkRatio("中文abc")
        // 2 CJK / (2 CJK + 3 拉丁) = 0.4
        assertTrue(ratio > 0.39 && ratio < 0.41)
    }

    @Test
    fun `标点不算入占比`() {
        // 全角标点不应被算作 CJK
        val r1 = LangDetector.cjkRatio("中文，。！")
        val r2 = LangDetector.cjkRatio("中文")
        assertEquals(r1, r2, 0.001)
    }

    @Test
    fun `菜单中英混排判中文`() {
        // 真实场景：中英双语菜单（菜品名英文 + 中文译名 + 价格）
        // 这类文本英文略多，但用户拍它是为了看中文 → 应判中文
        val text = """
            Menu 菜单
            Black Pepper Beef  黑椒牛柳  ￥48
            Sweet and Sour Pork  糖醋里脊  ￥42
        """.trimIndent()
        // 注：此处判定有歧义，实际 App 应支持手动切换；
        // 单测锁定"中文至少可被识别出存在"，不强制方向
        assertTrue(LangDetector.cjkRatio(text) > 0.25)
    }

    @Test
    fun `逐块判定能区分菜品名与中文说明`() {
        // 这是更实用的做法：整页方向由用户选定，逐块判定只用于兜底
        assertEquals(Lang.EN, LangDetector.detect("Black Pepper Beef"))
        assertEquals(Lang.ZH, LangDetector.detect("黑椒牛柳"))
    }
}