package io.github.programfish.lexilens.core.store

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 存储层测试。全部用 TemporaryFolder，不碰真实设备。
 */
class ModelStorageTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var storage: ModelStorage
    private lateinit var root: File

    private val ocrSpec = ModelSpec(
        id = "ocr-test",
        name = "Test OCR",
        files = listOf(
            FileSpec("det", "det_inference.onnx", 100),
            FileSpec("rec", "rec_inference.onnx", 200),
        ),
    )

    @Before
    fun setUp() {
        root = tmp.newFolder("models")
        storage = ModelStorage(root)
    }

    // ---------------- 路径 ----------------

    @Test
    fun `modelDir 落在根目录下`() {
        assertEquals(File(root, "ocr-test"), storage.modelDir("ocr-test"))
    }

    @Test
    fun `targetFile 使用 targetName`() {
        val f = storage.targetFile("ocr-test", ocrSpec.files[0])
        assertEquals(File(File(root, "ocr-test"), "det_inference.onnx"), f)
    }

    @Test
    fun `partFile 落在 download 子目录且带模型前缀`() {
        val p = storage.partFile("ocr-test", ocrSpec.files[0])
        assertEquals(".download", p.parentFile!!.name)
        // 前缀必须带 modelId，避免不同模型的同名文件互相覆盖
        assertTrue(p.name.startsWith("ocr-test__"))
        assertTrue(p.name.endsWith(".part"))
    }

    // ---------------- 安装状态 ----------------

    @Test
    fun `未安装时 isInstalled 为 false`() {
        assertFalse(storage.isInstalled(ocrSpec))
    }

    @Test
    fun `文件齐全但缺标记文件时不算已安装`() {
        val dir = storage.modelDir("ocr-test")
        dir.mkdirs()
        ocrSpec.files.forEach {
            File(dir, it.targetName).writeBytes(ByteArray(it.size.toInt()))
        }
        // 没有 .installed 标记
        assertFalse(storage.isInstalled(ocrSpec))
    }

    @Test
    fun `标记加文件齐全时算已安装`() {
        val dir = storage.modelDir("ocr-test")
        dir.mkdirs()
        ocrSpec.files.forEach {
            File(dir, it.targetName).writeBytes(ByteArray(it.size.toInt()))
        }
        storage.markInstalled(ocrSpec)
        assertTrue(storage.isInstalled(ocrSpec))
    }

    @Test
    fun `文件大小不符时不算已安装`() {
        val dir = storage.modelDir("ocr-test")
        dir.mkdirs()
        // 故意写错大小
        File(dir, "det_inference.onnx").writeBytes(ByteArray(50))
        File(dir, "rec_inference.onnx").writeBytes(ByteArray(200))
        storage.markInstalled(ocrSpec)
        assertFalse(storage.isInstalled(ocrSpec))
    }

    @Test
    fun `installedIds 只返回完整安装的`() {
        val catalog = Catalog(ocr = listOf(ocrSpec))
        // 完整安装 ocr-test
        val dir = storage.modelDir("ocr-test")
        dir.mkdirs()
        ocrSpec.files.forEach { File(dir, it.targetName).writeBytes(ByteArray(it.size.toInt())) }
        storage.markInstalled(ocrSpec)

        assertEquals(listOf("ocr-test"), storage.installedIds(catalog))
    }

    @Test
    fun `markInstalled 写入元数据`() {
        storage.markInstalled(ocrSpec)
        val marker = File(storage.modelDir("ocr-test"), ModelStorage.MARKER)
        assertTrue(marker.exists())
        val text = marker.readText()
        assertTrue(text.contains("id=ocr-test"))
        assertTrue(text.contains("det=det_inference.onnx:100"))
    }

    // ---------------- 卸载 ----------------

    @Test
    fun `uninstall 删除目录`() {
        storage.markInstalled(ocrSpec)
        assertTrue(storage.modelDir("ocr-test").exists())

        storage.uninstall(ocrSpec)

        assertFalse(storage.modelDir("ocr-test").exists())
        assertFalse(storage.isInstalled(ocrSpec))
    }

    @Test
    fun `uninstall 清理遗留 part 文件`() {
        val part = storage.partFile("ocr-test", ocrSpec.files[0])
        part.writeBytes(ByteArray(10))
        assertTrue(part.exists())

        storage.uninstall(ocrSpec)

        assertFalse(part.exists())
    }

    @Test
    fun `uninstall 不误删其他模型的 part`() {
        val mine = storage.partFile("ocr-test", ocrSpec.files[0])
        val other = storage.partFile("ocr-other", ocrSpec.files[0])
        mine.writeBytes(ByteArray(10))
        other.writeBytes(ByteArray(10))

        storage.uninstall(ocrSpec)

        assertFalse(mine.exists())
        assertTrue("其他模型的 part 不该被删", other.exists())
    }

    // ---------------- 校验 ----------------

    @Test
    fun `sha256 对小文件正确`() {
        val f = tmp.newFile("a.txt")
        f.writeText("hello")
        // echo -n hello | sha256sum
        assertEquals(
            "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824",
            storage.sha256(f),
        )
    }

    @Test
    fun `verify 大小不符返回 false`() {
        val f = tmp.newFile("small.bin")
        f.writeBytes(ByteArray(50))
        val spec = FileSpec("det", "x", 100, "")
        var warned = false
        assertFalse(storage.verify(f, spec) { warned = true })
        assertTrue("应给出警告", warned)
    }

    @Test
    fun `verify sha256 不符返回 false`() {
        val f = tmp.newFile("data.bin")
        f.writeText("hello")
        val spec = FileSpec("det", "x", 5, "0".repeat(64))   // 错误的 sha
        assertFalse(storage.verify(f, spec))
    }

    @Test
    fun `verify sha256 匹配返回 true`() {
        val f = tmp.newFile("data2.bin")
        f.writeText("hello")
        val spec = FileSpec(
            "det", "x", 5,
            "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824",
        )
        assertTrue(storage.verify(f, spec))
    }

    @Test
    fun `verify 无 sha256 时只比对大小`() {
        val f = tmp.newFile("nodigest.bin")
        f.writeBytes(ByteArray(100))
        val spec = FileSpec("det", "x", 100, "")
        assertTrue(storage.verify(f, spec))
    }

    @Test
    fun `verify 文件不存在返回 false`() {
        assertFalse(storage.verify(File(root, "nope"), FileSpec("det", "x", 10, "")))
    }

    // ---------------- 原子落盘 ----------------

    @Test
    fun `commit 把 part 移到最终位置`() {
        val part = storage.partFile("ocr-test", ocrSpec.files[0])
        part.writeBytes(ByteArray(100))
        val target = storage.targetFile("ocr-test", ocrSpec.files[0])

        storage.commit(part, target)

        assertTrue(target.exists())
        assertEquals(100L, target.length())
        assertFalse("part 应被移走", part.exists())
    }

    @Test
    fun `commit 覆盖已存在的目标文件`() {
        val target = storage.targetFile("ocr-test", ocrSpec.files[0])
        target.parentFile!!.mkdirs()
        target.writeBytes(ByteArray(10))      // 旧的坏文件

        val part = storage.partFile("ocr-test", ocrSpec.files[0])
        part.writeBytes(ByteArray(100))       // 新的好的

        storage.commit(part, target)

        assertEquals(100L, target.length())
    }

    // ---------------- 空间统计 ----------------

    @Test
    fun `usedBytes 只统计完整安装的模型`() {
        val catalog = Catalog(ocr = listOf(ocrSpec))
        // 未装 → 0
        assertEquals(0L, storage.usedBytes(catalog))

        // 装好后
        val dir = storage.modelDir("ocr-test")
        dir.mkdirs()
        ocrSpec.files.forEach { File(dir, it.targetName).writeBytes(ByteArray(it.size.toInt())) }
        storage.markInstalled(ocrSpec)

        assertEquals(300L, storage.usedBytes(catalog))
    }
}