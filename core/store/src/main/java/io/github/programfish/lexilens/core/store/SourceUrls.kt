package io.github.programfish.lexilens.core.store

/**
 * 各下载源的 URL 构造。
 *
 * ⚠️ 全部经过实测（见 m1/E-STORE-调研.md），不要凭记忆修改：
 *  - ModelScope：`/api/v1/models/{owner}/{repo}/repo?Revision=master&FilePath={file}`
 *  - hf-mirror ：`/{owner}/{repo}/resolve/main/{file}`（注意 owner 是小写 `tencent`）
 *  - 魔乐      ：`/coderepo/web/v1/file/{owner}/{repo}/main/media/{file}`（路径里的 media 是固定段）
 *  - HF 官方   ：`https://huggingface.co/{owner}/{repo}/resolve/main/{file}`
 *
 * 三源均支持 HTTP Range（实测 206），因此断点续传可用。
 */
object SourceUrls {

    private const val MODEL_SCOPE = "https://www.modelscope.cn"
    private const val HF_MIRROR = "https://hf-mirror.com"
    private const val MODELERS = "https://modelers.cn"
    private const val HF_OFFICIAL = "https://huggingface.co"

    /** 构造真实下载 URL；未知类型返回 null（调用方应跳过该源） */
    fun downloadUrl(src: SourceSpec): String? = when (src.type) {
        "modelscope" ->
            "$MODEL_SCOPE/api/v1/models/${src.owner}/${src.repo}/repo" +
                    "?Revision=master&FilePath=${encode(src.file)}"

        "hfmirror" ->
            "$HF_MIRROR/${src.owner}/${src.repo}/resolve/main/${encode(src.file)}"

        "modelers" ->
            "$MODELERS/coderepo/web/v1/file/${src.owner}/${src.repo}/main/media/${encode(src.file)}"

        "hf" ->
            "$HF_OFFICIAL/${src.owner}/${src.repo}/resolve/main/${encode(src.file)}"

        else -> null
    }

    /** 文件路径里的空格/中文需要百分号编码（文件名本身通常安全，但留个保险） */
    private fun encode(raw: String): String =
        raw.replace(" ", "%20")
}