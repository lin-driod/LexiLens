package io.github.programfish.lexilens.core.store

import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * 模型存储布局。
 *
 * 关键设计：**全部落在 App 私有目录**，因此
 *  - 不需要任何存储权限（彻底摆脱验证 APK 时代 MANAGE_EXTERNAL_STORAGE 的痛苦）
 *  - 原生库（ONNX Runtime / llama.cpp）可以直接 open() 私有路径，不会被 SELinux 拦
 *  - 卸载 App 自动清理
 *
 * 目录结构：
 * ```
 * filesDir/models/
 *   ├── ocr-small/
 *   │     ├── det_inference.onnx
 *   │     ├── rec_inference.onnx
 *   │     └── .installed          ← 标记文件（含 json 元数据）
 *   ├── mt-hy2-1.25bit/
 *   │     ├── model.gguf
 *   │     └── .installed
 *   └── .download/                ← 下载中的 .part 文件
 * ```
 */
class ModelStorage(private val rootDir: File) {

    companion object {
        const val MARKER = ".installed"
        const val DOWNLOAD_DIR = ".download"
        /** 16KB 读取缓冲，SSD/闪存友好 */
        private const val BUF = 64 * 1024
    }

    private val downloadDir: File get() = File(rootDir, DOWNLOAD_DIR)

    // ---------------- 路径 ----------------

    /** 某模型的安装目录 */
    fun modelDir(modelId: String): File = File(rootDir, modelId)

    /** 某模型某文件的最终路径 */
    fun targetFile(modelId: String, fileSpec: FileSpec): File =
        File(modelDir(modelId), fileSpec.targetName)

    /** 下载临时文件（跨源续传时复用同一个 .part） */
    fun partFile(modelId: String, fileSpec: FileSpec): File {
        downloadDir.mkdirs()
        return File(downloadDir, "${modelId}__${fileSpec.targetName}.part")
    }

    // ---------------- 状态 ----------------

    /** 该模型是否已完整安装（标记文件存在 + 所有文件齐全） */
    fun isInstalled(spec: ModelSpec): Boolean {
        if (!File(modelDir(spec.id), MARKER).exists()) return false
        return spec.files.all { targetFile(spec.id, it).let { f -> f.exists() && f.length() == it.size } }
    }

    /** 已安装的模型 ID 列表（按目录扫描，容错处理目录被手动删的情况） */
    fun installedIds(catalog: Catalog): List<String> =
        catalog.all().filter { isInstalled(it) }.map { it.id }

    /** 已用磁盘空间（只算已安装的） */
    fun usedBytes(catalog: Catalog): Long =
        catalog.all().filter { isInstalled(it) }.sumOf { spec ->
            spec.files.sumOf { targetFile(spec.id, it).length() }
        }

    /** 写入安装标记 */
    fun markInstalled(spec: ModelSpec, extra: String = "") {
        val dir = modelDir(spec.id)
        dir.mkdirs()
        File(dir, MARKER).writeText(
            buildString {
                appendLine("id=${spec.id}")
                appendLine("installedAt=${System.currentTimeMillis()}")
                spec.files.forEach { appendLine("${it.role}=${it.targetName}:${it.size}") }
                if (extra.isNotBlank()) append(extra)
            }
        )
    }

    /** 删除模型（含残留 .part） */
    fun uninstall(spec: ModelSpec) {
        modelDir(spec.id).deleteRecursively()
        // 顺手清理该模型遗留的下载临时文件
        downloadDir.listFiles()
            ?.filter { it.name.startsWith("${spec.id}__") }
            ?.forEach { it.delete() }
    }

    // ---------------- 校验 ----------------

    /**
     * 计算文件 SHA256。
     *
     * 大文件（440MB）耗时约 1-2 秒（中端机），因此只在**下载完成后**调用一次。
     */
    fun sha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered(BUF).use { ins ->
            val buf = ByteArray(BUF)
            while (true) {
                val n = ins.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * 校验文件。
     * @return true = 通过（或清单未收录 sha256，此时只比较大小）
     */
    fun verify(file: File, spec: FileSpec, onWarn: (String) -> Unit = {}): Boolean {
        if (!file.exists()) return false
        if (file.length() != spec.size) {
            onWarn("大小不符：期望 ${spec.size}，实际 ${file.length()}")
            return false
        }
        if (spec.sha256.isBlank()) {
            onWarn("${spec.targetName} 清单未收录 sha256，仅校验大小")
            return true
        }
        val actual = sha256(file)
        if (!actual.equals(spec.sha256, ignoreCase = true)) {
            onWarn("SHA256 不符：期望 ${spec.sha256.take(16)}…，实际 ${actual.take(16)}…")
            return false
        }
        return true
    }

    /** 原子地把 .part 落到最终位置（同盘 rename，不会半途损坏） */
    @Throws(IOException::class)
    fun commit(part: File, target: File) {
        target.parentFile?.mkdirs()
        if (target.exists()) target.delete()
        if (!part.renameTo(target)) {
            // 跨文件系统 rename 失败时的兜底：复制后删源
            part.copyTo(target, overwrite = true)
            part.delete()
        }
    }
}