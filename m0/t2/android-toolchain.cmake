# 用原生 aarch64 clang + NDK sysroot 交叉编译到 Android（绕过 CMake 的 Android 平台模块）
set(CMAKE_SYSTEM_NAME Linux)
set(CMAKE_SYSTEM_PROCESSOR aarch64)

set(NDK_ROOT "/root/Android/ndk/28.2.13676358")
set(NDK_SYSROOT "${NDK_ROOT}/toolchains/llvm/prebuilt/linux-x86_64/sysroot")
set(NDK_RESOURCE "${NDK_ROOT}/toolchains/llvm/prebuilt/linux-x86_64/lib/clang/19")
set(TGT aarch64-linux-android26)
set(COMMON "--target=${TGT} --sysroot=${NDK_SYSROOT} -fuse-ld=lld -rtlib=compiler-rt -resource-dir=${NDK_RESOURCE} -Wl,-z,max-page-size=16384 -D__ANDROID__=1 -DANDROID=1 -D__ANDROID_API__=26")

set(CMAKE_C_COMPILER /usr/bin/clang)
set(CMAKE_CXX_COMPILER /usr/bin/clang++)
set(CMAKE_AR /usr/lib/llvm-18/bin/llvm-ar)
set(CMAKE_RANLIB /usr/lib/llvm-18/bin/llvm-ranlib)
set(CMAKE_STRIP /usr/lib/llvm-18/bin/llvm-strip)
set(CMAKE_LINKER /usr/bin/ld.lld)

set(CMAKE_C_FLAGS_INIT "${COMMON}")
set(CMAKE_CXX_FLAGS_INIT "${COMMON} -stdlib=libc++ -I${NDK_SYSROOT}/usr/include/c++/v1")

set(CMAKE_EXE_LINKER_FLAGS_INIT "${COMMON}")
set(CMAKE_SHARED_LINKER_FLAGS_INIT "${COMMON}")
set(CMAKE_MODULE_LINKER_FLAGS_INIT "${COMMON}")

set(CMAKE_FIND_ROOT_PATH ${NDK_SYSROOT})
set(CMAKE_FIND_ROOT_PATH_MODE_PROGRAM NEVER)
set(CMAKE_FIND_ROOT_PATH_MODE_LIBRARY ONLY)
set(CMAKE_FIND_ROOT_PATH_MODE_INCLUDE ONLY)
