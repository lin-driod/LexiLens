package io.github.programfish.lexilens.core.mt

import io.github.programfish.lexilens.core.model.DeviceCapabilities
/**
 * llama.cpp JNI 声明（对应 src/main/cpp/llama_jni.cpp）
 */
internal object LlamaJni {

    /**
     * ⚡ v1.6.1：双份 .so，运行时按 CPU 能力自动选择。
     *
     * ## 为什么编两份
     *
     * ggml 的 ARM 内核**全部依赖编译期宏**，没有运行时探测：
     *
     * ```c
     * #if !defined(__ARM_FEATURE_DOTPROD)
     *     // 标量回退：vmull + vpaddl（慢）
     * #else
     *     #define ggml_vdotq_s32(a,b,c) vdotq_s32(a,b,c)   // 单指令（快）
     * #endif
     * ```
     *
     * 实测差异（同一句 986 字符文本）：
     *
     * | 指标 | armv8-a 基线 | armv8.2+dotprod |
     * |---|---|---|
     * | `ggml_vec_dot_q1_0_q8_0` | 264 B，无 sdot | 588 B，含 sdot × 8 |
     * | Prefill | 46.2 tok/s | **97.7 tok/s** |
     * | Decode | 13.7 tok/s | **22.4 tok/s** |
     *
     * 但打开 dotprod 后，在 armv8.0 设备上是 **SIGILL 直接崩溃**（不是变慢），
     * 所以必须双份 + 运行时选。
     *
     * ## 判定依据
     *
     * 读 `/proc/cpuinfo` 的 `Features:` 行找 `asimddp`（DOTPROD 的 Linux 名）。
     * 不用 `getauxval(AT_HWCAP)` 是因为那需要 native 侧实现，而我们现在的
     * `.so` 有意不链接 libc 的辅助函数（见 build_native.sh 的说明）。
     * `/proc/cpuinfo` 在 Android 上始终可读，零依赖。
     *
     * ## 兜底
     *
     * `liblexilens_mt_base.so` 是 armv8-a 基线版，**任何 arm64 设备都能跑**。
     * 一旦 v82 加载失败（极罕见，比如 ROM 阉割了 /proc/cpuinfo），
     * 会自动回退到基线版，不会白屏。
     */
    init {
        // ⚠️ 顺序不能换！libc++_shared.so 必须先于 mt 进入进程
        System.loadLibrary("c++_shared")
        loadMtBest()
    }

    /** 上次成功加载的档位（诊断用，日志会打印） */
    @Volatile
    var loadedVariant: String = "unknown"
        private set

    /**
     * 选择并加载最合适的 mt .so。
     *
     * 日志标签 `LexilensMT` —— 用 `logcat -s LexilensMT` 就能看到选了哪个。
     */
    private fun loadMtBest() {
        if (DeviceCapabilities.supportsDotProd) {
            val ok = runCatching { System.loadLibrary("lexilens_mt_v82") }.isSuccess
            if (ok) {
                loadedVariant = "v82 (dotprod+i8mm)"
                android.util.Log.i("LexilensMT", "加载 v82 加速版（CPU 支持 asimddp）")
                return
            }
            android.util.Log.w("LexilensMT", "v82 加载失败，回退到基线版")
        } else {
            android.util.Log.i("LexilensMT", "CPU 不支持 asimddp，使用基线版")
        }
        // 基线版：兼容全部 arm64
        System.loadLibrary("lexilens_mt_base")
        loadedVariant = "baseline (armv8-a)"
    }

    /**
     * 加载模型
     * @param nCtx 上下文长度。**必须 <= 1024**（见 m0/DECISIONS.md D-03：
     *             词表 131k，默认 4096 会分配 ~2.1GB logits 缓冲直接 OOM）
     * @return 会话句柄，0 表示失败
     */
    external fun nativeLoad(
        modelPath: String,
        nCtx: Int,
        nThreads: Int,
        nGpuLayers: Int,
    ): Long

    /** 释放会话 */
    external fun nativeFree(handle: Long)

    /**
     * 翻译（流式回调）
     * @param listener 必须实现 onToken(String)
     * @return 完整译文
     */
    external fun nativeTranslate(
        handle: Long,
        prompt: String,
        maxTokens: Int,
        temperature: Float,
        topP: Float,
        repeatPenalty: Float,
        listener: TokenListener,
    ): String

    /** 清空 KV cache（为下一次独立翻译做准备） */
    external fun nativeReset(handle: Long)

    /**
     * ⚡ v1.8.0-exp2 新增：取回上一次 [nativeTranslate] 的**真实性能数据**。
     *
     * ## 为什么需要它
     *
     * 历史上这些数据在 native 侧就算好了，但只通过 `LOGI` 打到 logcat，
     * Kotlin 拿不到 → App 里只能显示「用字符数估算的 token」。
     * 而字符数估算在中英两个方向**误差方向相反**（中文低估 2 倍、英文高估 1.6 倍），
     * 造成「中译英 prefill 慢一半」的显示假象（实测总耗时只差 1 秒多）。
     *
     * ## 返回格式
     *
     * `LongArray(4)`：
     * ```
     * [0] nPrompt       真实 prompt token 数（来自 llama_tokenize，不是估算）
     * [1] prefillMs     纯 prefill 耗时（毫秒）——只含模型跑 prompt 前向，
     *                   不含 JNI 字符串转换 / tokenize / 首 token 采样
     * [2] decodeTokens  实际生成 token 数（不含 EOG）
     * [3] decodeMs      生成阶段耗时（毫秒）
     * ```
     *
     * 若 handle 无效或从未翻译过，返回 `[0, 0, 0, 0]`（调用方据此判定「无数据」）。
     *
     * ⚠️ **必须紧跟在 [nativeTranslate] 返回后调用**，不能跨过一次新的
     * `nativeTranslate` 或 `nativeReset`，否则拿到的是后一次的数据（会被覆盖）。
     * 现有调用链都在 `jniLock` 内串行执行，天然满足。
     */
    external fun nativeLastPerf(handle: Long): LongArray

    /** 流式回调接口 —— JNI 通过反射按名查找 onToken 方法 */
    interface TokenListener {
        fun onToken(token: String)
    }
}