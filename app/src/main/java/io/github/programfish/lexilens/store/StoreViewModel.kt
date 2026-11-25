package io.github.programfish.lexilens.store

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.programfish.lexilens.core.store.CatalogLoader
import io.github.programfish.lexilens.core.store.DownloadProgress
import io.github.programfish.lexilens.core.store.InstallResult
import io.github.programfish.lexilens.core.store.ModelStore
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 模型管理页的状态。
 *
 * 这一页承担原 F3 的职责（E 阶段顺手做掉）：
 *  - 列出全部模型（OCR 两档 / 翻译四档）
 *  - 显示安装状态、大小、推荐标记
 *  - 一键下载（带进度环 + 降级提示）
 *  - 卸载
 */
class StoreViewModel(app: Application) : AndroidViewModel(app) {

    data class LogLine(val time: String, val text: String)

    /**
     * ⚡ v1.7.1：一次性提示。
     *
     * [ok] 决定图标与配色（成功绿勾 / 失败警告），跟翻译页的 ToastMessage 同风格。
     * 消费后由 UI 调 [consumeToast] 置空，避免旋转屏幕等重组时重复弹。
     */
    data class ToastMsg(val text: String, val ok: Boolean)

    data class UiState(
        val cards: List<ModelStore.Card> = emptyList(),
        val downloading: String? = null,
        val progress: DownloadProgress = DownloadProgress(),
        val usedBytes: Long = 0,
        val deviceRamGb: Int = 0,
        val logs: List<LogLine> = emptyList(),
        val error: String? = null,
        val ready: Boolean = false,
        /** ⚡ v1.7.1：待展示的一次性提示（已卸载 / 卸载失败） */
        val toast: ToastMsg? = null,
    )

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val store: ModelStore

    init {
        val catalog = CatalogLoader.fromAsset { name ->
            getApplication<Application>().assets.open(name)
        }
        store = ModelStore(
            getApplication<Application>().filesDir,
            catalog,
            // ⚡ v36：注入 APK 内置资源读取器 —— OCR 档位的字典文件从 assets 复制
            assetReader = { name ->
                getApplication<Application>().assets.open(name).use { it.readBytes() }
            },
        )

        // 设备内存（决定是否给"内存不足"警告）
        val ramGb = deviceRamGb()

        _state.update { it.copy(deviceRamGb = ramGb, ready = true) }
        refreshCards()

        // ⚡ v31【关键修复】订阅 ModelStore 的下载状态流
        //
        // 【原问题】store.install() 内部确实会实时更新 _downloading / _progress，
        //   但 ViewModel 从来没订阅它们，只在**开始前和结束后**各调一次 refreshCards()。
        //   结果：用户点"下载"→ UI 完全没反应（按钮不变、没有进度条）
        //        → 等下载完 → refreshCards() 一次 → 按钮突然变"已安装/卸载"。
        //
        // 【修复】把 _downloading + _progress 合并映射到 UiState，实时刷新。
        //   这样卡片上的 LinearProgressIndicator、百分比、当前源名都能动起来。
        viewModelScope.launch {
            combine(store.downloading, store.progress) { id, p ->
                id to p
            }.collect { (id, p) ->
                _state.update { it.copy(downloading = id, progress = p) }
                // 下载中：卡片要显示"下载中"状态 + 进度条，所以同步刷卡片
                // （cards() 里的 downloading 字段是快照，需要跟着 id 变化重建）
                _state.update { st -> st.copy(cards = store.cards()) }
            }
        }

        log("模型商店就绪，内置 ${catalog.all().size} 个模型")
        catalog.all().forEach {
            log("  ${it.id}  ${fmt(it.totalBytes)}${if (it.recommended) "  ⭐推荐" else ""}")
        }
    }

    private fun log(msg: String) {
        val t = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault())
            .format(java.util.Date())
        _state.update { it.copy(logs = (it.logs + LogLine(t, msg)).takeLast(300)) }
    }

    fun refreshCards() {
        store.refresh()
        _state.update {
            it.copy(cards = store.cards(), usedBytes = store.usedBytes())
        }
    }

    /** ⚡ v1.7.1：消费掉一次性提示（UI 弹过之后调用） */
    fun consumeToast() {
        _state.update { it.copy(toast = null) }
    }

    /**
     * 广播「模型库变了」。
     *
     * 抽成方法而不是各处直接 `_libraryChanged.tryEmit(Unit)`，是为了让
     * 安装 / 卸载 / 取消三条路径都走同一个出口 —— 少一处遗漏就少一次
     * 「卸载了但界面没变」的 bug。
     */
    private fun vmLibraryChanged() = _libraryChanged.tryEmit(Unit)



    // ---------------- 安装 / 卸载 ----------------

    /**
     * ⚡ v31：当前安装协程的 Job。
     *
     * 用户点「取消」时 cancel 它 —— 下载器内部每个读循环都有 ensureActive()，
     * 会立刻抛出 CancellationException 退出，然后 store.cancel() 清理 .part。
     */
    private var installJob: kotlinx.coroutines.Job? = null

    fun install(modelId: String) {
        // 已有任务在跑就不重复启动（防止连点）
        if (installJob?.isActive == true) return

        installJob = viewModelScope.launch {
            val spec = store.spec(modelId) ?: return@launch

            // ⚡ v31【交互修复】点击后立刻给反馈
            //
            // 【原问题】点"下载安装"→ 按钮毫无反应，要等 store.install() 内部
            //   走完"互斥检查/卸载旧模型/建目录"才设置 _downloading，
            //   这几百毫秒里 UI 完全静止，用户以为没点上。
            //   加上后续进度流也没接（见 init 里的修复），就一直没反应到最后。
            //
            // 【修复】先乐观地把状态置上（UI 立刻变"下载中"+ 显示 0% 进度条），
            //   真正的失败/成功由下面的结果覆盖。
            _state.update { it.copy(error = null, downloading = modelId) }
            log("开始安装 ${spec.name}（${fmt(spec.totalBytes)}）")

            try {
                // 日志通过回调实时刷到 UI
                val result = store.install(modelId) { line -> log(line) }

                when (result) {
                    is InstallResult.Success -> {
                        log("✅ ${spec.name} 安装成功")
                        // 通知翻译页重新扫描（否则首页仍显示"未找到模型"）
                        vmLibraryChanged()
                    }
                    is InstallResult.Failed -> {
                        log("❌ 安装失败：${result.reason}")
                        if (result.allSourceErrors.isNotBlank()) log("   源错误：${result.allSourceErrors}")
                        // ⚡ v29：同时打到 logcat，便于 adb 侧定位（UI 日志可能被刷掉）
                        android.util.Log.e(
                            "LexilensStore",
                            "install FAILED model=$modelId reason=${result.reason} " +
                                "sources=${result.allSourceErrors}",
                        )
                        _state.update { it.copy(error = "安装失败：${result.reason.lines().first()}") }
                    }
                    is InstallResult.Cancelled -> {
                        log("已取消")
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                // 用户点了「取消」—— 清理已在 cancelInstall() 里做完了
                throw e
            } finally {
                // 无论成功 / 失败 / 取消，都要把"下载中"状态收掉，
                // 否则按钮会永远卡在"下载中…"。
                _state.update { it.copy(downloading = null, progress = DownloadProgress()) }
                refreshCards()
            }
        }
    }

    /**
     * ⚡ v31 新增：取消下载。
     *
     * 顺序很重要：
     *  1. 先 cancel 协程（挡住在途写入）
     *  2. 再让 store 删 .part（若反过来，downloader 可能还在写，文件删不掉）
     */
    fun cancelInstall() {
        val id = _state.value.downloading ?: return
        installJob?.cancel()
        installJob = null
        store.cancel()
        _state.update { it.copy(downloading = null, progress = DownloadProgress()) }
        log("已取消下载 $id")
        refreshCards()
        vmLibraryChanged()
    }

    fun uninstall(modelId: String) {
        val spec = store.spec(modelId) ?: run {
            log("⚠ 卸载失败：清单里找不到模型 $modelId")
            return
        }
        log("正在卸载 ${spec.name} …")

        // ⚡ v1.7.2：彻底重做。
        //
        // 原实现（v1.7.1）只删 App 目录，然后 refresh()。**但 refresh 会重新扫
        // /sdcard 上手放的副本** —— 本机 /sdcard/SnapLingo/ 就躺着 470MB 的
        // Hy-MT2-1.8B-1.25Bit.gguf，于是卸载后 isInstalled 又是 true，
        // 卡片回到「已安装」，用户看到的就是"按了没反应"。
        //
        // 现在 store.uninstall 返回 UninstallReport，明确告知：
        //   - 从 App 目录删掉了多少
        //   - 用户手放的文件还在哪（我们不删，但要让他知道）
        val report = store.uninstall(modelId)

        refreshCards()
        vmLibraryChanged()

        // 组装提示：⚠️ v1.7.3 精简为**最多 2 行**。
        //
        // 【为什么】v1.7.2 的提示是 3 行（含完整路径），TopToast 限 3 行后
        //   仍然偏高，在刘海屏上顶部会被状态栏压住看不清。
        //   现在改成：**一行结论 + 一行补充**，路径等细节只进日志面板。
        val detail = when {
            report.reason != null ->
                "卸载失败：${report.reason}"

            // 真的删掉了
            report.removedSomething ->
                buildString {
                    append("已卸载 ${spec.name}（释放 ${fmt(report.removedInternal)}）")
                    if (report.keptExternal.isNotEmpty()) {
                        append("\n另有 ${report.keptExternal.size} 个手动文件未删，见日志")
                    }
                }

            // 最常见：App 目录本来就没有，全是外部副本
            report.onlyExternalLeft ->
                "该模型在 App 目录里不存在\n文件仍在 ${report.keptExternal.first().parent}"

            else -> "该模型未安装"
        }

        // 完整信息（含每个文件路径）只写日志，不占提示空间
        log(
            buildString {
                append(detail.replace("\n", " ｜ "))
                if (report.keptExternal.isNotEmpty()) {
                    append("  ⟵ 未删除：")
                    append(report.keptExternal.joinToString { it.absolutePath })
                }
            }
        )
        _state.update { it.copy(toast = ToastMsg(detail, ok = report.reason == null && !report.onlyExternalLeft)) }
    }
    /**
     * 是否内存不足（仅警告，不阻止）
     */
    fun warnLowRam(card: ModelStore.Card): Boolean =
        card.spec.minRamGb > 0 &&
                _state.value.deviceRamGb > 0 &&
                _state.value.deviceRamGb < card.spec.minRamGb

    /**
     * ⚡ v1.7.4 新增：**真正删除** `/sdcard` 上的外部模型文件。
     *
     * ## 为什么单独一个方法
     *
     * [uninstall] 只删 App 私有目录（那是我们的），外部文件是**用户的**，
     * 默认不碰。但 v1.7.3 的结果是：模型只在外部时，用户点「卸载」
     * 什么都不发生 → 「怎么点都卸不掉」。
     *
     * 现在 UI 对「只在外部」的卡片显示「删除外部文件」按钮，
     * 点击后走这里 —— 这是**真的会删**的路径。
     *
     * ## 为什么不需要二次确认弹窗（由 UI 层负责）
     *
     * 这里只负责删。确认对话框在 UI（[StoreScreen]）里，因为
     * ViewModel 不该关心「怎么问用户」。
     */
    fun deleteExternal(modelId: String) {
        val spec = store.spec(modelId) ?: run {
            log("⚠ 删除失败：清单里找不到模型 $modelId")
            return
        }
        log("正在删除外部文件 ${spec.name} …")

        val removed = store.deleteExternal(modelId)

        refreshCards()
        vmLibraryChanged()

        val detail = if (removed > 0) {
            "已删除外部文件（释放 ${fmt(removed)}）"
        } else {
            "外部文件已不存在（可能已被你手动删除）"
        }
        log("$detail  ⟵ $modelId")
        _state.update { it.copy(toast = ToastMsg(detail, ok = true)) }
    }

    /**
     * ⚡ v31：ViewModel 被销毁时（退出 App / 系统回收）自动丢弃半截下载。
     *
     * 用户补充需求：「假如突然返回，下载途中是可以取消的，取消之后默认把下载一半的删掉」。
     * 这里保证「意外离开」也不会留下无用的 .part 垃圾。
     * 注意：viewModelScope 会在 onCleared 之后才真正取消，所以清理要在之前做。
     */
    override fun onCleared() {
        if (_state.value.downloading != null) {
            installJob?.cancel()
            store.cancel()   // 删掉 .part + modelDir 半成品
        }
        super.onCleared()
    }

    // ---------------- 工具 ----------------

    private fun deviceRamGb(): Int {
        val am = getApplication<Application>()
            .getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager
        val info = android.app.ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        return (info.totalMem / 1073741824L).toInt()
    }

    fun fmt(bytes: Long): String = when {
        bytes >= 1073741824L -> "%.2f GB".format(bytes / 1073741824.0)
        bytes >= 1048576L -> "%.1f MB".format(bytes / 1048576.0)
        else -> "%.0f KB".format(bytes / 1024.0)
    }

        /**
     * ⚡ v1.7.1：一次“模型库变更”事件。
     *
     * ## 为什么需要它
     *
     * `StoreViewModel`（商店页）和 `DebugViewModel`（翻译页 / 设置页）是**两个
     * 完全独立的 ViewModel**，各自持有自己的状态：
     * - 商店卸载只调 `refreshCards()` → 只刷新**商店卡片**
     * - 翻译页的 `modelsFound`（模型列表 / 当前选中 / OCR 档位）**从来不会更新**
     *
     * 结果就是用户看到的现象：商店里点卸载 → 文件真的删了 → 但设置页还写着
     * `model.gguf`、`PP-OCRv6 small (0 B)`，好像没生效。
     *
     * `MainActivity` 观察这个 flow，收到后调 `vm.refreshModels()` 重新扫描，
     * 两个 ViewModel 的状态就同步了。
     *
     * 用 `MutableSharedFlow(replay = 0)`：
     * - 不需要重放（订阅者只关心“刚刚变了”）
     * - `extraBufferCapacity = 1` 防止 emit 时没有订阅者而挂起
     */
    private val _libraryChanged = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** 模型库变更信号（安装完成 / 卸载完成）。UI 层订阅它来联动刷新。 */
    val libraryChanged: SharedFlow<Unit> = _libraryChanged.asSharedFlow()
}
