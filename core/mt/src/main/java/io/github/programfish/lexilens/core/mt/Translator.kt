package io.github.programfish.lexilens.core.mt

import io.github.programfish.lexilens.core.model.LangPair
import io.github.programfish.lexilens.core.model.Translation

/**
 * 翻译引擎抽象 —— App 层只依赖这个接口
 */
interface Translator {

    val isReady: Boolean

    /** 加载模型（耗时，需后台线程） */
    suspend fun load()

    /**
     * 翻译
     * @param chunks 已经切好的文本块（见 TextChunker）
     * @param onPartial 流式回调：已完成的累积译文（每完成一块回调一次）
     */
    suspend fun translate(
        chunks: List<String>,
        pair: LangPair,
        onPartial: ((String) -> Unit)? = null,
    ): Translation

    fun release()
}