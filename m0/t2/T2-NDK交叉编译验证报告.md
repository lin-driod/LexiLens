# M0-T2 技术验证报告：Android NDK 交叉编译（llama.cpp + STQ1_0）

> 验证日期：2026-11-15
> 结论：**✅ 完全可行** —— 但本机环境（aarch64 proot）需要一条特殊工具链路线

---

## 1. 结论速览

| 验证项 | 结果 |
|---|---|
| 产出 Android arm64-v8a 共享库 | ✅ 4 个 .so |
| ELF 架构正确（AArch64） | ✅ |
| **16KB page 对齐**（Android 15+ 强制） | ✅ `0x4000` |
| **STQ1_0 NEON 内核编进产物** | ✅ `ggml_vec_dot_stq1_0_q8_K` 556B（vs generic 268B，证明是 NEON 版） |
| 依赖库纯净（无 glibc 污染） | ✅ 仅 libc++_shared/libm/libdl/libc |
| 体积 | **5.2 MB**（4 个 .so 合计） |

**产物清单（arm64-v8a）**
```
libllama.so.0.0.10338       3.45 MB
libggml-cpu.so.0.19.0       851 KB
libggml-base.so.0.19.0      845 KB
libggml.so.0.19.0           45 KB
```

---

## 2. 关键发现：NDK 官方 clang 在本机跑不通

**本机环境**：Ubuntu 24.04 proot @ aarch64 Android 宿主机

**问题**：NDK r28c 的 `prebuilt/linux-x86_64/bin/clang` 是 **x86_64 二进制**，在 aarch64 上无法执行：
```
clang: cannot execute: required file not found
```

**尝试过的路线及结果**：

| 路线 | 结果 | 原因 |
|---|---|---|
| 直接运行 NDK clang | ❌ | x86_64 二进制 |
| qemu-x86_64-static + 补齐 x86_64 库 | ⚠️ 部分成功 | clang `--version` 能跑，但**编译时 fork 子进程失败** |
| binfmt_misc 注册 | ❌ | proot 内无 `/proc/sys` 写权限 |
| **原生 clang 18 + NDK sysroot** | ✅ **成功** | 见下 |

> 失败的根因：clang driver 编译时需要 fork 出 `clang -cc1` 子进程执行 x86_64 二进制，而 Linux 只在 binfmt_misc 注册时才自动转译，proot 无法注册。`-fno-integrated-cc1` 也无效。

---

## 3. 可行方案：原生 clang + NDK sysroot

### 3.1 原理

本机 gcc/clang 本身就是 **aarch64 原生**，目标架构与宿主相同，只是 **C 库/头文件不同**（Android bionic ≠ glibc）。所以：
- 用本机 clang 编译（原生执行，无 qemu 开销）
- 用 `--target=aarch64-linux-android26` 切换 ABI
- 用 `--sysroot=<NDK sysroot>` 提供 Android 头文件和库
- 用 `-rtlib=compiler-rt`（Android 不用 libgcc）
- 用 `-fuse-ld=lld`
- 加 `-Wl,-z,max-page-size=16384` 满足 16KB 对齐

### 3.2 环境准备

```bash
# 1. 装原生 clang + lld
apt-get install -y clang lld libc++-dev libc++abi-dev

# 2. 装 NDK（只要 sysroot 和 clang resource dir）
sdkmanager --install "ndk;28.2.13676358"

# 3. 验证
clang --version          # Ubuntu clang 18.1.3, Target: aarch64-unknown-linux-gnu
ld.lld --version         # LLD 18.1.3
```

### 3.3 CMake toolchain 文件

见 `m0/t2/android-toolchain.cmake`。核心要点：

```cmake
set(CMAKE_SYSTEM_NAME Linux)          # 关键：不能用 Android，否则 CMake 强制找 NDK
set(TGT aarch64-linux-android26)
set(COMMON "--target=${TGT} --sysroot=${NDK_SYSROOT}
            -fuse-ld=lld -rtlib=compiler-rt
            -resource-dir=${NDK_RESOURCE}
            -Wl,-z,max-page-size=16384")
set(CMAKE_CXX_FLAGS_INIT "${COMMON} -stdlib=libc++
            -I${NDK_SYSROOT}/usr/include/c++/v1")
```

### 3.4 编译命令

```bash
cd llama.cpp
cmake -B build-android-real -G Ninja \
  -DCMAKE_TOOLCHAIN_FILE=$HOME/m0-probe/android-toolchain.cmake \
  -DCMAKE_BUILD_TYPE=Release \
  -DGGML_NATIVE=OFF \
  -DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16 \
  -DGGML_OPENMP=OFF -DGGML_LLAMAFILE=OFF \
  -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF -DLLAMA_BUILD_SERVER=OFF \
  -DBUILD_SHARED_LIBS=ON
ninja -C build-android-real -j3 ggml llama
```

---

## 4. 踩坑清单（重要，写进 CI 脚本）

| 坑 | 现象 | 解决 |
|---|---|---|
| 1 | `-lgcc` 找不到 | 加 `-rtlib=compiler-rt` |
| 2 | `CMAKE_SYSTEM_NAME Android` 报 "NDK not found" | 改成 `Linux` + 手动 `--target` |
| 3 | **4KB 对齐**（`0x1000`）默认值 | 必须加 `-Wl,-z,max-page-size=16384` |
| 4 | `llvm-ar/ranlib/strip` 路径 | 在 `/usr/lib/llvm-18/bin/`，不在 `/usr/bin/` |
| 5 | `__ANDROID_API__` 宏重定义警告 | 无害，clang 已内置定义，可去掉自定义的 |

---

## 5. 对正式项目的意义

### 5.1 在正常环境（x86_64 主机 / Android Studio）

正式开发**不需要**这套 hack。直接用 NDK 官方 toolchain：
```bash
cmake -DCMAKE_TOOLCHAIN_FILE=$ANDROID_NDK/build/cmake/android.toolchain.cmake \
      -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-26
```
本报告的价值在于：**证明了源码本身可以交叉编译到 Android**，且 STQ1_0 内核无平台依赖问题。

### 5.2 必须在正式工程里配置的项

```kotlin
// app/build.gradle.kts
android {
    defaultConfig {
        minSdk = 26
        ndk { abiFilters += listOf("arm64-v8a") }
        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DGGML_NATIVE=OFF",
                    "-DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16",
                    "-DGGML_OPENMP=OFF",
                    "-DGGML_LLAMAFILE=OFF",
                    "-DBUILD_SHARED_LIBS=ON",
                )
                cppFlags += "-O3"
            }
        }
    }
}
```

**16KB 对齐**：NDK r28+ 默认已支持，但如自建链接需确认 `max-page-size=16384`。

### 5.3 备用方案（如果在 CI 也遇到工具链问题）

可以考虑 **Termux 环境** 或 **GitHub Actions ubuntu-latest（x86_64）** 编译，产物直接塞进 `jniLibs/arm64-v8a/`。这也是很多开源项目的做法，更省心。

---

## 6. 遗留项

| 项 | 说明 | 优先级 |
|---|---|---|
| 真机验证 | 把这 4 个 .so 放进 demo APK，在真机 load 模型翻译 | **高**（下一步） |
| 按需裁剪 | 只保留 llama + ggml，去掉 mtmd/server 等无用部分，可再减 1-2MB | 中 |
| 静态链接 libc++ | 避免额外分发 libc++_shared.so（约 1MB） | 低 |
| Vulkan/GPU 后端 | 当前 CPU-only，可后续加 | 低 |

---

## 7. 复现命令全记录

```bash
# 环境
apt-get install -y clang lld libc++-dev libc++abi-dev cmake ninja-build git
sdkmanager --install "ndk;28.2.13676358"

# 源码（含 STQ1_0 补丁）
git clone --filter=blob:none https://github.com/ggml-org/llama.cpp.git
cd llama.cpp && git fetch origin pull/22836/head:stq1_0 && git checkout stq1_0
git apply m0/patches/stq1_0-typeid-fix.patch   # 类型编号修复（T4 发现）

# 编译
cmake -B build-android-real -G Ninja \
  -DCMAKE_TOOLCHAIN_FILE=$HOME/m0-probe/android-toolchain.cmake \
  -DCMAKE_BUILD_TYPE=Release -DGGML_NATIVE=OFF \
  -DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16 \
  -DGGML_OPENMP=OFF -DGGML_LLAMAFILE=OFF \
  -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF -DLLAMA_BUILD_SERVER=OFF \
  -DBUILD_SHARED_LIBS=ON
ninja -C build-android-real -j3 ggml llama

# 验证
readelf -h  build-android-real/bin/libllama.so.0.0.10338 | grep Machine   # AArch64
readelf -lW build-android-real/bin/libggml-cpu.so.0.19.0 | grep LOAD      # Align 0x4000
readelf -sW build-android-real/bin/libggml-cpu.so.0.19.0 | grep stq1_0    # NEON 内核
```