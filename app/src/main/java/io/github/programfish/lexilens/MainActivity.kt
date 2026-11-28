package io.github.programfish.lexilens

import android.app.Activity
import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.programfish.lexilens.store.StoreScreen
import io.github.programfish.lexilens.store.StoreViewModel
import io.github.programfish.lexilens.ui.LexilensApp
import io.github.programfish.lexilens.ui.nav.TopDestination
import io.github.programfish.lexilens.ui.screen.LogEntry
import io.github.programfish.lexilens.ui.screen.SettingsScreen
import io.github.programfish.lexilens.ui.screen.ThemeMode
import io.github.programfish.lexilens.ui.screen.TranslateScreen
import io.github.programfish.lexilens.ui.screen.TranslateUiState
import io.github.programfish.lexilens.ui.theme.LexilensTheme

/**
 * ⚡ v1.0：正式应用入口
 *
 * 旧版是一个 743 行的调试面板（3 个 Tab 平铺所有控件）。
 * v1.0 重构成标准 App 结构：
 *
 * ```
 * MainActivity          ← 只负责：主题、相机/相册 launcher、装配页面
 *   └── LexilensApp    ← 骨架：AppBar + NavigationBar + FAB
 *         ├── TranslateScreen   （首页，OCR + 翻译）
 *         ├── StoreScreen       （模型商店，E 阶段已有，换皮）
 *         ├── SettingsScreen    （设置，含日志/内存/外观）
 *         └── CropScreen        （裁切，全屏接管）
 * ```
 *
 * ## 为什么相机 launcher 留在这里
 *
 * `rememberLauncherForActivityResult` 必须挂在 Activity 级别
 * （要绑定 ActivityResultRegistry）。放到 Screen 里会多一层传递，
 * 而且裁切页/设置页打开时也要能启动相机，所以放在最顶层最省事。
 */
class MainActivity : ComponentActivity() {

    private val vm: DebugViewModel by viewModels()
    private val storeVm: StoreViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // ⚡ v1.0.1【关键修复】必须显式开启 edge-to-edge。
        //
        // 【为什么】`targetSdk = 35` 只在 Android 15+ **强制** edge-to-edge，
        //   在 Android 14 及以下**不会**。于是同一份代码在两种系统上表现不同：
        //   - Android 15：内容画到状态栏底下 → 顶栏必须避让 inset（我们已处理）
        //   - Android 14：系统自动给状态栏留白 → 顶栏白留了一层，间距怪异
        //
        // 调 enableEdgeToEdge() 后，两种系统统一成"画到系统栏底下"，
        //   inset 处理逻辑（TopAppBar / windowInsetsPadding）成为唯一真相。
        //
        // 注意：这个调用本身不改图标颜色 —— 那是下面 SideEffect 干的事。
        enableEdgeToEdge()

        setContent {
            val appearance by vm.appearance.collectAsStateWithLifecycle()
            val darkTheme = when (appearance.themeMode) {
                "light" -> false
                "dark" -> true
                else -> isSystemInDarkTheme()
            }

            // ⚡ v1.0.1：状态栏 / 导航栏图标颜色必须跟着**我们自己的主题**走，
            // 而不是跟着系统深色模式走。
            //
            // 【坑】enableEdgeToEdge() 的默认策略是"按系统深色模式决定图标黑白"。
            //   但我们的 App 支持"强制深色主题" —— 系统是浅色、App 是深色时，
            //   状态栏底下是深色背景，系统却给黑色图标 → 完全看不见。
            val view = LocalView.current
            val window = (view.context as? Activity)?.window
            if (window != null) {
                SideEffect {
                    val controller = WindowCompat.getInsetsController(window, view)
                    // 浅色背景 → 需要深色（黑）图标；深色背景 → 需要浅色（白）图标
                    controller.isAppearanceLightStatusBars = !darkTheme
                    controller.isAppearanceLightNavigationBars = !darkTheme
                }
            }

            LexilensTheme(
                darkTheme = darkTheme,
                dynamicColor = appearance.dynamicColor,
            ) {
                Surface(color = MaterialTheme.colorScheme.background) {
                    LexilensRoot(vm = vm, storeVm = storeVm, appearance = appearance)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // 从「所有文件访问」设置页回来时重新检查权限
        vm.onResumeCheck()
    }
}

@Composable
private fun LexilensRoot(
    vm: DebugViewModel,
    storeVm: StoreViewModel,
    appearance: DebugViewModel.Appearance,
) {
    val s by vm.state.collectAsStateWithLifecycle()
    // ⚡ v1.4：设置页要显示模型占用空间，所以这里也要订阅商店状态
    val storeState by storeVm.state.collectAsStateWithLifecycle()
    val ctx = LocalContext.current

    // ---------------- 页面切换状态 ----------------
    var tab by remember { mutableStateOf(TopDestination.TRANSLATE) }
    var settingsOpen by remember { mutableStateOf(false) }
    var memoryInfo by remember { mutableStateOf("") }

    // ---------------- ⚡ v1.7.1：模型库变更联动 ----------------
    //
    // 【问题】StoreViewModel（商店）和 DebugViewModel（翻译页/设置页）互相独立。
    //   商店里卸载模型只调 refreshCards()，翻译页的 modelsFound 从来不会更新，
    //   于是设置页还显示已经删掉的 model.gguf —— 用户以为卸载没生效。
    //
    // 【修法】商店在安装/卸载完成后 emit 一次，这里收到就重新扫描。
    //   用 LaunchedEffect(Unit) 而不是直接 collectAsState：这个信号是"事件"不是"状态"，
    //   不需要保留最后一次的值。
    LaunchedEffect(Unit) {
        storeVm.libraryChanged.collect {
            vm.refreshModels()
            vm.logPublic("模型库已变更，已重新扫描")
        }
    }

    // ---------------- 商店页的一次性提示 ----------------
    // ⚡ v1.7.1：卸载成功/失败后给用户明确反馈（原来是静默的）
    val storeToast = storeState.toast
    LaunchedEffect(storeToast) {
        if (storeToast != null) {
            vm.toastPublic(storeToast.text)
            storeVm.consumeToast()
        }
    }

    // ---------------- 相册 ----------------
    val pickLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri -> uri?.let { vm.pickImage(it) } }

    // ---------------- 系统相机 ----------------
    val cameraLauncher = rememberLauncherForActivityResult(
        TakePictureWithPermission()
    ) { ok ->
        if (ok) vm.onPhotoCaptured(PhotoSource.captureFile(ctx)) else vm.onPhotoCaptured(null)
    }
    val launchCamera: () -> Unit = {
        runCatching {
            val (uri, _) = PhotoSource.createCaptureTarget(ctx)
            cameraLauncher.launch(uri)
        }.onFailure { vm.logPublic("无法启动相机：${it.message}") }
        Unit
    }

    // ---------------- 裁切页（全屏接管）----------------
    val preview = s.imageBitmap
    val cropContent: @Composable () -> Unit = {
        if (preview != null) {
            CropScreen(
                preview = preview,
                sourceWidth = s.sourceWidth,
                sourceHeight = s.sourceHeight,
                initial = s.cropRect,
                onConfirm = { vm.applyCrop(it) },
                onCancel = { vm.cancelCrop() },
                onResetFull = { vm.clearCrop() },
            )
        }
    }

    // ---------------- 首页 ----------------
    val translateContent: @Composable () -> Unit = {
        TranslateScreen(
            state = TranslateUiState(
                imageBitmap = s.imageBitmap,
                busy = s.busy || s.loading,
                // ⚡ v1.0.2：翻译进行中 —— 只让翻译按钮转圈，避免 OCR 时误转
                translating = s.translating,
                ocrLoaded = s.ocrLoaded,
                mtLoaded = s.mtLoaded,
                // ⚡ v1.1：三态徽章需要区分「还没加载」和「加载失败」
                ocrLoadFailed = s.ocrLoadFailed,
                mtLoadFailed = s.mtLoadFailed,
                hasSource = s.hasSource,
                hasCrop = s.cropRect != null,
                cropRect = s.cropRect?.let {
                    androidx.compose.ui.geometry.Rect(it.left, it.top, it.right, it.bottom)
                },
                ocrDone = s.manualText.isNotBlank() || s.ocrRawText.isNotBlank(),
                manualText = s.manualText,
                ocrTiming = s.ocrTiming,
                translation = s.translation,
                mtTiming = s.mtTiming,
                error = s.error,
                sourceWidth = s.sourceWidth,
                sourceHeight = s.sourceHeight,
                hasModelOnDisk = s.modelsFound?.allReady == true,
                directionLabel = "${s.langPair.from.code.uppercase()} → ${s.langPair.to.code.uppercase()}",
                // ⚡ v1.0.1：OCR 逐行结果（v1.0 只在 UiState 里存着，UI 没读）
                ocrLines = s.ocrLines,
            ),
            onCapture = launchCamera,
            onPickGallery = { pickLauncher.launch("image/*") },
            onStartCrop = { vm.startCrop() },
            onClearCrop = { vm.clearCrop() },
            onRunOcr = { vm.runOcr() },
            onToggleDirection = { vm.toggleDirection() },
            onManualTextChange = { vm.updateManualText(it) },
            onTranslate = { vm.runTranslate() },
            onLoadOcr = { vm.loadOcr() },
            onLoadMt = { vm.loadMt() },
            // ⚡ v1.0.1：自动检测主语言（v1.0 丢失）
            onAutoDetectLang = { vm.autoDetectLang() },
            // ⚡ v1.0.1：复制译文（v1.0 丢失，ClipboardManager 已完全不被引用）
            onCopyTranslation = {
                val cm = ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                    as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText("译文", s.translation))
            },
            // ⚡ v1.0.2：清空输入 + 译文 + 图片
            onClearAll = { vm.clearAll() },
            // ⚡ v1.4.3：只删图片（保留已识别的文字与译文）
            onClearImage = { vm.clearImage() },
        )
    }

    // ---------------- 模型商店 ----------------
    val storeContent: @Composable () -> Unit = {
        StoreScreen(storeVm)
    }

    // ---------------- 设置 ----------------
    val settingsContent: @Composable () -> Unit = {
        SettingsScreen(
            themeMode = when (appearance.themeMode) {
                "light" -> ThemeMode.LIGHT
                "dark" -> ThemeMode.DARK
                else -> ThemeMode.SYSTEM
            },
            onThemeModeChange = { vm.setThemeMode(it.name.lowercase()) },
            dynamicColor = appearance.dynamicColor,
            onDynamicColorChange = { vm.setDynamicColor(it) },
            logs = s.logs.mapIndexed { i, it -> LogEntry(i, it.time, it.text) },
            onClearLogs = { vm.clearLogs() },
            onCheckMemory = { vm.checkMemory() },
            onReleaseAll = { vm.releaseAll() },
            onReleaseOcr = { vm.releaseOcr() },
            onReleaseMt = { vm.releaseMt() },
            memoryInfo = memoryInfo,
            versionName = BuildConfig.VERSION_NAME,
            // ⚡ v1.0.1：补回 v1.0 重构时漏掉的模型管理入口
            ocrOptions = s.ocrOptions,
            selectedOcr = s.selectedOcrName,
            onSelectOcr = { vm.selectOcr(it) },
            ggufOptions = s.ggufOptions,
            selectedGguf = s.selectedGgufName,
            selectedGgufPath = s.selectedGgufPath,
            onSelectGguf = { vm.selectGguf(it) },
            modelsReady = s.modelsFound?.allReady == true,
            onRefreshModels = { vm.refreshModels() },
            // ⚡ v1.0.1：补回存储权限引导。首次装机没这个入口就直接不可用。
            hasStoragePermission = s.hasStoragePermission,
            onRequestStoragePermission = { vm.requestStoragePermission() },
            // ⚡ v1.4：存储占用（从模型商店移来）
            usedBytesText = storeVm.fmt(storeState.usedBytes),
            deviceRamGb = storeState.deviceRamGb,
            onRefreshUsedBytes = { storeVm.refreshCards() },
            onBack = { settingsOpen = false },
        )
    }

    // 内存自检结果：从最新日志里捞含 RSS 的行
    LaunchedEffect(s.logs) {
        val last = s.logs.lastOrNull { it.text.contains("RSS") || it.text.startsWith("内存") }
        if (last != null) memoryInfo = "${last.time}  ${last.text}"
    }

    // ⚡ v1.5.4：切回「翻译」页时自动重扫模型文件。
    //
    // 用户反馈：「我刚刚从模型商店下载好模型之后，它都没识别到，还得我把软件
    // 大退一下，再重新加载进来，它才能识别。」
    //
    // 根因：`onResume()` 只在 Activity 从后台回到前台时触发。而在
    // 「翻译」↔「模型商店」之间切换只是**同一个 Activity 内的 tab 变化**，
    // Activity 生命周期完全没变，`onResume()` 不会重跑 ——
    // 于是商店里新下载的模型对首页完全不可见。
    //
    // 修法：`LaunchedEffect(tab)` 监听 tab 变化，只要切到 TRANSLATE 就重扫一次。
    // 为什么不是切到 STORE 时扫？因为用户下载完是往「回翻译页」走的，
    // 在回到翻译页这一刻扫才正好能把新文件读进来。
    LaunchedEffect(tab) {
        if (tab == TopDestination.TRANSLATE) {
            vm.refreshModels()
        }
    }

    LexilensApp(
        currentTab = tab,
        onTabChange = { tab = it },
        settingsOpen = settingsOpen,
        onOpenSettings = { settingsOpen = true },
        cropping = s.cropping && preview != null,
        translateContent = translateContent,
        storeContent = storeContent,
        settingsContent = settingsContent,
        cropContent = cropContent,
        // ⚡ v1.0.2：有图时不再隐藏 FAB —— 新版首页把「拍照/相册」放进了输入框右下角，
    //   FAB 会和那对小按钮重复且互相遮挡。改为始终不显示 FAB。
    showFab = false,
        onFabClick = launchCamera,
        fabLabel = "拍照",
        // ⚡ v1.0.2：把 ViewModel 的一次性提示（释放引擎结果等）传给骨架弹 Snackbar
        toastText = s.toast?.text,
        onToastShown = { s.toast?.let { vm.consumeToast(it.id) } },
        // ⚡ v1.1：AppBar 上的扫把按钮 → 一键释放全部引擎
        onReleaseAll = { vm.releaseAll() },
        // ⚡ v1.4.3：只在商店页显示「刷新」图标
        // ⚡ v1.5.4：翻译页也加上刷新，但语义不同 ——
        //
        //   用户反馈：「首页也添加一个刷新功能吧。因为我刚刚从模型商店下载好模型
        //   之后，它都没识别到，还得我把软件大退一下，再重新加载进来，它才能识别。」
        //
        //   根因：`onResume()` 只在 Activity 回到前台时触发，而从「商店」页返回
        //   「翻译」页只是**同一个 Activity 内的 tab 切换**，`onResume` 不会重跑。
        //   所以刚下载完的模型扫不到，必须杀进程重来。
        //
        //   商店页刷新 = 重读卡片列表（storeVm.refreshCards）
        //   翻译页刷新 = 重新扫描模型文件（vm.refreshModels）
        onRefreshStore = when (tab) {
            TopDestination.STORE -> ({ storeVm.refreshCards() })
            // ⚡ v1.8.0：删掉多余的 `else -> null`。
            // `TopDestination` 只有 TRANSLATE / STORE 两个枚举值，两个分支都已显式列出，
            // `when` 已穷尽。保留 else 会掩盖「将来新增 tab 时忘了处理」的编译期提醒。
            TopDestination.TRANSLATE -> ({ vm.refreshModels() })
        },
    )
}

/**
 * ⚡ v37：带写权限的拍照契约。
 *
 * ## 为什么不能直接用 `ActivityResultContracts.TakePicture()`
 *
 * 官方那个契约只做 `putExtra(MediaStore.EXTRA_OUTPUT, uri)`，
 * **不调用 `addFlags(FLAG_GRANT_WRITE_URI_PERMISSION)`**。
 * AOSP 相机 App 内部会自己向 ContentProvider 请求写权限，所以原生 Android 上没事；
 * 但不少厂商相机（尤其国内 ROM 的独立相机进程）**严格校验调用方是否带了这个 flag**，
 * 缺了就报"无法保存照片"，拍完返回 `resultCode = RESULT_CANCELED`。
 */
private class TakePictureWithPermission : ActivityResultContracts.TakePicture() {
    override fun createIntent(context: android.content.Context, input: Uri): Intent {
        val intent = super.createIntent(context, input)
        intent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        intent.clipData?.addItem(ClipData.Item(input))
        return intent
    }
}