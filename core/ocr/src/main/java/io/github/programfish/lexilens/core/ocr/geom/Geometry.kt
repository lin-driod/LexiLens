package io.github.programfish.lexilens.core.ocr.geom

import kotlin.math.abs
import kotlin.math.atan2

/**
 * 纯 Kotlin 几何运算 —— 替代 OpenCV 的对应算子（零 native 依赖）
 *
 * 只实现 OCR 后处理真正需要的那几个：
 *  - 最小外接矩形（minAreaRect 的等价物，用旋转卡壳）
 *  - 多边形面积 / 周长（unclip 用）
 *  - 透视变换矩阵求解 + 双线性采样（裁正文本行）
 */
object Geometry {

    // ---------------- 基本量 ----------------

    fun area(poly: List<FloatArray>): Float {
        var s = 0f
        val n = poly.size
        for (i in 0 until n) {
            val j = (i + 1) % n
            s += poly[i][0] * poly[j][1]
            s -= poly[j][0] * poly[i][1]
        }
        return abs(s) * 0.5f
    }

    fun perimeter(poly: List<FloatArray>): Float {
        var s = 0f
        val n = poly.size
        for (i in 0 until n) {
            val j = (i + 1) % n
            val dx = poly[j][0] - poly[i][0]
            val dy = poly[j][1] - poly[i][1]
            s += kotlin.math.sqrt(dx * dx + dy * dy)
        }
        return s
    }

    // ---------------- 最小外接矩形 ----------------

    /**
     * 等价于 cv2.minAreaRect + cv2.boxPoints
     * 用旋转卡壳（每条凸包边试一次），O(n·h)
     */
    fun minAreaRect(points: List<FloatArray>): Rect? {
        if (points.size < 3) return null
        val hull = convexHull(points)
        if (hull.size < 3) return null

        var bestArea = Float.MAX_VALUE
        var best: Rect? = null
        val n = hull.size
        for (i in 0 until n) {
            val p0 = hull[i]
            val p1 = hull[(i + 1) % n]
            val ex = p1[0] - p0[0]
            val ey = p1[1] - p0[1]
            val elen = kotlin.math.sqrt(ex * ex + ey * ey)
            if (elen < 1e-6f) continue
            val ux = ex / elen
            val uy = ey / elen
            // 投影到该边方向 & 法线方向
            var minU = Float.MAX_VALUE
            var maxU = -Float.MAX_VALUE
            var minV = Float.MAX_VALUE
            var maxV = -Float.MAX_VALUE
            for (p in hull) {
                val u = p[0] * ux + p[1] * uy
                val v = -p[0] * uy + p[1] * ux
                if (u < minU) minU = u
                if (u > maxU) maxU = u
                if (v < minV) minV = v
                if (v > maxV) maxV = v
            }
            val w = maxU - minU
            val h = maxV - minV
            val a = w * h
            if (a < bestArea) {
                bestArea = a
                // 四角反算回原坐标
                val cxU = (minU + maxU) / 2f
                val cyV = (minV + maxV) / 2f
                val cx = cxU * ux - cyV * uy
                val cy = cxU * uy + cyV * ux
                best = Rect(
                    centerX = cx,
                    centerY = cy,
                    width = w,
                    height = h,
                    angleDeg = kotlin.math.atan2(uy, ux) * 180f / kotlin.math.PI.toFloat(),
                    unitUx = ux,
                    unitUy = uy,
                )
            }
        }
        return best
    }

    data class Rect(
        val centerX: Float,
        val centerY: Float,
        val width: Float,
        val height: Float,
        val angleDeg: Float,
        private val unitUx: Float,
        private val unitUy: Float,
    ) {
        /** 等价 cv2.boxPoints，返回 4 个角点 */
        fun boxPoints(): List<FloatArray> {
            val hw = width / 2f
            val hh = height / 2f
            val ux = unitUx
            val uy = unitUy
            val vx = -uy
            val vy = ux
            return listOf(
                floatArrayOf(centerX - hw * ux - hh * vx, centerY - hw * uy - hh * vy),
                floatArrayOf(centerX + hw * ux - hh * vx, centerY + hw * uy - hh * vy),
                floatArrayOf(centerX + hw * ux + hh * vx, centerY + hw * uy + hh * vy),
                floatArrayOf(centerX - hw * ux + hh * vx, centerY - hw * uy + hh * vy),
            )
        }

        val minSide: Float get() = minOf(width, height)
    }

    /** Andrew 单调链凸包 */
    fun convexHull(points: List<FloatArray>): List<FloatArray> {
        if (points.size < 3) return points.toList()
        val pts = points.sortedWith(compareBy({ it[0] }, { it[1] }))
        val lower = mutableListOf<FloatArray>()
        for (p in pts) {
            while (lower.size >= 2 && cross(lower[lower.size - 2], lower[lower.size - 1], p) <= 0f) {
                lower.removeAt(lower.size - 1)
            }
            lower += p
        }
        val upper = mutableListOf<FloatArray>()
        for (i in pts.indices.reversed()) {
            val p = pts[i]
            while (upper.size >= 2 && cross(upper[upper.size - 2], upper[upper.size - 1], p) <= 0f) {
                upper.removeAt(upper.size - 1)
            }
            upper += p
        }
        lower.removeAt(lower.size - 1)
        upper.removeAt(upper.size - 1)
        return lower + upper
    }

    private fun cross(o: FloatArray, a: FloatArray, b: FloatArray): Float =
        (a[0] - o[0]) * (b[1] - o[1]) - (a[1] - o[1]) * (b[0] - o[0])

    // ---------------- 透视变换 ----------------

    /**
     * 求 3x3 透视矩阵 src -> dst（等价 cv2.getPerspectiveTransform）
     * @return 9 个元素，row-major；无解返回 null
     */
    fun getPerspectiveTransform(src: List<FloatArray>, dst: List<FloatArray>): FloatArray? {
        if (src.size != 4 || dst.size != 4) return null
        // 解 8 元线性方程组
        val a = Array(8) { DoubleArray(8) }
        val b = DoubleArray(8)
        for (i in 0 until 4) {
            val (x, y) = src[i][0].toDouble() to src[i][1].toDouble()
            val (u, v) = dst[i][0].toDouble() to dst[i][1].toDouble()
            val r = i * 2
            a[r][0] = x; a[r][1] = y; a[r][2] = 1.0
            a[r][6] = -u * x; a[r][7] = -u * y
            b[r] = u
            a[r + 1][3] = x; a[r + 1][4] = y; a[r + 1][5] = 1.0
            a[r + 1][6] = -v * x; a[r + 1][7] = -v * y
            b[r + 1] = v
        }
        val h = solve8(a, b) ?: return null
        return floatArrayOf(
            h[0].toFloat(), h[1].toFloat(), h[2].toFloat(),
            h[3].toFloat(), h[4].toFloat(), h[5].toFloat(),
            h[6].toFloat(), h[7].toFloat(), 1f,
        )
    }

    /** 高斯消元解 8x8 */
    private fun solve8(a0: Array<DoubleArray>, b0: DoubleArray): DoubleArray? {
        val n = 8
        // 拆成可变矩阵 + 右端向量
        val mm = Array(n) { i -> a0[i].copyOf() }
        val vv = b0.copyOf()

        for (col in 0 until n) {
            var pivot = col
            for (r in col until n) if (abs(mm[r][col]) > abs(mm[pivot][col])) pivot = r
            if (abs(mm[pivot][col]) < 1e-9) return null
            if (pivot != col) {
                val t = mm[col]; mm[col] = mm[pivot]; mm[pivot] = t
                val tv = vv[col]; vv[col] = vv[pivot]; vv[pivot] = tv
            }
            for (r in col + 1 until n) {
                val f = mm[r][col] / mm[col][col]
                for (c in col until n) mm[r][c] -= f * mm[col][c]
                vv[r] -= f * vv[col]
            }
        }
        val x = DoubleArray(n)
        for (r in n - 1 downTo 0) {
            var s = vv[r]
            for (c in r + 1 until n) s -= mm[r][c] * x[c]
            x[r] = s / mm[r][r]
        }
        return x
    }

    /**
     * 透视变换采样（等价 cv2.warpPerspective，但只采样不生成图）
     * 用双线性插值
     */
    class PerspectiveSampler(
        private val matrix: FloatArray,
        val outWidth: Int,
        val outHeight: Int,
    ) {
        /**
         * 取目标图 (dx, dy) 处对应的源图颜色（已按通道展开为 int）
         * @param src 源图，索引 [y * srcW + x]，值形如 0xRRGGBB
         */
        fun sample(src: IntArray, srcW: Int, srcH: Int, dx: Int, dy: Int): Int {
            val m = matrix
            val denom = m[6] * dx + m[7] * dy + m[8]
            if (abs(denom) < 1e-9f) return 0
            val sx = (m[0] * dx + m[1] * dy + m[2]) / denom
            val sy = (m[3] * dx + m[4] * dy + m[5]) / denom
            return bilinear(src, srcW, srcH, sx, sy)
        }
    }

    private fun bilinear(src: IntArray, w: Int, h: Int, x: Float, y: Float): Int {
        val x0 = x.toInt()
        val y0 = y.toInt()
        if (x0 < 0 || y0 < 0 || x0 >= w - 1 || y0 >= h - 1) {
            val xi = x0.coerceIn(0, w - 1)
            val yi = y0.coerceIn(0, h - 1)
            return src[yi * w + xi]
        }
        val fx = x - x0
        val fy = y - y0
        val p00 = src[y0 * w + x0]
        val p10 = src[y0 * w + x0 + 1]
        val p01 = src[(y0 + 1) * w + x0]
        val p11 = src[(y0 + 1) * w + x0 + 1]
        var out = 0
        for (shift in intArrayOf(16, 8, 0)) {
            val c00 = (p00 shr shift) and 0xFF
            val c10 = (p10 shr shift) and 0xFF
            val c01 = (p01 shr shift) and 0xFF
            val c11 = (p11 shr shift) and 0xFF
            val top = c00 + (c10 - c00) * fx
            val bot = c01 + (c11 - c01) * fx
            val v = (top + (bot - top) * fy).toInt().coerceIn(0, 255)
            out = out or (v shl shift)
        }
        return out
    }

    // ---------------- 排序 ----------------

    /**
     * 把 4 点排成 TL, TR, BR, BL（PaddleOCR get_mini_boxes 的顺序约定）
     */
    fun orderPoints4(points: List<FloatArray>): List<FloatArray> {
        if (points.size != 4) return points
        val byX = points.sortedBy { it[0] }
        val left = byX.subList(0, 2).sortedBy { it[1] }
        val right = byX.subList(2, 4).sortedBy { it[1] }
        return listOf(left[0], right[0], right[1], left[1])   // TL, TR, BR, BL
    }
}