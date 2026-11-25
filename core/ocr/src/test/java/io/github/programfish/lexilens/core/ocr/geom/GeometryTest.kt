package io.github.programfish.lexilens.core.ocr.geom

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 几何运算单测 —— 与 OpenCV 行为对齐验证
 */
class GeometryTest {

    private fun p(x: Float, y: Float) = floatArrayOf(x, y)

    // ---------- 面积 / 周长 ----------

    @Test
    fun `矩形面积正确`() {
        val rect = listOf(p(0f, 0f), p(10f, 0f), p(10f, 5f), p(0f, 5f))
        assertEquals(50f, Geometry.area(rect), 1e-3f)
    }

    @Test
    fun `矩形周长正确`() {
        val rect = listOf(p(0f, 0f), p(10f, 0f), p(10f, 5f), p(0f, 5f))
        assertEquals(30f, Geometry.perimeter(rect), 1e-3f)
    }

    // ---------- 最小外接矩形 ----------

    @Test
    fun `轴对齐矩形_minAreaRect 尺寸正确`() {
        val pts = buildList {
            for (x in 0..10) for (y in 0..5) add(p(x.toFloat(), y.toFloat()))
        }
        val rect = Geometry.minAreaRect(pts)
        assertNotNull(rect)
        rect!!
        val w = maxOf(rect.width, rect.height)
        val h = minOf(rect.width, rect.height)
        assertEquals(10f, w, 1.0f)
        assertEquals(5f, h, 1.0f)
    }

    @Test
    fun `旋转矩形_面积接近理论值`() {
        // 一个 45 度旋转的 10x6 矩形
        val pts = mutableListOf<FloatArray>()
        val cx = 50f; val cy = 50f
        val cos = kotlin.math.cos(Math.PI / 4).toFloat()
        val sin = kotlin.math.sin(Math.PI / 4).toFloat()
        for (x in 0..10) for (y in 0..6) {
            val fx = x - 5f
            val fy = y - 3f
            pts.add(p(cx + fx * cos - fy * sin, cy + fx * sin + fy * cos))
        }
        val rect = Geometry.minAreaRect(pts)
        assertNotNull(rect)
        val area = Geometry.area(rect!!.boxPoints())
        // 理论面积 10*6 = 60
        assertEquals(60f, area, 8f)
    }

    @Test
    fun `boxPoints 返回 4 个点`() {
        val pts = listOf(p(0f, 0f), p(10f, 0f), p(10f, 5f), p(0f, 5f))
        val rect = Geometry.minAreaRect(pts)
        assertNotNull(rect)
        assertEquals(4, rect!!.boxPoints().size)
    }

    // ---------- 凸包 ----------

    @Test
    fun `凸包去掉内部点`() {
        val pts = listOf(
            p(0f, 0f), p(10f, 0f), p(10f, 10f), p(0f, 10f),   // 四角
            p(5f, 5f), p(3f, 4f),                              // 内部点
        )
        val hull = Geometry.convexHull(pts)
        assertEquals(4, hull.size)
    }

    @Test
    fun `少于 3 点直接返回`() {
        val pts = listOf(p(0f, 0f), p(1f, 1f))
        assertEquals(2, Geometry.convexHull(pts).size)
    }

    // ---------- 透视变换 ----------

    @Test
    fun `单位变换矩阵正确`() {
        // 单位正方形 -> 自身，矩阵应该是单位矩阵
        val src = listOf(p(0f, 0f), p(1f, 0f), p(1f, 1f), p(0f, 1f))
        val m = Geometry.getPerspectiveTransform(src, src)
        assertNotNull(m)
        m!!
        assertEquals(1f, m[0], 1e-4f)
        assertEquals(0f, m[1], 1e-4f)
        assertEquals(0f, m[2], 1e-4f)
        assertEquals(0f, m[3], 1e-4f)
        assertEquals(1f, m[4], 1e-4f)
        assertEquals(0f, m[5], 1e-4f)
        assertEquals(1f, m[8], 1e-4f)
    }

    @Test
    fun `平移变换矩阵正确`() {
        val src = listOf(p(0f, 0f), p(1f, 0f), p(1f, 1f), p(0f, 1f))
        val dst = listOf(p(5f, 3f), p(6f, 3f), p(6f, 4f), p(5f, 4f))
        val m = Geometry.getPerspectiveTransform(src, dst)
        assertNotNull(m)
        m!!
        // x' = x + 5, y' = y + 3
        assertEquals(5f, m[2], 1e-3f)
        assertEquals(3f, m[5], 1e-3f)
    }

    @Test
    fun `透视采样能还原矩形内容`() {
        // 4x4 源图，每像素值 = y*4+x
        val srcW = 4; val srcH = 4
        val src = IntArray(srcW * srcH) { it or (it shl 8) or (it shl 16) }
        // 变换：目标就是源本身，所以采样 (x,y) 应得 src[y*w+x]
        val pts = listOf(p(0f, 0f), p(srcW.toFloat(), 0f), p(srcW.toFloat(), srcH.toFloat()), p(0f, srcH.toFloat()))
        val m = Geometry.getPerspectiveTransform(pts, pts)!!
        val sampler = Geometry.PerspectiveSampler(m, srcW, srcH)
        for (y in 0 until srcH) {
            for (x in 0 until srcW) {
                val got = sampler.sample(src, srcW, srcH, x, y)
                // 允许插值误差
                val er = (got shr 16) and 0xFF
                val ex = y * srcW + x
                assertTrue("at ($x,$y) expect ~$ex got $er", kotlin.math.abs(er - ex) <= 12)
            }
        }
    }

    // ---------- 点排序 ----------

    @Test
    fun `四点排序为 TL TR BR BL`() {
        val pts = listOf(
            p(10f, 10f),   // BR
            p(0f, 0f),     // TL
            p(0f, 10f),    // BL
            p(10f, 0f),    // TR
        )
        val ordered = Geometry.orderPoints4(pts)
        assertEquals(0f, ordered[0][0], 1e-4f)   // TL.x
        assertEquals(0f, ordered[0][1], 1e-4f)   // TL.y
        assertEquals(10f, ordered[1][0], 1e-4f)  // TR.x
        assertEquals(0f, ordered[1][1], 1e-4f)   // TR.y
        assertEquals(10f, ordered[2][0], 1e-4f)  // BR.x
        assertEquals(10f, ordered[2][1], 1e-4f)  // BR.y
        assertEquals(0f, ordered[3][0], 1e-4f)   // BL.x
        assertEquals(10f, ordered[3][1], 1e-4f)  // BL.y
    }

    @Test
    fun `倾斜矩形的四点顺序仍然正确`() {
        val pts = listOf(
            p(1f, 1f), p(11f, 2f), p(10f, 8f), p(0f, 7f),
        )
        val ordered = Geometry.orderPoints4(pts)
        // TL 应该在左上
        assertTrue(ordered[0][1] < ordered[3][1])   // TL.y < BL.y
        assertTrue(ordered[0][0] < ordered[1][0])   // TL.x < TR.x
    }
}