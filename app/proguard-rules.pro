# ============================================================
# SnapLingo ProGuard / R8 规则
# ============================================================

# ---------- 1. JNI 边界（最关键）----------
# llama.cpp / ONNX Runtime 的 native 方法名是硬编码的 C 符号
# （Java_io_github_programfish_snaplingo_core_mt_LlamaJni_nativeLoad 等），
# 一旦混淆就会 dlopen 找不到符号。必须整体保留类名与方法名。
-keep class io.github.programfish.lexilens.core.mt.LlamaJni { *; }
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}

# ⚠️ 致命坑（2026-11-15 真机踩到）：
# JNI 里用 env->GetMethodID(clazz, "onToken", "(Ljava/lang/String;)V") 按**字符串名**查方法。
# R8 会把 TokenListener.onToken 改名（比如 onToken -> a），导致
#   NoSuchMethodError: no non-static method "...translate$2$piece$1;.onToken(...)"
#   随后 JNI NewStringUTF 在 pending exception 状态下被调用 → JNI DETECTED ERROR → 进程秒崩。
# 因此回调接口与所有实现它的匿名类/lambda 都必须完整保留。
-keep interface io.github.programfish.lexilens.core.mt.LlamaJni$TokenListener { *; }
-keep class * implements io.github.programfish.lexilens.core.mt.LlamaJni$TokenListener { *; }
# 匿名类与 lambda 生成类的类名也要保留（JNI 日志里出现的是 translate$2$piece$1 这类名字）
-keepnames class io.github.programfish.lexilens.core.mt.** { *; }
-keepclassmembers class * implements io.github.programfish.lexilens.core.mt.LlamaJni$TokenListener {
    void onToken(java.lang.String);
}

# ---------- 2. ONNX Runtime ----------
# ORT 大量使用 JNI 与反射，官方建议整体保留
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# ---------- 3. kotlinx.serialization ----------
# models.json 通过 @Serializable 解析，序列化器由编译器插件生成，
# 混淆会让 @SerialName 与实际字段对不上
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class io.github.programfish.lexilens.core.store.** {
    *** Companion;
}
-keepclasseswithmembers class io.github.programfish.lexilens.core.store.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class io.github.programfish.lexilens.core.store.**$$serializer { *; }

# ---------- 4. OkHttp ----------
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# ---------- 5. 数据模型 ----------
-keep class io.github.programfish.lexilens.core.model.** { *; }

# ---------- 6. Compose ----------
-keep class androidx.compose.runtime.** { *; }

# ---------- 7. 通用 ----------
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
-keepattributes Signature, Exceptions