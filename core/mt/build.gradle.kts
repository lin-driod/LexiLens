plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "io.github.programfish.lexilens.core.mt"
    compileSdk = 35
    defaultConfig {
        minSdk = 26
    }
    // 使用预编译的 jniLibs：
    //   liblexilens_mt.so  —— 由 externalNativeBuild 的等价 CMake 构建（含 STQ1_0 内核）
    //   libc++_shared.so    —— NDK 提供
    // 注：在当前 aarch64 proot 环境下，AGP 的 NDK toolchain 无法执行（clang 是 x86_64 二进制），
    //     因此预编译产物放在 src/main/jniLibs/，CI/正常环境可切回 externalNativeBuild。
    sourceSets {
        getByName("main") {
            jniLibs.srcDirs("src/main/jniLibs")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin { jvmToolchain(17) }
    packaging {
        jniLibs {
            useLegacyPackaging = false   // 16KB page 对齐需要
            // .so 已提前手动 strip（llvm-strip），跳过 AGP 的 strip 步骤
            // （本机 proot 环境下 AGP 调用的 NDK llvm-strip 是 x86_64 二进制，无法执行）
            keepDebugSymbols += "**/*.so"
        }
    }
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:layout"))
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.junit)
}