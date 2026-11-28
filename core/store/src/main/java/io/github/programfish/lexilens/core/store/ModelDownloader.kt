package io.github.programfish.lexilens.core.store

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * 模型下载器。
 *
 * 核心策略（详见 m1/E-STORE-调研.md 第五节）：
 *  1. **源降级**：按 FileSpec.sources 顺序尝试，任一源成功即止
 *  2. **断点续传**：用 `.part` 临时文件 + HTTP Range（三源实测均支持 206）
 *  3. **跨源续传前校验**：不同源的 Content-Length 若与清单 size 不符，丢弃已有 .part 重下
 *  4. **下载后 SHA256**：不匹配则删文件并换下一个源
 *  5. **原子落盘**：.part → rename 到最终位置
 */
class ModelDownloader(
    private val storage: ModelStorage,
    private val client: OkHttpClient = defaultClient(),
    /**
     * ⚡ v36：读取 APK 内置资源（assets）的回调。
     *
     * 为什么需要：字典文件（字符表）随 APK 分发，不走网络。
     *  27KB/75KB 的小文件走三源下载既浪费流量又增加失败面。
     *
     * core 模块不能依赖 Android Context，所以由 app 层注入一个
     * `(name: String) -> ByteArray` 的读取器。
     * 为 null 时说明没接（例如单测环境），此时 assets 源会被跳过并报错。
     */
    private val assetReader: ((String) -> ByteArray)? = null,
) {

    companion object {
        private const val BUF = 64 * 1024
        /** 单次连接读取超时（秒）——大文件慢速网络要放宽 */
        private const val READ_TIMEOUT = 120L
        private const val CONNECT_TIMEOUT = 20L

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(CONNECT_TIMEOUT, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(READ_TIMEOUT, java.util.concurrent.TimeUnit.SECONDS)
            .writeTimeout(READ_TIMEOUT, java.util.concurrent.TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }

    /**
     * 下载并安装一个模型（含全部文件）。
     *
     * @param onProgress 进度回调（在 IO 线程调用，UI 侧需切主线程）
     * @param onLog      日志回调（降级、重试等事件）
     */
    suspend fun install(
        spec: ModelSpec,
        onProgress: (DownloadProgress) -> Unit = {},
        onLog: (String) -> Unit = {},
    ): InstallResult = withContext(Dispatchers.IO) {
        val totalSize = spec.totalBytes
        var doneBytes = 0L
        val failedSources = mutableListOf<String>()

        try {
            spec.files.forEachIndexed { idx, fileSpec ->
                currentCoroutineContext().ensureActive()

                onLog("【${idx + 1}/${spec.files.size}】${fileSpec.targetName}（${fmt(fileSpec.size)}）")
                val result = downloadOneFile(spec, fileSpec, idx, spec.files.size, doneBytes, totalSize, failedSources, onProgress, onLog)
                if (result !is FileOk) {
                    // ⚡ v1.8.0：去掉多余的 else 分支。
                    // `FileResult` 只有 FileOk / FileFail 两个子类型，
                    // 上面的 `!is FileOk` 已排除 FileOk，所以 `when` 是穷尽的。
                    // 写 else 反而会掩盖「未来新增子类型」的编译期提醒。
                    val reason = when (result) {
                        is FileFail -> result.reason
                    }
                    return@withContext InstallResult.Failed(
                        spec.id, reason,
                        failedSources.joinToString(" | "),
                    )
                }
                doneBytes += fileSpec.size
            }

            storage.markInstalled(spec)
            onLog("✅ ${spec.name} 安装完成，共 ${fmt(spec.totalBytes)}")
            InstallResult.Success(spec.id)
        } catch (e: CancellationException) {
            onLog("下载已取消")
            InstallResult.Cancelled
        } catch (e: Throwable) {
            onLog("安装异常：${e.javaClass.simpleName}: ${e.message}")
            InstallResult.Failed(spec.id, e.message ?: "未知异常", failedSources.joinToString(" | "))
        }
    }

    // ---------------- 单文件下载 ----------------

    private sealed interface FileResult
    private data object FileOk : FileResult
    private data class FileFail(val reason: String) : FileResult

    private suspend fun downloadOneFile(
        model: ModelSpec,
        file: FileSpec,
        fileIndex: Int,
        totalFiles: Int,
        doneBefore: Long,
        totalSize: Long,
        failedSources: MutableList<String>,
        onProgress: (DownloadProgress) -> Unit,
        onLog: (String) -> Unit,
    ): FileResult {
        val part = storage.partFile(model.id, file)
        val target = storage.targetFile(model.id, file)

        // 已存在且校验通过 → 跳过（幂等，支持重入）
        if (target.exists() && storage.verify(target, file, onLog)) {
            onLog("  已存在且校验通过，跳过")
            onProgress(
                DownloadProgress(
                    fileIndex = fileIndex + 1, totalFiles = totalFiles,
                    fileName = file.targetName, fileBytes = file.size, fileSize = file.size,
                    totalBytes = doneBefore + file.size, totalSize = totalSize,
                    sourceName = "本地", failedSources = failedSources.toList(),
                )
            )
            return FileOk
        }
        if (target.exists()) {
            onLog("  已有文件校验失败，删除重下")
            target.delete()
        }

        val allErrors = mutableListOf<String>()

        for (src in file.sources) {
            currentCoroutineContext().ensureActive()

            // ⚡ v36：内置资源（assets）不走网络 —— 直接从 APK 复制。
            //   典型用途：OCR 档位配套的字典文件（字符表）。
            if (src.type == "assets") {
                onLog("  → 从内置资源复制 ${src.asset}")
                try {
                    val reader = assetReader ?: error("当前环境未接入 assets 读取器")
                    val bytes = reader(src.asset)
                    if (bytes.size.toLong() != file.size) {
                        onLog("  ⚠ 内置资源大小 ${bytes.size} 与清单 ${file.size} 不符")
                    }
                    part.parentFile?.mkdirs()
                    part.writeBytes(bytes)
                    val ok = storage.verify(part, file) { warn -> onLog("  ⚠ $warn") }
                    if (!ok) {
                        part.delete()
                        allErrors += "内置资源: 校验失败"
                        failedSources += "内置资源(校验失败)"
                        continue
                    }
                    storage.commit(part, target)
                    onLog("  ✓ 内置资源 完成")
                    return FileOk
                } catch (e: Throwable) {
                    val msg = "内置资源: ${e.javaClass.simpleName}: ${e.message}"
                    onLog("  ✗ $msg")
                    allErrors += msg
                    failedSources += "内置资源"
                    continue
                }
            }

            val url = SourceUrls.downloadUrl(src) ?: run {
                allErrors += "${src.displayName}: 未知源类型"
                continue
            }

            onLog("  → 尝试 ${src.displayName}")
            try {
                // 续传前核对：已有 .part 的字节数必须小于目标大小
                var startPos = if (part.exists()) part.length() else 0L
                if (startPos > file.size) {
                    onLog("  .part 超出预期大小，重新开始")
                    part.delete()
                    startPos = 0
                }

                fetchToFile(url, part, startPos, file.size, src.displayName, failedSources) { bytes ->
                    onProgress(
                        DownloadProgress(
                            fileIndex = fileIndex + 1, totalFiles = totalFiles,
                            fileName = file.targetName,
                            fileBytes = bytes, fileSize = file.size,
                            totalBytes = doneBefore + bytes, totalSize = totalSize,
                            sourceName = src.displayName,
                            failedSources = failedSources.toList(),
                        )
                    )
                }

                // 完整性校验（大小 + SHA256）
                //
                // ⚡ v29【重要 bug 修复】原来的写法：
                //     var ok = true
                //     val verified = storage.verify(part, file) { warn -> onLog("  ⚠ $warn"); ok = false }
                //     if (!verified || !ok) { 判失败 }
                //
                // 问题：`onWarn` 一被调用就把 ok 置 false，但 warn 只是**提示**！
                //   典型触发：清单里 sha256 为空时，verify() 会 warn("清单未收录 sha256，仅校验大小")
                //   然后 return true（大小一致，校验通过）。
                //   但 ok 已经被打成 false → 判定"校验失败" → 每个源都失败
                //   → 用户看到的就是"所有下载源都不可用"。
                //
                //   受影响的：mt-hy2-q4km / q6k / q8（这三个 sha256 都是空的）
                //
                // 修复：warn 只作提示，判失败**只看 verify() 的返回值**。
                var softWarnings = 0
                val verified = storage.verify(part, file) { warn ->
                    onLog("  ⚠ $warn")
                    softWarnings++        // 记录但不影响判定
                }
                if (!verified) {
                    onLog("  校验失败，丢弃并从下一源重试")
                    part.delete()
                    allErrors += "${src.displayName}: 校验失败"
                    failedSources += "${src.displayName}(校验失败)"
                    continue
                }

                storage.commit(part, target)
                onLog("  ✓ ${src.displayName} 完成")
                return FileOk
            } catch (e: CancellationException) {
                throw e   // 取消要立刻向上传播，不能吞掉
            } catch (e: Throwable) {
                val msg = "${src.displayName}: ${e.javaClass.simpleName}: ${e.message}"
                onLog("  ✗ $msg")
                allErrors += msg
                failedSources += src.displayName
                // 关键：网络中断保留 .part，下一源可续传（若 size 一致）
            }
        }

        return FileFail(
            if (allErrors.isEmpty()) "该文件未配置任何下载源"
            else "全部下载源失败：\n" + allErrors.joinToString("\n")
        )
    }

    /**
     * 真实 HTTP 拉取，写入 .part（支持 Range 续传）。
     *
     * @param onBytes 已累计字节回调（含续传起点）
     */
    private suspend fun fetchToFile(
        url: String,
        part: File,
        startPos: Long,
        expectSize: Long,
        sourceName: String,
        failedSources: List<String>,
        onBytes: (Long) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val reqBuilder = Request.Builder().url(url).get()
        // UA 必须带：部分源（ModelScope）对空 UA 会拒绝
        reqBuilder.header("User-Agent", "Lexilens/0.1 (+https://github.com/programfish/lexilens)")
        reqBuilder.header("Accept", "*/*")
        if (startPos > 0) {
            reqBuilder.header("Range", "bytes=$startPos-")
        }

        client.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful && resp.code != 206) {
                throw IOException("HTTP ${resp.code} ${resp.message}")
            }

            // 关键：如果服务器忽略了 Range（返回 200 而非 206），必须弃掉已有 .part 重写
            val body = resp.body ?: throw IOException("响应体为空")
            val serverLen = body.contentLength()
            val actualStart: Long = when {
                resp.code == 206 -> startPos
                startPos > 0L -> {
                    // 服务器不支持续传，从头来
                    0L
                }
                else -> 0L
            }

            // Content-Length 校验（防 CDN 回源不一致）
            val expectedRemaining = expectSize - actualStart
            if (serverLen > 0 && serverLen != expectedRemaining) {
                throw IOException("长度不符：期望剩余 $expectedRemaining，服务器 ${serverLen}（源内容可能不一致）")
            }

            val raf = RandomAccessFile(part, "rw")
            try {
                raf.seek(actualStart)
                if (actualStart == 0L) raf.setLength(0)

                var written = actualStart
                val buf = ByteArray(BUF)
                var lastReport = 0L
                body.byteStream().use { ins ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = ins.read(buf)
                        if (n <= 0) break
                        raf.write(buf, 0, n)
                        written += n

                        // 限流回调：每 512KB 一次，避免 UI 刷爆
                        if (written - lastReport >= 512 * 1024 || written == expectSize) {
                            lastReport = written
                            onBytes(written)
                        }
                    }
                }
                if (written < expectSize) {
                    throw IOException("提前结束：已写 $written / $expectSize")
                }
                onBytes(written)   // 收尾一定报一次 100%
            } finally {
                raf.close()
            }
        }
    }

    // ---------------- 工具 ----------------

    private fun fmt(bytes: Long): String = when {
        bytes >= 1L * 1024 * 1024 * 1024 -> "%.2f GB".format(bytes / 1073741824.0)
        bytes >= 1L * 1024 * 1024 -> "%.1f MB".format(bytes / 1048576.0)
        bytes >= 1024 -> "%.0f KB".format(bytes / 1024.0)
        else -> "$bytes B"
    }
}