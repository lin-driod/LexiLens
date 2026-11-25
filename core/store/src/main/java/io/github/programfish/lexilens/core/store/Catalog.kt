package io.github.programfish.lexilens.core.store

import kotlinx.serialization.Serializable

/**
 * models.json 的领域模型。
 *
 * 设计要点：
 *  - 一个 ModelSpec = 一组文件（OCR 是 det+rec 两件，MT 是 gguf 一件）
 *  - 每个文件带多个下载源（SourceSpec），按数组顺序降级
 *  - sha256 是**跨源共用**的唯一值（已实测：ModelScope / 魔乐 / hf-mirror 同文件字节级一致）
 */
@Serializable
data class Catalog(
    val schemaVersion: Int = 1,
    val updatedAt: String = "",
    val ocr: List<ModelSpec> = emptyList(),
    val mt: List<ModelSpec> = emptyList(),
) {
    fun all(): List<ModelSpec> = ocr + mt
    fun byId(id: String): ModelSpec? = all().firstOrNull { it.id == id }
}

@Serializable
data class ModelSpec(
    val id: String,
    val name: String,
    val description: String = "",
    val recommended: Boolean = false,
    /** 建议最低内存（GB）。低于此值 UI 给警告，但不阻止安装 */
    val minRamGb: Int = 0,
    val files: List<FileSpec> = emptyList(),
) {
    /** 总字节数（用于进度条与磁盘预估） */
    val totalBytes: Long get() = files.sumOf { it.size }

    /** 是否需要 OCR 语义（det+rec 文件） */
    val isOcr: Boolean get() = files.any { it.role == "det" }
}

@Serializable
data class FileSpec(
    /** det / rec / model */
    val role: String,
    /** 安装后的固定文件名，如 det_inference.onnx —— 引擎按此名查找 */
    val targetName: String,
    val size: Long,
    /** 为空表示清单里尚未收录校验值，跳过校验（仅警告） */
    val sha256: String = "",
    val sources: List<SourceSpec> = emptyList(),
)

@Serializable
data class SourceSpec(
    /** modelscope / hfmirror / modelers / hf / **assets** */
    val type: String,
    val owner: String = "",
    val repo: String = "",
    val file: String = "",
    /**
     * ⚡ v36：`type="assets"` 时使用的内置资源名。
     *
     * 为什么需要这个：字典文件（字符表）体积小（27~75KB）、内容固定、
     * 和 App 版本强绑定 —— 放 assets 里随 APK 分发比走网络可靠得多，
     * 也不会因为源站限流而装不上。
     */
    val asset: String = "",
) {
    /** 人类可读的源名 */
    val displayName: String get() = when (type) {
        "modelscope" -> "ModelScope"
        "hfmirror" -> "HF 镜像"
        "modelers" -> "魔乐"
        "hf" -> "HuggingFace"
        "assets" -> "内置资源"
        else -> type
    }
}