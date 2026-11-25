plugins {
    alias(libs.plugins.android.library)
}
android {
    namespace = "io.github.programfish.lexilens.core.model"
    compileSdk = 35
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin { jvmToolchain(17) }
}
dependencies {
    testImplementation(libs.junit)
}
