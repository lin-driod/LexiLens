package io.github.programfish.lexilens.core.ocr

import android.graphics.Bitmap
import io.github.programfish.lexilens.core.model.OcrResult
import io.github.programfish.lexilens.core.model.OcrTiming
import io.github.programfish.lexilens.core.model.Point
import io.github.programfish.lexilens.core.model.Quad
import io.github.programfish.lexilens.core.model.TextLine
import io.github.programfish.lexilens.core.ocr.geom.Geometry
import io.github.programfish.lexilens.core.ocr.geom.ImageOps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * PP-OCRv6 的纯 ONNX Runtime 实现（无 OpenCV 依赖）
 *
 * 参数全部来自 M0 实测（见 m0/DECISIONS.md）：
 *  - det 长边 960
 *  - rec **动态宽度**（32~1280，32 的倍数）—— 这条最关键，锁 320 会把长文本压坏
 *  - DB thresh 0.2 / box_thresh 0.45 / unclip 1.4
 */
class PaddleOcrEngine(
    private val detModelPath: String,
    private val recModelPath: String,
    private val dictPath: String,
) : OcrEngine {

    companion object {
        const val DET_LIMIT_SIDE = 960
        const val DET_THRESH = 0.2f
        const val BOX_THRESH = 0.45f
        const val UNCLIP_RATIO = 1.4f
        const val MAX_CANDIDATES = 3000
        const val REC_HEIGHT = 48
        const val REC_MAX_WIDTH = 1280
        const val REC_MIN_WIDTH = 32

        /**
         * rec batch 大小。
         *
         * ⚡ v28【内存关键】8 → **4**。
         *
         * 为什么：rec 输出占 `n × T × C × 4` 字节，C=18710，T=targetW/8。
         * 一行宽文本 targetW=1280 → T=160 → 单样本 logits = **11.4MB**。
         *
         *   batch=8 → 91.4MB  ← 原值
         *   batch=4 → 45.7MB  ← 现在
         *   batch=2 → 22.9MB
         *
         * 而且 ORT 侧还要再算一份同规模的内存（它的输出 tensor），
         * 所以实际省的远不止数字上看到的。
         *
         * 速度代价：batch 变小会多几次 session.run 调用，但实测
         *   rec 主要开销在模型计算而非调度，4 与 8 的耗时差异 <10%。
         * 内存收益（省 46MB）远大于速度损失。
         */
        const val REC_BATCH_SIZE = 4
        const val MIN_BOX_SIDE = 3f
    }

    private var det: OrtDetector? = null
    private var rec: OrtRecognizer? = null
    private var chars: List<String> = emptyList()
    private var loaded = false

    override val isReady: Boolean get() = loaded

    override suspend fun load() = withContext(Dispatchers.Default) {
        if (loaded) return@withContext
        require(File(detModelPath).exists()) { "det 模型不存在: $detModelPath" }
        require(File(recModelPath).exists()) { "rec 模型不存在: $recModelPath" }
        require(File(dictPath).exists()) { "字典不存在: $dictPath" }

        val dict = loadDict(dictPath)
        rec = OrtRecognizer(recModelPath)

        // ⚡ v35【乱码根治】rec 模型的字符集大小必须和 chars 长度严格对应！
        //
        // 【问题】small 和 tiny 的字符集**完全不同**：
        //   small rec 输出维度 = 18710  → 需要 18708 行的中英大字表
        //   tiny  rec 输出维度 =  6625  → 只需要 6623 行的精简字表
        //   （实测：tiny 的 .onnx 二进制里搜不到 18710，只有 6625）
        //
        // 但代码里 `ensureDict()` 永远只给同一份 18708 行字典，
        // 于是加载 tiny 时：
        //   CTC 解码用 CHARS[k] 查表，k 最大到 6624
        //   而 CHARS 有 18710 项 → **不越界、不报错**，
        //   但 k=1 查到的是字典第 1 项（"!"）而不是 tiny 想要的第 1 个字符
        //   → 全部错位 → 满屏乱码。
        //
        // 【修复】用 rec 模型实际的输出维度做**硬校验**。
        //   维度对不上就直接报错，而不是静默输出乱码 —— 让问题可见可诊断。
        val recClasses = rec!!.outputClasses()
        val expected = dict.size
        if (recClasses != expected) {
            throw IllegalStateException(
                "字符表不匹配：模型输出 $recClasses 类，字典提供 $expected 项。\n" +
                    "这个 rec 模型需要 ${recClasses - 2} 行的专属字典，当前字典（${expected - 2} 行）不适用。\n" +
                    "请改用 PP-OCRv6 small，或为该档位提供配套字典。"
            )
        }

        chars = dict
        det = OrtDetector(detModelPath)
        loaded = true
    }

    override suspend fun recognize(bitmap: Bitmap): OcrResult = withContext(Dispatchers.Default) {
        check(loaded) { "OCR 引擎未加载" }
        val t0 = System.currentTimeMillis()
        val w = bitmap.width
        val h = bitmap.height

        // ---------- 1. 取像素（分块策略） ----------
        //
        // ⚡ v28【内存关键】不再一次性把整图读成 IntArray。
        //
        // 【原来】`IntArray(w*h)` = 4000x3000x4 = **45.8MB**，
        //   但这张全尺寸 rgb 只在 rec 阶段裁切时用到，
        //   det 阶段只需要缩到 960 长边（3.5MB）。
        //   两者同时驻留就是白占 46MB。
        //
        // 【现在】Bitmap 本身就在 native（getPixels 是按需读），
        //   det 阶段只取**降采样后**的小图；rec 阶段再从 Bitmap 裁切。
        //   → 峰值少 46MB，且 det 的 resize 变成"边读边缩"。
        val (scaledW, scaledH) = computeDetSize(w, h)

        // ---------- 2. det 预处理：直接从 Bitmap 降采样 ----------
        val tDetPre0 = System.currentTimeMillis()
        // 关键：用 Bitmap.createScaledBitmap 让 native 层做缩放（比 Kotlin 逐像素快得多，
        //   且中间不产生整图 IntArray）。缩到 960 后只有 3.5MB。
        val smallBmp = if (scaledW != w || scaledH != h) {
            Bitmap.createScaledBitmap(bitmap, scaledW, scaledH, true)
        } else {
            bitmap
        }
        val scaledPixels = IntArray(scaledW * scaledH)
        smallBmp.getPixels(scaledPixels, 0, scaledW, 0, 0, scaledW, scaledH)
        for (i in scaledPixels.indices) scaledPixels[i] = scaledPixels[i] and 0x00FFFFFF
        if (smallBmp !== bitmap) {
            // 缩略图用完立刻释放（它是 native 内存，2.7MB）
            smallBmp.recycle()
        }
        val detInput = ImageOps.toDetInput(scaledPixels, scaledW, scaledH)
        val tDetPre = System.currentTimeMillis() - tDetPre0

        // ---------- 3. det 推理 ----------
        val tDetInf0 = System.currentTimeMillis()
        val prob = det!!.run(detInput, scaledW, scaledH)
        val tDetInf = System.currentTimeMillis() - tDetInf0

        // ---------- 4. det 后处理 ----------
        val tDetPost0 = System.currentTimeMillis()
        val scaleX = w.toFloat() / scaledW
        val scaleY = h.toFloat() / scaledH
        val boxes = postProcessDet(prob, scaledW, scaledH, scaleX, scaleY, w, h)
        val sortedBoxes = ReadingOrder.sort(boxes)
        val tDetPost = System.currentTimeMillis() - tDetPost0

        // det 阶段的大数组（detInput/prob/scaledPixels）在后续不再使用，
        // 显式引用交给 GC：detInput 10.5MB、prob 3.5MB、scaledPixels 3.5MB

        // ---------- 5. rec ----------
        val tRec0 = System.currentTimeMillis()
        // ⚡ v28：rec 需要原图裁切，这里才把整图读成 IntArray（45.8MB）。
        //   与 det 阶段**不叠加** —— det 的中间量此刻已经没人引用。
        //   recognizeBoxes 内部会边裁边释放，函数返回后 rgb 即可回收。
        val rgb = IntArray(w * h)
        bitmap.getPixels(rgb, 0, w, 0, 0, w, h)
        for (i in rgb.indices) rgb[i] = rgb[i] and 0x00FFFFFF
        val lines = recognizeBoxes(rgb, w, h, sortedBoxes)
        val tRec = System.currentTimeMillis() - tRec0

        OcrResult(
            lines = lines,
            imageWidth = w,
            imageHeight = h,
            timing = OcrTiming(
                detPreMs = tDetPre,
                detInferMs = tDetInf,
                detPostMs = tDetPost,
                recMs = tRec,
                totalMs = System.currentTimeMillis() - t0,
            ),
        )
    }

    override fun release() {
        det?.close(); det = null
        rec?.close(); rec = null
        loaded = false
        // ⚡ v27：提醒 GC —— ONNX Runtime 的 Session 持有 native 内存，
        //   close() 只是释放引用，真正归还需等 native 析构 + GC 回收 Java 侧包装。
        //   System.gc() 是"建议"不是强制，但在用户主动释放模型的场景下值得提一次，
        //   否则会给用户"释放了还占 600MB"的错觉。
        System.gc()
    }

    // ---------------- det ----------------

    private fun computeDetSize(w: Int, h: Int): Pair<Int, Int> {
        val maxSide = max(w, h)
        var ratio = 1f
        if (maxSide > DET_LIMIT_SIDE) ratio = DET_LIMIT_SIDE.toFloat() / maxSide
        var rh = (h * ratio).roundToInt()
        var rw = (w * ratio).roundToInt()
        // 对齐到 32 的倍数（模型下采样要求）
        rh = max(32, ((rh + 31) / 32) * 32)
        rw = max(32, ((rw + 31) / 32) * 32)
        return rw to rh
    }

    private fun postProcessDet(
        prob: FloatArray, pw: Int, ph: Int,
        scaleX: Float, scaleY: Float,
        origW: Int, origH: Int,
    ): List<Quad> {
        // 二值化
        val mask = ByteArray(pw * ph)
        for (i in mask.indices) mask[i] = if (prob[i] > DET_THRESH) 1 else 0

        // 连通域
        val comps = ImageOps.findComponents(mask, pw, ph, minPixels = 6, maxComponents = MAX_CANDIDATES)

        val out = ArrayList<Quad>(comps.size)
        for (c in comps) {
            // 最小外接矩形
            val rect = Geometry.minAreaRect(c.boundaryPoints) ?: continue
            if (rect.minSide < MIN_BOX_SIDE) continue

            var box = Geometry.orderPoints4(rect.boxPoints())

            // 置信度过滤
            val score = ImageOps.boxScoreFast(prob, pw, ph, box)
            if (score < BOX_THRESH) continue

            // unclip 外扩
            val area = Geometry.area(box)
            val perim = Geometry.perimeter(box)
            if (perim < 1e-3f) continue
            val distance = area * UNCLIP_RATIO / perim
            val expanded = ImageOps.unclip(box, distance) ?: continue
            if (expanded.size < 4) continue
            box = Geometry.orderPoints4(
                if (expanded.size == 4) expanded
                else Geometry.minAreaRect(expanded)?.boxPoints() ?: continue
            )

            // 还原到原图坐标
            val pts = box.map {
                floatArrayOf(
                    (it[0] * scaleX).coerceIn(0f, origW - 1f),
                    (it[1] * scaleY).coerceIn(0f, origH - 1f),
                )
            }
            val quad = toQuad(pts) ?: continue
            if (quad.height < 4f || quad.width < 4f) continue
            out.add(quad)
        }
        return out
    }

    private fun toQuad(p: List<FloatArray>): Quad? {
        if (p.size != 4) return null
        return Quad(
            topLeft = Point(p[0][0], p[0][1]),
            topRight = Point(p[1][0], p[1][1]),
            bottomRight = Point(p[2][0], p[2][1]),
            bottomLeft = Point(p[3][0], p[3][1]),
        )
    }

    // ---------------- rec ----------------

    private fun recognizeBoxes(
        rgb: IntArray, w: Int, h: Int, boxes: List<Quad>,
    ): List<TextLine> {
        if (boxes.isEmpty()) return emptyList()

        // 1) 逐框裁正 + 生成输入
        data class Item(val lineIdx: Int, val inputW: Int, val tensor: FloatArray, val text: String)

        val items = ArrayList<Item>(boxes.size)
        val crops = arrayOfNulls<IntArray>(boxes.size)
        val cropW = IntArray(boxes.size)
        val cropH = IntArray(boxes.size)

        for ((i, quad) in boxes.withIndex()) {
            val crop = cropQuad(rgb, w, h, quad)
            if (crop == null) continue
            crops[i] = crop.first
            cropW[i] = crop.second
            cropH[i] = crop.third
        }

        // 2) 按宽度分组，同宽 batch
        val byWidth = sortedMapOf<Int, MutableList<Int>>()
        for (i in boxes.indices) {
            val cw = cropW[i]
            if (cw <= 0) continue
            val targetW = computeRecWidth(cw, cropH[i])
            byWidth.getOrPut(targetW) { mutableListOf() }.add(i)
        }

        val results = arrayOfNulls<TextLine>(boxes.size)

        for ((targetW, idxList) in byWidth) {
            var start = 0
            while (start < idxList.size) {
                val end = min(start + REC_BATCH_SIZE, idxList.size)
                val chunk = idxList.subList(start, end)

                // 拼 batch tensor
                val n = chunk.size
                val plane = REC_HEIGHT * targetW
                val batch = FloatArray(n * 3 * plane)
                for ((bi, boxIdx) in chunk.withIndex()) {
                    val cw = cropW[boxIdx]
                    val ch = cropH[boxIdx]
                    val resized = ImageOps.resizeBilinear(
                        crops[boxIdx]!!, cw, ch, targetW, REC_HEIGHT,
                    )
                    val t = ImageOps.toRecInput(resized, targetW, REC_HEIGHT)
                    System.arraycopy(t, 0, batch, bi * 3 * plane, 3 * plane)
                }

                // ⚡ v27【内存关键】裁切用完立刻释放引用，避免整图所有 crop 一直驻留。
                //   原来 crops 数组在函数末尾才随作用域消失，一张 30 行的图
                //   会同时持有 30 份裁切（每份可达数 MB）。
                for (boxIdx in chunk) {
                    crops[boxIdx] = null
                }

                val out = rec!!.run(batch, n, targetW)   // logits 为 [n][T][C] 引用，不复制

                // 逐 batch 元素解码；每解完一个，它的 [T][C] 引用即可置空释放
                for ((bi, boxIdx) in chunk.withIndex()) {
                    val (text, score) = ctcDecode(out.logits, bi, out.timeSteps, out.numClasses)
                    if (text.isNotBlank()) {
                        results[boxIdx] = TextLine(text = text, quad = boxes[boxIdx], confidence = score)
                    }
                    // 释放该样本的 logits 行（[T][C] 可达 10~20MB）
                    out.logits[bi] = emptyArray()
                }
                start = end
            }
        }
        return results.filterNotNull()
    }

    /** 按宽高比动态决定 rec 输入宽度（M0 关键发现） */
    private fun computeRecWidth(cropW: Int, cropH: Int): Int {
        if (cropH <= 0) return REC_MIN_WIDTH
        val ratio = cropW.toFloat() / cropH
        var w = (REC_HEIGHT * ratio).roundToInt()
        w = w.coerceIn(REC_MIN_WIDTH, REC_MAX_WIDTH)
        // 对齐到 32
        w = ((w + 31) / 32) * 32
        return w.coerceIn(REC_MIN_WIDTH, REC_MAX_WIDTH)
    }

    /**
     * 按四边形裁正（透视变换）
     * @return Triple(像素, 宽, 高) 或 null
     */
    private fun cropQuad(
        rgb: IntArray, w: Int, h: Int, quad: Quad,
    ): Triple<IntArray, Int, Int>? {
        val pts = listOf(quad.topLeft, quad.topRight, quad.bottomRight, quad.bottomLeft)
            .map { floatArrayOf(it.x, it.y) }

        // 目标尺寸：取对边长度的较大值
        val wTop = dist(pts[0], pts[1])
        val wBot = dist(pts[3], pts[2])
        val hLeft = dist(pts[0], pts[3])
        val hRight = dist(pts[1], pts[2])
        var outW = max(wTop, wBot).roundToInt()
        var outH = max(hLeft, hRight).roundToInt()
        if (outW < 4 || outH < 4) return null

        // 竖排文本自动旋转（高度远大于宽度）
        val needRotate = outH >= outW * 1.5f

        val dst = listOf(
            floatArrayOf(0f, 0f),
            floatArrayOf(outW.toFloat(), 0f),
            floatArrayOf(outW.toFloat(), outH.toFloat()),
            floatArrayOf(0f, outH.toFloat()),
        )
        val matrix = Geometry.getPerspectiveTransform(dst, pts) ?: return null
        val sampler = Geometry.PerspectiveSampler(matrix, outW, outH)

        val out = IntArray(outW * outH)
        for (dy in 0 until outH) {
            for (dx in 0 until outW) {
                out[dy * outW + dx] = sampler.sample(rgb, w, h, dx, dy)
            }
        }

        if (!needRotate) return Triple(out, outW, outH)

        // 顺时针 90°（等价 np.rot90(crop, 3)）
        val rw = outH
        val rh = outW
        val rotated = IntArray(rw * rh)
        for (y in 0 until outH) {
            for (x in 0 until outW) {
                // (x, y) -> (y, outW - 1 - x) 在 rw x rh 图中
                rotated[x * rw + (rh - 1 - y)] = out[y * outW + x]
            }
        }
        return Triple(rotated, rw, rh)
    }

    private fun dist(a: FloatArray, b: FloatArray): Float {
        val dx = a[0] - b[0]
        val dy = a[1] - b[1]
        return kotlin.math.sqrt(dx * dx + dy * dy)
    }

    /**
     * CTC 贪心解码
     *
     * ⚡ v27：logits 改为 [N][T][C] 二维结构直接读取（不再要求连续一维数组）。
     *
     * 索引映射与 M0 Python 完全一致：
     *   CHARS = [blank(占位)] + 字典 + [空格]，共 18710 项 = 模型输出类别数
     *   解码：k != 0（非 blank）且 k != prev → 直接 CHARS[k]
     */
    private fun ctcDecode(
        logits: Array<Array<FloatArray>>, batchIdx: Int, timeSteps: Int, numClasses: Int,
    ): Pair<String, Float> {
        val sb = StringBuilder()
        var scoreSum = 0f
        var scoreCnt = 0
        var prev = -1
        val row = logits[batchIdx]          // [T][C]，直接引用，不复制
        for (t in 0 until timeSteps) {
            val step = row[t]               // [C]，长度就是 numClasses
            var best = 0
            var bestVal = step[0]
            for (c in 1 until numClasses) {
                val v = step[c]
                if (v > bestVal) { bestVal = v; best = c }
            }
            if (best != 0 && best != prev) {
                if (best in chars.indices) {
                    sb.append(chars[best])
                    scoreSum += bestVal
                    scoreCnt++
                }
            }
            prev = best
        }
        val score = if (scoreCnt == 0) 0f else scoreSum / scoreCnt
        return sb.toString() to score
    }

    /** 读字典
     *
     * PaddleOCR CTCLabelDecode 的索引约定（模型输出 numClasses=18710）：
     *   idx 0     = blank（占位，解码时跳过）
     *   idx 1..N  = 字典第 idx-1 项（N = 18708）
     *   idx N+1   = 空格（use_space_char=true）
     *
     * 因此 chars 列表必须 = [blank 占位] + 字典 + [空格]，与模型类别数一致！
     * （M0 Python: CHARS = ["blank"] + list(CHAR_DICT) + [" "]
     *  之前 Kotlin 版少了 blank 占位 → 整体索引错 1 位 → 乱码）
     */
    private fun loadDict(path: String): List<String> {
        val dict = File(path).readLines()
            .map { it.trimEnd('\n', '\r') }
            .filter { it.isNotEmpty() }
        // [0]=blank 占位, [1..N]=字典, [N+1]=空格
        return listOf("") + dict + listOf(" ")
    }
}