package io.github.programfish.lexilens.core.ocr

import android.graphics.Bitmap
import io.github.programfish.lexilens.core.model.OcrResult

/**
 * OCR 引擎抽象 —— App 层只依赖这个接口，不关心底层是 ONNX 还是别的
 */
interface OcrEngine {

    /** 引擎是否已加载就绪 */
    val isReady: Boolean

    /** 加载模型（耗时操作，应在后台线程） */
    suspend fun load()

    /** 识别整张图 */
    suspend fun recognize(bitmap: Bitmap): OcrResult

    /** 释放资源 */
    fun release()
}