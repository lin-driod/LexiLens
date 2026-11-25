package io.github.programfish.lexilens.core.ocr.geom

import kotlin.math.max
import kotlin.math.min

/**
 * 纯 Kotlin 图像处理 —— 替代 OpenCV 的基础算子
 *
 * 设计原则：
 *  - 内部统一用 intArray（0xAARRGGBB），避免 Bitmap 频繁转换开销
 *  - 关键路径（缩放/灰化）预计算查表，避免重复乘加
 */
object ImageOps {

    // ---------------- 静态归一化表（v26） ----------------
    //
    // 原来每次调用 toDetInput / toRecInput 都重建查找表：
    //   - det：3 张 256 项表 = 768 次浮点除法，**每帧**都做
    //   - rec：1 张 256 项表，**每个文本框**都做（30 行的图 = 30+ 次）
    // 全部提到静态常量，进程内只算一次。

    /** det 的 ImageNet 归一化：BGR 通道 0/1/2 */
    private val DET_LUT_B = FloatArray(256).also { lut ->
        for (v in 0..255) lut[v] = ((v / 255f) - 0.406f) / 0.225f
    }
    private val DET_LUT_G = FloatArray(256).also { lut ->
        for (v in 0..255) lut[v] = ((v / 255f) - 0.456f) / 0.224f
    }
    private val DET_LUT_R = FloatArray(256).also { lut ->
        for (v in 0..255) lut[v] = ((v / 255f) - 0.485f) / 0.229f
    }

    /** rec 的归一化：(v/255 - 0.5) / 0.5 = v/127.5 - 1 */
    private val REC_LUT = FloatArray(256).also { lut ->
        for (v in 0..255) lut[v] = v / 127.5f - 1f
    }

    /**
     * 双线性缩放（替代 cv2.resize INTER_LINEAR）
     */
    fun resizeBilinear(
        src: IntArray, srcW: Int, srcH: Int,
        dstW: Int, dstH: Int,
    ): IntArray {
        val out = IntArray(dstW * dstH)
        val xScale = srcW.toFloat() / dstW
        val yScale = srcH.toFloat() / dstH
        for (dy in 0 until dstH) {
            val sy = (dy + 0.5f) * yScale - 0.5f
            val y0 = sy.toInt().coerceIn(0, srcH - 1)
            val y1 = (y0 + 1).coerceAtMost(srcH - 1)
            val fy = (sy - y0).coerceIn(0f, 1f)
            for (dx in 0 until dstW) {
                val sx = (dx + 0.5f) * xScale - 0.5f
                val x0 = sx.toInt().coerceIn(0, srcW - 1)
                val x1 = (x0 + 1).coerceAtMost(srcW - 1)
                val fx = (sx - x0).coerceIn(0f, 1f)

                val p00 = src[y0 * srcW + x0]
                val p10 = src[y0 * srcW + x1]
                val p01 = src[y1 * srcW + x0]
                val p11 = src[y1 * srcW + x1]

                var c = 0
                for (shift in intArrayOf(16, 8, 0)) {
                    val a = (p00 shr shift) and 0xFF
                    val b = (p10 shr shift) and 0xFF
                    val cc = (p01 shr shift) and 0xFF
                    val d = (p11 shr shift) and 0xFF
                    val top = a + (b - a) * fx
                    val bot = cc + (d - cc) * fx
                    val v = (top + (bot - top) * fy).toInt().coerceIn(0, 255)
                    c = c or (v shl shift)
                }
                out[dy * dstW + dx] = c
            }
        }
        return out
    }

    /** 最近邻缩放（快，画质差一点，用于预览） */
    fun resizeNearest(src: IntArray, srcW: Int, srcH: Int, dstW: Int, dstH: Int): IntArray {
        val out = IntArray(dstW * dstH)
        val xScale = srcW.toFloat() / dstW
        val yScale = srcH.toFloat() / dstH
        for (dy in 0 until dstH) {
            val sy = (dy * yScale).toInt().coerceIn(0, srcH - 1)
            for (dx in 0 until dstW) {
                val sx = (dx * xScale).toInt().coerceIn(0, srcW - 1)
                out[dy * dstW + dx] = src[sy * srcW + sx]
            }
        }
        return out
    }

    /**
     * 生成 det 模型输入张量：[1, 3, H, W] 的 NCHW float，已做 ImageNet 归一化
     *
     * ⚠️ 通道顺序：官方 inference.yml 明确 img_mode: BGR！
     *   Android Bitmap.getPixels() 是 ARGB，必须把 R/B 对调后再归一化。
     *   （M0 的 Python 用 cv2.imread 天然 BGR，所以没有暴露这个问题；
     *    移植到 Kotlin 时踩坑，2026-11-15 真机验证发现 rec 全乱码）
     */
    fun toDetInput(
        rgb: IntArray, w: Int, h: Int,
    ): FloatArray {

        val planeSize = w * h
        val out = FloatArray(3 * planeSize)
        // ⚡ v26：三张归一化表改为静态常量，避免每帧重建（768 次浮点运算/帧）
        val lutB = DET_LUT_B
        val lutG = DET_LUT_G
        val lutR = DET_LUT_R
        var i = 0
        while (i < planeSize) {
            val p = rgb[i]
            val r = (p shr 16) and 0xFF   // Android ARGB: R 在 16-23
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            out[i] = lutB[b]                  // 通道 0 = B（模型要 BGR）
            out[planeSize + i] = lutG[g]      // 通道 1 = G
            out[2 * planeSize + i] = lutR[r]  // 通道 2 = R
            i++
        }
        return out
    }

    /**
     * 生成 rec 模型输入张量：[1, 3, H, W] 的 NCHW float
     * rec 的归一化是 (x/255 - 0.5) / 0.5
     *
     * ⚠️ 通道顺序：同 det，官方 img_mode: BGR，Android ARGB 需对调 R/B
     */
    fun toRecInput(rgb: IntArray, w: Int, h: Int): FloatArray {
        val planeSize = w * h
        val out = FloatArray(3 * planeSize)
        // ⚡ v26：LUT 改为静态常量 —— 原来每个框都重建一次 256 项表，
        //   一张 30 行的图要重建几百次。虽然每次只有 256 次循环，
        //   但在 rec 阶段（每框都要调）是完全可以省掉的重复工作。
        val lut = REC_LUT
        var i = 0
        while (i < planeSize) {
            val p = rgb[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            out[i] = lut[b]                  // BGR 通道 0
            out[planeSize + i] = lut[g]      // BGR 通道 1
            out[2 * planeSize + i] = lut[r]  // BGR 通道 2
            i++
        }
        return out
    }

    /**
     * 连通域标记（替代 cv2.findContours）
     *
     * DB 后处理只需要"每个连通块的外接轮廓"，不需要精确轮廓追踪。
     * 用 BFS 洪水填充，输出每个连通块的边界点集（用于凸包）。
     *
     * @param mask 0/1 二值图，长度 w*h
     * @param minPixels 过滤过小的块
     * @param maxComponents 最多返回多少个（对应 max_candidates）
     * @return 每个连通块的边界像素点（已抽样，避免点过多）
     */
    fun findComponents(
        mask: ByteArray, w: Int, h: Int,
        minPixels: Int = 3,
        maxComponents: Int = 3000,
    ): List<Component> {
        val visited = BooleanArray(w * h)
        val queue = IntArray(w * h)
        val out = ArrayList<Component>(64)

        for (start in 0 until w * h) {
            if (mask[start].toInt() == 0 || visited[start]) continue

            // BFS
            var head = 0
            var tail = 0
            queue[tail++] = start
            visited[start] = true

            var minX = Int.MAX_VALUE; var maxX = Int.MIN_VALUE
            var minY = Int.MAX_VALUE; var maxY = Int.MIN_VALUE
            val boundary = ArrayList<FloatArray>(32)
            var count = 0

            while (head < tail) {
                val idx = queue[head++]
                val y = idx / w
                val x = idx % w
                count++
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y

                // 是否边界（4 邻域有一个是 0 或图边）
                val isBoundary = x == 0 || y == 0 || x == w - 1 || y == h - 1 ||
                        mask[idx - 1].toInt() == 0 || mask[idx + 1].toInt() == 0 ||
                        mask[idx - w].toInt() == 0 || mask[idx + w].toInt() == 0
                if (isBoundary) {
                    boundary.add(floatArrayOf(x.toFloat(), y.toFloat()))
                }

                // 4 邻域
                if (x > 0) { val n = idx - 1; if (mask[n].toInt() != 0 && !visited[n]) { visited[n] = true; queue[tail++] = n } }
                if (x < w - 1) { val n = idx + 1; if (mask[n].toInt() != 0 && !visited[n]) { visited[n] = true; queue[tail++] = n } }
                if (y > 0) { val n = idx - w; if (mask[n].toInt() != 0 && !visited[n]) { visited[n] = true; queue[tail++] = n } }
                if (y < h - 1) { val n = idx + w; if (mask[n].toInt() != 0 && !visited[n]) { visited[n] = true; queue[tail++] = n } }
            }

            if (count >= minPixels && boundary.size >= 4) {
                // 下采样：边界点太多时按步长抽稀（保持几何形状）
                val sampled = if (boundary.size > 256) {
                    val step = boundary.size / 256 + 1
                    boundary.filterIndexed { i, _ -> i % step == 0 }
                } else boundary
                if (sampled.size < 4) continue
                out.add(
                    Component(
                        minX = minX, minY = minY, maxX = maxX, maxY = maxY,
                        pixelCount = count,
                        boundaryPoints = sampled,
                    )
                )
                if (out.size >= maxComponents) break
            }
        }
        return out
    }

    data class Component(
        val minX: Int, val minY: Int, val maxX: Int, val maxY: Int,
        val pixelCount: Int,
        /** 边界采样点（供凸包/最小外接矩形用） */
        val boundaryPoints: List<FloatArray>,
    )

    /**
     * 计算"框内概率均值"（PaddleOCR box_score_fast 的等价物）
     *
     * 原版用 fillPoly + cv2.mean 求掩码内均值。
     * 这里改成扫描线填充：更快，且不需要完整多边形光栅化库。
     */
    fun boxScoreFast(prob: FloatArray, w: Int, h: Int, box: List<FloatArray>): Float {
        if (box.size < 3) return 0f
        // 包围盒
        var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE
        var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        for (p in box) {
            if (p[0] < minX) minX = p[0]
            if (p[0] > maxX) maxX = p[0]
            if (p[1] < minY) minY = p[1]
            if (p[1] > maxY) maxY = p[1]
        }
        val x0 = max(0, minX.toInt())
        val x1 = min(w - 1, maxX.toInt() + 1)
        val y0 = max(0, minY.toInt())
        val y1 = min(h - 1, maxY.toInt() + 1)
        if (x1 <= x0 || y1 <= y0) return 0f

        var sum = 0.0
        var cnt = 0
        // 扫描线 + 射线法判断点是否在多边形内
        val xs = FloatArray(16)
        for (y in y0..y1) {
            // 求该水平线与多边形各边的交点
            var n = 0
            val yc = y + 0.5f
            val m = box.size
            for (i in 0 until m) {
                val a = box[i]
                val b = box[(i + 1) % m]
                if ((a[1] <= yc && b[1] > yc) || (b[1] <= yc && a[1] > yc)) {
                    if (n < xs.size) {
                        val t = (yc - a[1]) / (b[1] - a[1])
                        xs[n++] = a[0] + t * (b[0] - a[0])
                    }
                }
            }
            if (n < 2) continue
            // 排序交点，成对填充
            java.util.Arrays.sort(xs, 0, n)
            var i = 0
            while (i + 1 < n) {
                val xs0 = max(x0.toFloat(), xs[i])
                val xs1 = min(x1.toFloat(), xs[i + 1])
                var xi = xs0.toInt()
                while (xi <= xs1.toInt()) {
                    sum += prob[y * w + xi]
                    cnt++
                    xi++
                }
                i += 2
            }
        }
        return if (cnt == 0) 0f else (sum / cnt).toFloat()
    }

    /**
     * 多边形外扩（替代 pyclipper 的 Offset）
     *
     * 用"沿各边法线外移 + 顶点求交"的简化算法。
     * OCR 场景下框是近似矩形，这个近似完全够用。
     */
    fun unclip(box: List<FloatArray>, distance: Float): List<FloatArray>? {
        if (box.size < 3) return null
        // 确保方向一致（逆时针）
        val oriented = if (signedArea(box) < 0) box.reversed() else box
        val n = oriented.size
        val out = ArrayList<FloatArray>(n)
        for (i in 0 until n) {
            val prev = oriented[(i - 1 + n) % n]
            val cur = oriented[i]
            val next = oriented[(i + 1) % n]

            // 两条边的法线
            val n1 = normal(prev, cur)
            val n2 = normal(cur, next)
            // 角平分线方向（两条法线归一化后相加）
            var bx = n1[0] + n2[0]
            var by = n1[1] + n2[1]
            val blen = kotlin.math.sqrt(bx * bx + by * by)
            if (blen < 1e-6f) { bx = n1[0]; by = n1[1] } else { bx /= blen; by /= blen }
            // 角平分线的 |1/cos(半角)| 补偿：用中点近似，简化处理
            val scale = 1f / kotlin.math.max(0.3f, dot(bx, by, n1[0], n1[1]))
            out.add(floatArrayOf(cur[0] + bx * distance * scale, cur[1] + by * distance * scale))
        }
        return out
    }

    private fun normal(a: FloatArray, b: FloatArray): FloatArray {
        val dx = b[0] - a[0]
        val dy = b[1] - a[1]
        val len = kotlin.math.sqrt(dx * dx + dy * dy)
        if (len < 1e-6f) return floatArrayOf(0f, 0f)
        // 逆时针多边形的外法线：(dy, -dx)
        return floatArrayOf(dy / len, -dx / len)
    }

    private fun dot(ax: Float, ay: Float, bx: Float, by: Float) = ax * bx + ay * by

    private fun signedArea(poly: List<FloatArray>): Float {
        var s = 0f
        val n = poly.size
        for (i in 0 until n) {
            val j = (i + 1) % n
            s += poly[i][0] * poly[j][1] - poly[j][0] * poly[i][1]
        }
        return s * 0.5f
    }
}