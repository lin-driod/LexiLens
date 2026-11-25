package io.github.programfish.lexilens.core.ocr.geom

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 图像算子单测
 */
class ImageOpsTest {

    private fun p(x: Float, y: Float) = floatArrayOf(x, y)

    // ---------- 缩放 ----------

    @Test
    fun `最近邻缩放保持尺寸正确`() {
        val src = IntArray(4 * 4) { it }
        val out = ImageOps.resizeNearest(src, 4, 4, 2, 2)
        assertEquals(4, out.size)
        assertEquals(0, out[0])          // (0,0)
        assertEquals(2, out[1])          // (2,0)
    }

    @Test
    fun `双线性放大后角落颜色保持`() {
        val w = 2; val h = 2
        val src = intArrayOf(
            0x000000, 0xFFFFFF,
            0xFFFFFF, 0x000000,
        )
        val out = ImageOps.resizeBilinear(src, w, h, 4, 4)
        assertEquals(16, out.size)
        // 左上角应接近黑色
        val tl = out[0] and 0xFF
        assertTrue(tl < 100)
    }

    // ---------- 归一化 ----------

    @Test
    fun `det 输入张量尺寸与取值域正确`() {
        val w = 4; val h = 4
        val rgb = IntArray(w * h) { 0x808080 }   // 中灰
        val t = ImageOps.toDetInput(rgb, w, h)
        assertEquals(3 * w * h, t.size)
        // 0x80/255 ≈ 0.502，归一化后应在 [-1, 2] 之间
        for (v in t) {
            assertTrue("value $v out of range", v > -2f && v < 3f)
        }
    }

    @Test
    fun `rec 输入张量归一化到 -1 到 1`() {
        val w = 2; val h = 2
        val rgb = intArrayOf(0x000000, 0xFFFFFF, 0x808080, 0x404040)
        val t = ImageOps.toRecInput(rgb, w, h)
        assertEquals(12, t.size)
        // 黑色 -> -1，白色 -> 1
        assertEquals(-1f, t[0], 1e-3f)
        assertEquals(1f, t[1], 1e-3f)
    }

    @Test
    fun `通道顺序必须是 BGR_官方img_mode`() {
        // 纯红像素 0xFF0000（ARGB）：R=255, G=0, B=0
        // BGR 顺序下：通道0(B)=0 → -1，通道2(R)=255 → +1
        val w = 1; val h = 1
        val red = intArrayOf(0xFFFF0000.toInt())
        val t = ImageOps.toRecInput(red, w, h)
        assertEquals(3, t.size)
        assertEquals("通道0应为B", -1f, t[0], 1e-3f)      // B=0 → -1
        assertEquals("通道2应为R", 1f, t[2], 1e-3f)       // R=255 → +1

        // 纯蓝像素 0xFF0000FF：R=0, B=255
        val blue = intArrayOf(0xFF0000FF.toInt())
        val t2 = ImageOps.toRecInput(blue, w, h)
        assertEquals("通道0应为B", 1f, t2[0], 1e-3f)      // B=255 → +1
        assertEquals("通道2应为R", -1f, t2[2], 1e-3f)     // R=0 → -1
    }

    // ---------- 连通域 ----------

    @Test
    fun `单个连通块被识别`() {
        val w = 5; val h = 5
        val mask = ByteArray(w * h)
        // 中间 3x3 的块
        for (y in 1..3) for (x in 1..3) mask[y * w + x] = 1
        val comps = ImageOps.findComponents(mask, w, h, minPixels = 3)
        assertEquals(1, comps.size)
        assertEquals(1, comps[0].minX)
        assertEquals(3, comps[0].maxX)
    }

    @Test
    fun `两个分离的连通块被识别`() {
        val w = 10; val h = 5
        val mask = ByteArray(w * h)
        for (y in 0..2) for (x in 0..2) mask[y * w + x] = 1
        for (y in 0..2) for (x in 6..8) mask[y * w + x] = 1
        val comps = ImageOps.findComponents(mask, w, h, minPixels = 3)
        assertEquals(2, comps.size)
    }

    @Test
    fun `过小的块被过滤`() {
        val w = 5; val h = 5
        val mask = ByteArray(w * h)
        mask[0] = 1   // 单像素
        val comps = ImageOps.findComponents(mask, w, h, minPixels = 3)
        assertTrue(comps.isEmpty())
    }

    @Test
    fun `空图返回空列表`() {
        val comps = ImageOps.findComponents(ByteArray(100), 10, 10)
        assertTrue(comps.isEmpty())
    }

    // ---------- boxScoreFast ----------

    @Test
    fun `全 1 概率图得到 1`() {
        val w = 10; val h = 10
        val prob = FloatArray(w * h) { 1f }
        val box = listOf(p(2f, 2f), p(8f, 2f), p(8f, 8f), p(2f, 8f))
        val score = ImageOps.boxScoreFast(prob, w, h, box)
        assertEquals(1f, score, 1e-3f)
    }

    @Test
    fun `全 0 概率图得到 0`() {
        val w = 10; val h = 10
        val prob = FloatArray(w * h)
        val box = listOf(p(2f, 2f), p(8f, 2f), p(8f, 8f), p(2f, 8f))
        assertEquals(0f, ImageOps.boxScoreFast(prob, w, h, box), 1e-3f)
    }

    @Test
    fun `部分区域概率得到中间值`() {
        val w = 10; val h = 10
        val prob = FloatArray(w * h) { i -> if ((i % w) < 5) 1f else 0f }
        val box = listOf(p(3f, 3f), p(7f, 3f), p(7f, 7f), p(3f, 7f))
        val score = ImageOps.boxScoreFast(prob, w, h, box)
        // 左半 1 右半 0，框跨中间 → 约 0.5
        assertTrue("score=$score", score > 0.2f && score < 0.8f)
    }

    // ---------- unclip ----------

    @Test
    fun `unclip 外扩后面积变大`() {
        val box = listOf(p(0f, 0f), p(10f, 0f), p(10f, 10f), p(0f, 10f))
        val before = Geometry.area(box)
        val expanded = ImageOps.unclip(box, 2f)
        assertTrue(expanded != null)
        val after = Geometry.area(expanded!!)
        assertTrue("before=$before after=$after", after > before)
    }

    @Test
    fun `unclip 后仍是 4 点`() {
        val box = listOf(p(0f, 0f), p(10f, 0f), p(10f, 10f), p(0f, 10f))
        val expanded = ImageOps.unclip(box, 1f)
        assertEquals(4, expanded!!.size)
    }

    @Test
    fun `unclip 距离为 0 时基本不变`() {
        val box = listOf(p(0f, 0f), p(10f, 0f), p(10f, 10f), p(0f, 10f))
        val expanded = ImageOps.unclip(box, 0f)
        val a1 = Geometry.area(box)
        val a2 = Geometry.area(expanded!!)
        assertEquals(a1, a2, 1f)
    }
}