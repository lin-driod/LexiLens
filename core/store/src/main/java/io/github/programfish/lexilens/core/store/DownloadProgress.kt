package io.github.programfish.lexilens.core.store

/**
 * 下载进度。
 */
data class DownloadProgress(
    /** 当前正在下的文件（1-based 序号，共 totalFiles 个） */
    val fileIndex: Int = 0,
    val totalFiles: Int = 0,
    val fileName: String = "",
    /** 当前文件已下载字节 */
    val fileBytes: Long = 0,
    val fileSize: Long = 0,
    /** 整体已下载字节（跨文件累计） */
    val totalBytes: Long = 0,
    val totalSize: Long = 0,
    /** 当前使用的源 */
    val sourceName: String = "",
    /** 已失败的源（用于 UI 展示"已从 ModelScope 降级到 HF 镜像"） */
    val failedSources: List<String> = emptyList(),
) {
    val percent: Int
        get() = if (totalSize <= 0) 0
        else ((totalBytes * 100) / totalSize).toInt().coerceIn(0, 100)

    val speedText: String get() = ""
}

/** 下载/安装结果 */
sealed interface InstallResult {
    data class Success(val modelId: String) : InstallResult
    data class Failed(val modelId: String, val reason: String, val allSourceErrors: String = "") : InstallResult
    data object Cancelled : InstallResult
}
