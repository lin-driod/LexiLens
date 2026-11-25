package io.github.programfish.lexilens.core.ocr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import io.github.programfish.lexilens.core.model.DeviceCapabilities
import java.nio.FloatBuffer

/**
 * ONNX Runtime 会话封装（det / rec 共用基类逻辑）
 */
internal abstract class OrtModelBase(modelPath: String) {

    protected val env: OrtEnvironment = OrtEnvironment.getEnvironment()
    protected val session: OrtSession
    protected val inputName: String

    init {
        val opts = OrtSession.SessionOptions().apply {
            // ⚡ v1.7.0：线程数策略抽到 DeviceCapabilities，与 MT 侧共用
            // 原来这里和 LlamaTranslator 各写了一份完全相同的 when 表达式，
            // 改一处必漏另一处（做 H7 性能模式时最容易踩）。
            //
            // 与 MT 保持一致策略：
            //   8 核 → 6，6 核 → 4，4 核 → 3，上限 6
            // 留 1~2 核给 UI，避免串图时卡顿。
            setIntraOpNumThreads(DeviceCapabilities.recommendedThreads)
            // 跨算子并行：同一层内的多个算子可以并发，配合 intra-op 效果更好
            setInterOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)

            // ⚡ v28【内存关键】关闭 CPU Arena 内存池
            //
            // 【原先开启的理由】避免每帧 malloc/free（det 输入 11MB、rec 输入 6MB）。
            //
            // 【现在关闭的理由】Arena 的行为是"**保留已申请的峰值**"：
            //   一次 det 跑过 960x960 的中间张量后，这块内存**不会还给系统**，
            //   而是留着下次复用。实测这部分能占 **100~150MB**。
            //   对「用户偶发跑一次 OCR」的 App 来说，这是纯浪费——用户看到的
            //   就是"跑完 OCR 内存降不下来"。
            //
            // 代价：每次 run() 重新 malloc。但现代手机的 malloc 有 tcache，
            //   这点开销（<5ms）远小于 150MB 常驻内存的价值。
            setCPUArenaAllocator(false)
        }
        session = env.createSession(modelPath, opts)
        inputName = session.inputNames.first()
    }

    /** 构造 NCHW 张量 */
    protected fun tensor(data: FloatArray, n: Int, c: Int, h: Int, w: Int): OnnxTensor =
        OnnxTensor.createTensor(
            env,
            FloatBuffer.wrap(data),
            longArrayOf(n.toLong(), c.toLong(), h.toLong(), w.toLong()),
        )

    fun close() {
        runCatching { session.close() }
    }
}

/** det 模型：输入 [1,3,H,W] → 输出 [1,1,H,W] 概率图 */
internal class OrtDetector(modelPath: String) : OrtModelBase(modelPath) {

    fun run(input: FloatArray, w: Int, h: Int): FloatArray {
        tensor(input, 1, 3, h, w).use { t ->
            session.run(mapOf(inputName to t)).use { result ->
                @Suppress("UNCHECKED_CAST")
                val arr = (result[0].value as Array<Array<Array<FloatArray>>>)[0][0]
                // ⚡ 注意：arr 本身就是 JNI 层已经拷好的 float[h][w]，
                //   这里再复制成连续的 FloatArray 是**必须的**（后续 postProcessDet
                //   需要连续一维索引），但只复制一份、不保留中间态。
                val out = FloatArray(h * w)
                for (y in 0 until h) System.arraycopy(arr[y], 0, out, y * w, w)
                // arr / result 在 use{} 结束时释放，此处不再持有引用
                return out
            }
        }
    }
}

/**
 * rec 模型：输入 [N,3,48,W] → 输出 [N,T,C] logits
 *
 * ⚡ v27【内存优化核心】输出不再整份复制。
 *
 * 【问题】原实现：
 *   1. session.run() 返回的 arr = Array[N][T][C]，ORT 已通过 JNI 拷好（占 n·T·C·4 字节）
 *   2. 又 new FloatArray(n*T*C) 再 System.arraycopy 一遍 → **双倍占用**
 *   实测 n=8, T=160, C=18710 时：单份 114MB，双份 **228MB**，且这块是 GC 大对象，
 *   频繁触发 GC / OOM。
 *
 * 【修复】不再复制，直接返回 ORT 的二维数组引用，交给调用方按需逐行读取。
 *   调用方（ctcDecode）本来就是逐 (t, c) 读取的，不需要连续内存。
 */
internal class OrtRecognizer(modelPath: String) : OrtModelBase(modelPath) {

    /**
     * ⚡ v35：从模型的输出元数据里读出**类别数**（字符集大小）。
     *
     * 为什么在加载期就问，而不是等 run() 之后从输出 shape 取：
     *   加载时就校验字符表长度是否匹配，能在**加载阶段**报错，
     *   而不是等用户点「运行 OCR」才输出一堆乱码。
     *
     * ONNX 的 rec 模型输出通常是 [N, T, C]，其中 C 就是 num_classes。
     * 如果输出 shape 的最后一位是 -1（动态），就返回 -1 表示未知。
     */
    fun outputClasses(): Int {
        return runCatching {
            val info = session.outputInfo.values.first()
            val shape = info.info as? ai.onnxruntime.TensorInfo ?: return@runCatching -1
            val dims = shape.shape
            if (dims.isEmpty()) -1 else dims.last().toInt()
        }.getOrDefault(-1)
    }

    /** logits 直接持有 [N][T][C] 的视图，不复制 */
    class Output(
        val logits: Array<Array<FloatArray>>,   // [N][T][C]
        val n: Int,
        val timeSteps: Int,
        val numClasses: Int,
    )

    fun run(batch: FloatArray, n: Int, w: Int): Output {
        tensor(batch, n, 3, PaddleOcrEngine.REC_HEIGHT, w).use { t ->
            // ⚠️ 不能用 use{} 包 result —— 我们要把 value 返回出去！
            //   OrtSession.Result.close() 会释放底层 OutputTensor，
            //   但 value 已被 JNI 拷成 Java 数组（脱离 native 内存），
            //   所以先取出 value 再 close result 是安全的。
            val result = session.run(mapOf(inputName to t))
            try {
                @Suppress("UNCHECKED_CAST")
                val arr = result[0].value as Array<Array<FloatArray>>   // [N][T][C]
                val timeSteps = arr[0].size
                val classes = arr[0][0].size
                // T 和 C 必须从模型输出 shape 取，不能反推！
                // （模型 C=18710，与 chars.size=18709 差 1，反推会偏移→乱码）
                return Output(arr, n, timeSteps, classes)
            } finally {
                runCatching { result.close() }
            }
        }
    }
}