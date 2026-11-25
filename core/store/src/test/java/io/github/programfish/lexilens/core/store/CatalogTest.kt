package io.github.programfish.lexilens.core.store

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 清单解析与 URL 构造测试。
 *
 * 这些用例锁死**实测过的 URL 格式**，防止后续手滑改错。
 */
class CatalogTest {

    // ---------------- 清单结构 ----------------

    @Test
    fun `内置清单可解析且有 2 个 OCR 档位`() {
        val catalog = CatalogLoader.fromJson(ASSET)
        assertEquals(2, catalog.ocr.size)
        assertTrue(catalog.ocr.any { it.id == "ocr-small" && it.recommended })
        assertTrue(catalog.ocr.any { it.id == "ocr-tiny" })
    }

    @Test
    fun `内置清单有 4 个翻译档位`() {
        val catalog = CatalogLoader.fromJson(ASSET)
        assertEquals(4, catalog.mt.size)
        // 默认推荐必须是 1.25bit
        val rec = catalog.mt.first { it.recommended }
        assertEquals("mt-hy2-1.25bit", rec.id)
        assertEquals(461_860_800L, rec.totalBytes)
    }

    @Test
    fun `OCR 档位被识别为 OCR 语义`() {
        val catalog = CatalogLoader.fromJson(ASSET)
        catalog.ocr.forEach { assertTrue("${it.id} 应为 OCR", it.isOcr) }
        catalog.mt.forEach { assertTrue("${it.id} 不应为 OCR", !it.isOcr) }
    }

    @Test
    fun `OCR 每档都是 det 加 rec 加 dict 三个文件`() {
        // ⚡ v36：新增 dict 文件 —— 每个 OCR 档位的字符集不同，
        //   字典必须跟着档位走（small 18708 行 / tiny 6904 行），
        //   用错字典会导致 CTC 查表整体错位 → 满屏乱码。
        val catalog = CatalogLoader.fromJson(ASSET)
        catalog.ocr.forEach { spec ->
            assertEquals(3, spec.files.size)
            assertEquals("det", spec.files[0].role)
            assertEquals("rec", spec.files[1].role)
            assertEquals("dict", spec.files[2].role)
            // 字典必须是名称固定的 dict.txt（引擎按此名查找）
            assertEquals("dict.txt", spec.files[2].targetName)
        }
    }

    @Test
    fun `翻译模型每档只有一个 gguf`() {
        val catalog = CatalogLoader.fromJson(ASSET)
        catalog.mt.forEach { spec ->
            assertEquals(1, spec.files.size)
            assertEquals("model", spec.files[0].role)
            assertEquals("model.gguf", spec.files[0].targetName)
        }
    }

    @Test
    fun `known sha256 长度都是 64`() {
        val catalog = CatalogLoader.fromJson(ASSET)
        val known = catalog.all().flatMap { it.files }.filter { it.sha256.isNotBlank() }
        // ⚡ v30：MT 三个量化档（Q4_K_M/Q6_K/Q8_0）的 sha256 已从 hf-mirror 的
        //   LFS oid 补齐，因此**全部 8 个文件**都有 sha256：
        //   small det/rec + tiny det/rec + 1.25bit + q4km + q6k + q8 = 8
        assertEquals(8, known.size)
        known.forEach {
            assertEquals("${it.targetName} sha256 长度", 64, it.sha256.length)
            // 顺带断言是合法 hex
            assertTrue(
                "${it.targetName} sha256 应为十六进制",
                it.sha256.all { c -> c in "0123456789abcdefABCDEF" },
            )
        }
    }

    @Test
    fun `所有模型 sha256 均已收录`() {
        val catalog = CatalogLoader.fromJson(ASSET)
        // ⚡ v30：清单必须完整 —— 缺 sha256 会让下载器只能校验大小，
        //   而且早前的一个 bug（onWarn 误判）正是被"空 sha256"触发的。
        //   现在约定：网络中下载的文件必须都有 sha256。
        //
        // ⚡ v36：**dict 例外** —— 字典是 APK 内置资源（assets），
        //   随版本固定分发，不存在"下载被篡改"的风险，
        //   而它的内容与模型版本强绑定（不入公共仓库），所以不校验 sha256。
        catalog.all().forEach { spec ->
            spec.files.forEach { f ->
                if (f.role == "dict") {
                    // 内置资源必须有 asset 名
                    assertTrue(
                        "${spec.id}/${f.targetName} 是内置资源但没写 asset 名",
                        f.sources.any { it.type == "assets" && it.asset.isNotBlank() },
                    )
                } else {
                    assertTrue(
                        "${spec.id}/${f.targetName} 缺少 sha256",
                        f.sha256.isNotBlank(),
                    )
                }
            }
        }
    }

    // ---------------- URL 构造（核心！） ----------------

    @Test
    fun `ModelScope URL 格式正确`() {
        val src = SourceSpec("modelscope", "PaddlePaddle", "PP-OCRv6_small_det_onnx", "inference.onnx")
        assertEquals(
            "https://www.modelscope.cn/api/v1/models/PaddlePaddle/PP-OCRv6_small_det_onnx/repo" +
                    "?Revision=master&FilePath=inference.onnx",
            SourceUrls.downloadUrl(src),
        )
    }

    @Test
    fun `hf-mirror URL 格式正确`() {
        val src = SourceSpec("hfmirror", "tencent", "Hy-MT2-1.8B-1.25Bit-GGUF", "Hy-MT2-1.8B-1.25Bit.gguf")
        assertEquals(
            "https://hf-mirror.com/tencent/Hy-MT2-1.8B-1.25Bit-GGUF/resolve/main/Hy-MT2-1.8B-1.25Bit.gguf",
            SourceUrls.downloadUrl(src),
        )
    }

    @Test
    fun `魔乐 URL 格式正确（含固定 media 段）`() {
        val src = SourceSpec("modelers", "PaddlePaddle", "PP-OCRv6_tiny_det_onnx", "inference.onnx")
        assertEquals(
            "https://modelers.cn/coderepo/web/v1/file/PaddlePaddle/PP-OCRv6_tiny_det_onnx/main/media/inference.onnx",
            SourceUrls.downloadUrl(src),
        )
    }

    @Test
    fun `HF 官方 URL 格式正确`() {
        val src = SourceSpec("hf", "tencent", "Hy-MT2-1.8B-GGUF", "Hy-MT2-1.8B-Q4_K_M.gguf")
        assertEquals(
            "https://huggingface.co/tencent/Hy-MT2-1.8B-GGUF/resolve/main/Hy-MT2-1.8B-Q4_K_M.gguf",
            SourceUrls.downloadUrl(src),
        )
    }

    @Test
    fun `未知源类型返回 null`() {
        assertNull(SourceUrls.downloadUrl(SourceSpec("unknown", "a", "b", "c")))
    }

    @Test
    fun `文件名含空格时百分号编码`() {
        val src = SourceSpec("hfmirror", "o", "r", "my model.gguf")
        assertTrue(SourceUrls.downloadUrl(src)!!.endsWith("my%20model.gguf"))
    }

    @Test
    fun `源显示名可读`() {
        assertEquals("ModelScope", SourceSpec("modelscope", "a", "b", "c").displayName)
        assertEquals("HF 镜像", SourceSpec("hfmirror", "a", "b", "c").displayName)
        assertEquals("魔乐", SourceSpec("modelers", "a", "b", "c").displayName)
        assertEquals("HuggingFace", SourceSpec("hf", "a", "b", "c").displayName)
    }

    // ---------------- 降级链路设计约束 ----------------

    @Test
    fun `1_25bit 只有 hfmirror 一个源`() {
        val catalog = CatalogLoader.fromJson(ASSET)
        val f = catalog.byId("mt-hy2-1.25bit")!!.files[0]
        assertEquals(1, f.sources.size)
        assertEquals("hfmirror", f.sources[0].type)
    }

    @Test
    fun `OCR small 有两个源可降级`() {
        val catalog = CatalogLoader.fromJson(ASSET)
        val det = catalog.byId("ocr-small")!!.files[0]
        assertEquals(2, det.sources.size)
        // 第一优先必须是 ModelScope（用户定的优先级）
        assertEquals("modelscope", det.sources[0].type)
        assertEquals("modelers", det.sources[1].type)
    }

    @Test
    fun `Q4KM 有两个源且第一是 ModelScope`() {
        val catalog = CatalogLoader.fromJson(ASSET)
        val f = catalog.byId("mt-hy2-q4km")!!.files[0]
        assertEquals(2, f.sources.size)
        assertEquals("modelscope", f.sources[0].type)
        assertEquals("hfmirror", f.sources[1].type)
    }

    @Test
    fun `byId 能找到所有模型`() {
        val catalog = CatalogLoader.fromJson(ASSET)
        catalog.all().forEach {
            assertNotNull("找不到 ${it.id}", catalog.byId(it.id))
        }
        assertNull(catalog.byId("nonexistent"))
    }

    @Test
    fun `minRamGb 已设置`() {
        val catalog = CatalogLoader.fromJson(ASSET)
        assertEquals(6, catalog.byId("mt-hy2-1.25bit")!!.minRamGb)
        assertEquals(12, catalog.byId("mt-hy2-q8")!!.minRamGb)
    }

    companion object {
        /** 直接从 assets 读，测试时用类加载器路径 */
        val ASSET: String by lazy {
            CatalogTest::class.java.classLoader!!
                .getResourceAsStream("models.json")!!
                .readBytes().decodeToString()
        }
    }
}