plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.serialization)
}
android {
    namespace = "io.github.programfish.lexilens.core.store"
    compileSdk = 35
    defaultConfig { minSdk = 26 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlin { jvmToolchain(17) }

    // 让单元测试的 classpath 也能读到 assets/models.json
    // （CatalogTest 通过 getResourceAsStream("models.json") 加载，
    //  这样测试校验的就是**真正打进 APK 的那份清单**，不会出现测试副本与线上不一致）
    sourceSets {
        getByName("test") {
            resources.srcDirs("src/main/assets")
        }
    }
}
dependencies {
    implementation(project(":core:model"))
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    // ⚡ v1.7.0：删掉 `androidx.datastore.preferences`。
    //   代码里从未用过 DataStore —— 用户选择项存在 ModelsPrefs（SharedPreferences）。
    //   这条依赖只是历史遗留，白白带进 DataStore 的整套运行时。
    testImplementation(libs.junit)
}
