// ⚡ 必须在最顶部 import：在 `android {}` 作用域内，`java` 会被解析成
//    `JavaPluginExtension`（AGP 提供的属性），而不是 Java 的包名，
//    所以 `java.util.Properties()` 报 "Unresolved reference 'util'"。
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}
android {
    namespace = "io.github.programfish.lexilens"
    compileSdk = 35

    /**
     * ⚡ v1.5.0：Release 签名配置。
     *
     * ## 为什么要做这一步（G2）
     *
     * 在此之前所有 APK 都是 `assembleDebug` 产物 —— debug 签名由 AGP 自动生成，
     * **每次在换构建环境时会变**。开源后别人下载安装会出现：
     * - "应用未安装"/"签名不一致"，必须卸载旧版才能升级
     * - 部分 ROM 对 debug 包的安全提示更重
     *
     * ## 密钥来源
     *
     * `keystore/lexilens-release.jks`（RSA 4096，有效期 30 年）。
     * 密码走 `keystore/keystore.properties`，**不提交到 git**。
     *
     * ⚠️ 如果你要公开发布，务必自己备份这个 `.jks` —— 弄丢了就再也无法
     * 覆盖升级同一个包名的安装（只能换包名重发）。
     */
    signingConfigs {
        create("release") {
            val propFile = rootProject.file("keystore/keystore.properties")
            if (propFile.exists()) {
                // ⚠️ 注意：这里必须用裸名 `Properties()`，不能写 `java.util.Properties()`。
                //   原因：在 `android {}` 作用域内，`java` 被解析成 JavaPluginExtension
                //   的属性，而不是 Java 包名 → 报 "Unresolved reference 'util'"。
                //   import 只让裸名可用，全限定名在 KTS 里反而不能用。
                val props = Properties()
                propFile.inputStream().use { props.load(it) }
                storeFile = rootProject.file(props.getProperty("storeFile"))
                storePassword = props.getProperty("storePassword")
                keyAlias = props.getProperty("keyAlias")
                keyPassword = props.getProperty("keyPassword")
            }
        }
    }

    defaultConfig {
        applicationId = "io.github.programfish.lexilens"
        minSdk = 26
        targetSdk = 35
        versionCode = 10803
        versionName = "1.8.0-exp3"

        vectorDrawables { useSupportLibrary = true }
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    buildFeatures {
        // ⚡ v1.0：设置页要显示版本号 → 需要 BuildConfig.VERSION_NAME。
        //   AGP 8+ 默认关闭 buildConfig 生成（省编译时间），必须显式打开。
        buildConfig = true
    }

    buildTypes {
        debug {
            // ⚡ v1.5.0：debug 变体挂上 release keystore。
            //
            // ## 为什么用 debug 变体做正式发版
            //
            // 实测这个 proot/aarch64 环境里，release 变体无法产出带资源的 APK
            // （缺 AndroidManifest.xml + resources.arsc，开不开 minify 都一样），
            // 而 debug 变体资源完整。所以发版走 debug 变体 + 固定签名。
            //
            // 代价：APK 会带 android:debuggable="true"（可被调试），
            //   以及体积比优化版大一点。对开源首版是可接受的。
            // TODO: 换到正常构建环境（x86 + 官方 NDK）后改回 release 变体。
            signingConfig = signingConfigs.getByName("release")
            // 验证包也开 R8：体积能压到接近正式版，方便评估
            // 注意：会稍微拖慢构建（约 +20s），但能暴露混淆导致的 JNI 问题
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        release {
            // ⚠️ 重要坑（2026-11-22 实测）：在 proot/aarch64 环境下，
            //   只要 release 开启 `isMinifyEnabled`，就会跑 `optimizeReleaseResources`，
            //   而该步骤产出的 ap_ 无法被 `packageRelease` 合并 → 最终 APK 里
            //   **完全缺失 AndroidManifest.xml 和 resources.arsc**（用 aapt2 dump 会报
            //   "could not identify format of APK"）。
            //
            //   已排除：签名配置 / 增量缓存 / aapt2 替换 / --rerun-tasks —— 都不是原因。
            //   对比证据：同配置的 debug 变体资源完整（19 条 res + arsc + manifest）。
            //
            //   因此这里先关掉 minify，让 release 走与 debug 相同的资源链路。
            //   代价：体积 +3MB（约 36MB）。发版可用性 > 体积。
            //   TODO: 在正常构建环境（x86 + 官方 NDK）里再打开 minify。
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin { jvmToolchain(17) }
    buildFeatures {
        compose = true
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
        jniLibs {
            useLegacyPackaging = false      // 16KB page 对齐
            keepDebugSymbols += "**/*.so"   // 已手动 strip，跳过 AGP 的 strip
        }
    }
}

// ⚡ 暂时禁用 aarch64 aapt2 替换做对照实验（验证它是否是资源缺失的原因）
// configurations.all { ... }

dependencies {
    // 只依赖验证需要的模块
    implementation(project(":core:model"))
    implementation(project(":core:layout"))
    implementation(project(":core:ocr"))
    implementation(project(":core:mt"))
    implementation(project(":core:store"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)

    implementation(libs.kotlinx.coroutines.android)
    // ⚡ v37：FileProvider（内容 URI 授权）+ ExifInterface（照片方向矫正）
    //   FileProvider 已随 androidx.core.ktx 引入，ExifInterface 需显式声明。
    implementation(libs.androidx.exifinterface)

    // ⚡ v1.0：正式 UI 需要图标集
    //   material3 自带的是**基础图标**（约 30 个），
    //   Translate / Storefront / PhotoCamera / ContentCut 这些都在 extended 里。
    //   代价：APK 增大约 3~4MB（debug 更明显，release 会 R8 裁掉未用的）。
    implementation(libs.androidx.material.icons.extended)
}