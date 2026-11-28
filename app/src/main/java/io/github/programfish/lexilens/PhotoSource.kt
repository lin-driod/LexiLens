package io.github.programfish.lexilens

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import java.io.File
import kotlin.math.max
import androidx.core.graphics.scale

/**
 * ⚡ v37：图片来源统一入口
 *
 * ## 为什么需要这一层
 *
 * 以前只有一条路：`contentResolver.openInputStream(uri)` → `BitmapFactory.decodeStream`。
 * 相册里的图大多已经"物理旋转过"，所以看不出问题。
 *
 * 但**相机拍的照片不一样**：传感器是横着装的，竖着拍时像素其实是横的，
 * 相机 App 只在 EXIF 里写一个 `Orientation = ROTATE_90` 标记，让看图软件自己转。
 * `BitmapFactory` **不读 EXIF**，于是我们拿到一张躺倒 90° 的图：
 *
 * ```
 * 实际存的像素          我们希望的结果
 * ┌──────────┐          ┌───┐
 * │ 你好世界  │  旋转90° │ 你 │
 * └──────────┘   ────→  │ 好 │
 *                       │ 世 │
 *                       │ 界 │
 *                       └───┘
 * ```
 *
 * 对 OCR 是致命的：det 模型按行找文本框，躺倒后整页文字变成"竖排"，
 * 要么检不出框，要么检出来全是垃圾。**所以必须在这里按 EXIF 转正。**
 */
object PhotoSource {

    /** 相机原图落盘目录：filesDir/photos/（不进媒体库，拍完即用，用后即删） */
    private const val PHOTO_DIR = "photos"

    /** FileProvider authority，必须和 AndroidManifest.xml 里 `\${applicationId}.fileprovider` 一致 */
    private fun authority(ctx: Context): String = "${ctx.packageName}.fileprovider"

    /**
     * 当前相机照片的固定落盘位置。
     *
     * ⚡ v37 为什么用**固定文件名**而不是时间戳：
     *
     * 相机是内存大户。我们 App 退到后台时很可能被系统回收（用户之前就观察到
     * 进程 oom_adj 从 700 变 0 反复变化）。若"照片存到哪个文件"只记在 UI 的
     * `remember` 里，进程一死回来就丢了，照片还在盘上但没人知道路径。
     *
     * 用固定名 `capture.jpg` 之后，**路径本身就是可重算的**，不依赖任何状态：
     * 拍完回来直接读这个文件即可。同时也天然保证「同一时刻只有一张待处理照片」。
     */
    fun captureFile(ctx: Context): File = File(File(ctx.filesDir, PHOTO_DIR), "capture.jpg")

    /**
     * ⚡ v38：**已转正**的原图落盘位置，供裁切使用。
     *
     * ## 为什么要把原图存盘
     *
     * 裁切必须能"反复裁"。如果裁错了想重来，就得重新拿原图；而原图若只存在内存里，
     * 一张 4000×3000 就常驻 **48MB**，用户会看到"我只拍了一张照片怎么涨了 50MB"。
     *
     * 存盘之后：内存里只留一张长边 1280 的预览（约 5MB），真正的原图像素
     * **按需从磁盘解码**（见 [cropRegion]）。
     *
     * ## 为什么存的是"转正后"的图而不是原始文件
     *
     * 原始文件的像素可能是躺倒的，方向信息在 EXIF 里。裁切框坐标是按"看到的图"算的，
     * 如果存原始文件，`BitmapRegionDecoder` 拿到的是躺倒像素，裁切框会整个错位。
     * 存转正后的图 → 磁盘像素 = 用户看到的像素，**坐标天然对齐，不用再换算方向**。
     */
    fun sourceFile(ctx: Context): File = File(File(ctx.filesDir, PHOTO_DIR), "source.jpg")

    /**
     * 为「拍一张新照片」准备一个落盘目标。
     *
     * 返回值是要传给相机 App 的 `content://` URI；对应的 File 用来事后读盘。
     *
     * ⚠️ 每次拍照前先清空旧文件：照片只是"喂给 OCR 的临时素材"，
     *    OCR 结束后就用不上了，留着只会白占空间（一张 4000×3000 约 3~5MB）。
     */
    fun createCaptureTarget(ctx: Context): Pair<Uri, File> {
        val dir = File(ctx.filesDir, PHOTO_DIR).apply { mkdirs() }

        // ⚡ v38【重要】只删 capture.jpg，**绝不能清空整个目录**。
        //
        // 【v37 的 bug】原来这里写的是 `dir.listFiles()?.forEach { it.delete() }`，
        //   那时目录里只有 capture.jpg，所以没问题。
        //   但现在多了 source.jpg（原图存档），清空目录会导致：
        //   用户已经有一张图 → 点「重拍」→ 在相机里按返回取消 → 
        //   **原来的图被删了，但 UI 还显示着它**，接着点 OCR 就报"图片读取失败"。
        //
        //   只删 capture.jpg 就没有这个副作用。
        //   （如果是相册导入的第一张图，capture.jpg 本来就不存在，
        //     delete() 返回 false，无害。）
        runCatching { captureFile(ctx).delete() }

        val file = captureFile(ctx)
        val uri = FileProvider.getUriForFile(ctx, authority(ctx), file)
        return uri to file
    }

    /**
     * 解码 + EXIF 方向矫正。
     *
     * 为什么不先判断再转？因为 EXIF 可能缺失、可能乱写，
     * 先用库读出来，只有真的需要转才动 Bitmap（旋转会复制一份像素，很贵）。
     */
    fun decode(ctx: Context, uri: Uri): Bitmap? {
        return runCatching { decodeFrom(ctx, uri) }.getOrNull()
    }

    /** 直接读文件（相机原图已知路径时用，避开 contentResolver 开销） */
    fun decode(file: File): Bitmap? {
        return runCatching { decodeFromFile(file) }.getOrNull()
    }

    /**
     * ⚡ v38：解码**已经转正过**的图，**明确不做 EXIF 旋转**。
     *
     * ## 为什么必须单独有一个方法
     *
     * [decode] 会读 EXIF 并旋转。但 `source.jpg` 是用 `Bitmap.compress` 写出来的 ——
     * 它的**像素已经是正的**，若再走 [decode]，一旦文件里恰好带着原图的 EXIF
     * （某些 ROM 的 JPEG 编码器会保留），就会**二次旋转**，裁切框整体错位 90°。
     *
     * 这里用 `decodeFile` 直接解，绝不碰方向信息。
     */
    fun decodeStraight(file: File): Bitmap? {
        if (!file.exists() || file.length() == 0L) return null
        return runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()
    }

    private fun decodeFrom(ctx: Context, uri: Uri): Bitmap? {
        // EXIF 要从原始输入流读；BitmapFactory 也要同一份流，所以开两次
        val orientation = ctx.contentResolver.openInputStream(uri)?.use { readOrientation(it) }
            ?: ExifInterface.ORIENTATION_NORMAL

        val raw = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
            ?: return null

        return applyOrientation(raw, orientation)
    }

    private fun decodeFromFile(file: File): Bitmap? {
        if (!file.exists() || file.length() == 0L) return null

        val orientation = runCatching { readOrientation(file.absolutePath) }
            .getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val raw = BitmapFactory.decodeFile(file.absolutePath) ?: return null
        return applyOrientation(raw, orientation)
    }

    private fun readOrientation(input: java.io.InputStream): Int =
        runCatching { ExifInterface(input).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
            .getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    private fun readOrientation(path: String): Int =
        ExifInterface(path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)

    /**
     * 按 EXIF 把像素转正。
     *
     * 注意 `ORIENTATION_TRANSPOSE` / `ORIENTATION_TRANSVERSE` 这两种是 **镜像 + 旋转**，
     * 不能只用 rotate，否则会得到左右颠倒的图（文字镜像，OCR 一样认不出）。
     */
    private fun applyOrientation(src: Bitmap, orientation: Int): Bitmap {
        if (orientation == ExifInterface.ORIENTATION_NORMAL ||
            orientation == ExifInterface.ORIENTATION_UNDEFINED
        ) {
            return src
        }

        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
            else -> return src
        }

        return runCatching {
            val rotated = Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
            // 旋转产生的是新对象，旧的原图要主动回收（native 像素）
            if (rotated !== src) src.recycle()
            rotated
        }.getOrDefault(src)
    }

    /** OCR 用完、或换图时清理临时照片 */
    fun clearCaptures(ctx: Context) {
        runCatching {
            File(ctx.filesDir, PHOTO_DIR).listFiles()?.forEach { it.delete() }
        }
    }

    // ---------------- ⚡ v38：裁切支持 ----------------

    /** 预览图长边上限。1280 时一张 1280×960 约 5MB，够看清文字，又不至于太重。 */
    private const val PREVIEW_MAX_SIDE = 1280

    /**
     * 把转正后的原图落盘，并返回**小预览图**。
     *
     * 返回的 Bitmap 只用于 UI 显示与裁切框参考，**不用于 OCR**。
     * 原图像素一律通过 [cropRegion] 从磁盘按需读取。
     *
     * @return (预览图, 原图宽, 原图高)，失败返回 null
     */
    fun prepareSource(ctx: Context, full: Bitmap): Triple<Bitmap, Int, Int>? {
        return runCatching {
            val w = full.width
            val h = full.height

            // ① 原图落盘（JPEG 质量 95：OCR 对压缩伪影敏感，不能压太狠）
            val target = sourceFile(ctx)
            target.parentFile?.mkdirs()
            java.io.FileOutputStream(target).use { out ->
                full.compress(Bitmap.CompressFormat.JPEG, 95, out)
            }

            // ② 生成小预览（内存里只留这个）
            val maxSide = max(w, h)
            val preview = if (maxSide <= PREVIEW_MAX_SIDE) {
                // 原图本来就不大，直接复用；但 full 还要被回收，所以复制一份
                full.copy(Bitmap.Config.ARGB_8888, false)
            } else {
                val r = PREVIEW_MAX_SIDE.toFloat() / maxSide
                full.scale(
                    (w * r).toInt().coerceAtLeast(1),
                    (h * r).toInt().coerceAtLeast(1),
                )
            }
            Triple(preview, w, h)
        }.getOrNull()
    }

    /**
     * ⚡ v1.8.0：封装 `BitmapRegionDecoder.newInstance(String, boolean)`。
     *
     * 该重载在 API 31 起被标记废弃，官方推荐 `newInstance(ParcelFileDescriptor, boolean)`。
     * **为什么正式版仍然用旧重载：**
     * 新重载要求 API 31+，而本项目 minSdk = 26。若改用新重载，
     * 必须写 `if (Build.VERSION.SDK_INT >= 31) { 新 } else { 旧 }` 双分支，
     * 但两条分支的行为完全一致（内部都走 native region decoder），
     * 增加 30 行代码 + 一条 API 分支，换来的只是「消除一个警告」。
     *
     * 旧重载在 API 26~35 上全部可用且行为稳定，Google 只是「推荐」而非「移除」。
     * → 决定：保留旧重载，显式抑制这条警告。将来若 minSdk 提升到 31，再一次性切换。
     */
    @Suppress("DEPRECATION")
    private fun newRegionDecoder(path: String): android.graphics.BitmapRegionDecoder =
        android.graphics.BitmapRegionDecoder.newInstance(path, false)

    /**
     * 从磁盘按区域解码原图（`BitmapRegionDecoder` 会**只解码这块像素**）。
     *
     * ## 为什么用 RegionDecoder 而不是先 decode 整图再 createBitmap
     *
     * 后者要先解出整张 4000×3000 = 48MB，再切一小块，最后丢掉 48MB ——
     * 峰值内存毫无意义地飙一下，在老机器上直接 OOM。
     *
     * RegionDecoder 是流式解码：只把需要的 MCU 行解出来。裁一块 1000×800 的
     * 文本区域，实际只处理约 3MB 像素。
     *
     * @param rect 裁切区域，坐标基于**原图像素**（不是预览图！）
     * @return 裁切后的 Bitmap，失败返回 null
     */
    fun cropRegion(ctx: Context, rect: android.graphics.Rect): Bitmap? {
        val file = sourceFile(ctx)
        if (!file.exists() || file.length() == 0L) return null

        return runCatching {
            // ⚡ v1.8.0：删掉原来的 `?: return null`：
            //   1. `newInstance` 在 API 26+ 声明为非空返回（Kotlin 侧看到的是 platform type），
            //      编译器已警告 "Elvis operator always returns the left operand"
            //   2. 更危险的是——它在 `runCatching {}` 的 lambda 里，
            //      旧版 Kotlin 的 `return` 会**非局部返回**，直接跳出整个函数，
            //      而不是返回 null 给 runCatching。语义上容易误读。
            val decoder = newRegionDecoder(file.absolutePath)
            try {
                val opts = BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                    // 允许对超大图降采样，但裁切区域通常不大，这里不强降
                }
                decoder.decodeRegion(rect, opts)
            } finally {
                decoder.recycle()
            }
        }.getOrNull()
    }

}