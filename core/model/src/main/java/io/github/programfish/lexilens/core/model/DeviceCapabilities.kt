package io.github.programfish.lexilens.core.model

/**
 * 设备能力探测与线程数策略 —— ⚡ v1.7.0 新增。
 *
 * ## 为什么抽出来
 *
 * `LlamaTranslator`（MT 推理）和 `OrtModelBase`（OCR 推理）原来**各自写了一份
 * 完全相同的线程数计算逻辑**：
 *
 * ```kotlin
 * val cores = Runtime.getRuntime().availableProcessors()
 * val threads = when {
 *     cores >= 8 -> 6
 *     cores >= 6 -> 4
 *     cores >= 4 -> 3
 *     else -> 2
 * }
 * ```
 *
 * 两份代码一旦要调整（比如做 H7 性能模式），就必须改两处，极易漏一处。
 * 现在统一收到这里，两个模块都依赖 `:core:model`，天然可用。
 *
 * ## 为什么是这个数值
 *
 * 实测设备（8 核）拓扑：
 * ```
 * cpu0~3  Cortex-A510  2.00GHz   小核 ×4
 * cpu4~6  Cortex-A710  2.85GHz   大核 ×3
 * cpu7    Cortex-X2    3.25GHz   超大核 ×1
 * ```
 *
 * 8 核只用 6 线程，原因是：
 * - **必须留核给 UI 和系统**，否则推理时界面掉帧、输入法卡顿
 * - **小核参与 matmul 会拖慢整体**：线程同步要等最慢的那个，
 *   2.0GHz 的小核会把 3.25GHz 的超大核拖到同一节奏
 * - 6 是 llama.cpp 在 8 核 ARM 上的经验甜蜜点（实测 4→6 有提升，6→8 反而略降）
 *
 * 4 核 / 6 核设备同理按比例留出余量。
 */
object DeviceCapabilities {

    /**
     * 推理应使用的线程数。
     *
     * 结果为 CPU 核数的一个"留余量"映射：
     * ```
     * 8 核及以上 → 6
     * 6 核       → 4
     * 4 核       → 3
     * 其他       → 2
     * ```
     */
    val recommendedThreads: Int by lazy {
        val cores = Runtime.getRuntime().availableProcessors()
        when {
            cores >= 8 -> 6
            cores >= 6 -> 4
            cores >= 4 -> 3
            else -> 2
        }
    }

    /** CPU 核数（诊断日志用） */
    val cpuCores: Int get() = Runtime.getRuntime().availableProcessors()

    /**
     * CPU 是否支持 `asimddp`（ARMv8.2-A 的 SDOT/UDOT 指令，即 DOTPROD）。
     *
     * 从 `/proc/cpuinfo` 的 `Features:` 行读取。这是 Linux/Android 的标准暴露方式，
     * 不依赖 native 侧 `getauxval`（我们的 `.so` 有意不链接 libc 辅助函数）。
     *
     * ## 为什么这个判断很重要
     *
     * ggml 的量化 kernel 在编译期由 `__ARM_FEATURE_DOTPROD` 决定走哪条路径：
     * - 有 DOTPROD → 单条 `sdot` 指令（快一倍）
     * - 没有       → `vmull + vpaddl` 标量循环（慢一倍）
     *
     * 我们编了两份 `.so`，靠这个判断选加载哪一份。详见 `LlamaJni.loadMtBest()`。
     *
     * 结果缓存 —— `/proc/cpuinfo` 不会变，没必要每次读。
     */
    val supportsDotProd: Boolean by lazy {
        runCatching {
            java.io.File("/proc/cpuinfo").useLines { lines ->
                lines.firstOrNull { it.startsWith("Features") }
                    ?.substringAfter(':')
                    ?.split(' ')
                    ?.any { it == "asimddp" } == true
            }
        }.getOrDefault(false)
    }

    /**
     * 是否支持 i8mm（ARMv8.6 INT8 矩阵乘）。
     *
     * 暂未用于 `.so` 选择（我们的 v82 版把 i8mm 编进同一份，
     * armv8.2 设备上 i8mm 指令不会被生成到热点路径），
     * 保留给 H7 性能模式做更细的档位划分。
     */
    val supportsI8mm: Boolean by lazy {
        runCatching {
            java.io.File("/proc/cpuinfo").useLines { lines ->
                lines.firstOrNull { it.startsWith("Features") }
                    ?.substringAfter(':')
                    ?.split(' ')
                    ?.any { it == "i8mm" } == true
            }
        }.getOrDefault(false)
    }
}