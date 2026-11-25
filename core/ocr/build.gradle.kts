plugins {
    alias(libs.plugins.android.library)
}
android {
    namespace = "io.github.programfish.lexilens.core.ocr"
    compileSdk = 35
    defaultConfig {
        minSdk = 26
        ndk { abiFilters += listOf("arm64-v8a") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin { jvmToolchain(17) }
}
dependencies {
    implementation(project(":core:model"))
    api(libs.onnxruntime.android)
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.junit)
}
