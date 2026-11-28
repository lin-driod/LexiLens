#!/usr/bin/env bash
#
# SnapLingo native 交叉编译脚本 —— ⚡ v1.3.0（H4 落地）
#
# ## 为什么需要这个脚本
#
# 项目跑在 **aarch64 的 proot Ubuntu** 里。AGP 的 `externalNativeBuild`
# 会去调 NDK 的 clang —— 而 NDK r28c 的 `toolchains/llvm/prebuilt/linux-x86_64/bin/clang`
# 是 **x86_64 ELF**，在这台机器上根本 execute 不了（exec format error）。
# 这就是 D-11 里记录的"native 改不动"的根因。
#
# ## 解法：只借 NDK 的 sysroot，编译器用本机原生的
#
#   - 编译器：`/usr/bin/clang` = Ubuntu clang 18.1.3，**原生 aarch64 可执行**
#   - 头文件/库：NDK 的 `sysroot`（纯数据，与架构无关，x86_64 包里也一样用）
#   - 链接器：`ld.lld`（Ubuntu 自带，原生 aarch64）
#
# ## 唯一的补丁：libclang_rt.builtins
#
# clang 链接时会自动找 `libclang_rt.builtins-aarch64-android.a`，
# 但 Ubuntu 的 clang 只带 `libclang_rt.builtins-aarch64.a`（Linux 版，没有 -android 后缀）。
#
# 关键判断：**builtins 是编译器辅助函数库**（__muldi3、__divti3 之类的软件实现），
# 它不包含任何 OS 系统调用，所以 Linux 版和 Android 版二进制上是**同一份代码**。
# 直接改个名字就能用 —— 实测生成的 .so ELF 头与 NDK 官方产物完全一致：
#   Class ELF64 / Machine AArch64 / Type DYN
#
# ## 用法
#
#   tools/build_native.sh              # 增量编译，产物直接写进 jniLibs
#   tools/build_native.sh --clean      # 先清空 build 目录
#   tools/build_native.sh --jobs 4     # 限制并行度（内存紧张时用）
#
set -o pipefail   # 注意：故意不开 -e，靠末尾显式检查，避免脚本静默退出

# ---------------- 配置 ----------------
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

# NDK 路径：优先读环境变量，其次试常见位置，最后给一个明确报错。
#
# ## 为什么要改（v1.8.0 开源准备）
#
# 原来这里硬编码了本机的 `"/root/Android/ndk/28.2.13676358"`，
# 开源后别人拿到仓库根本跑不了，而且暴露了本机目录结构。
#
# ## 用法
#
#   # 方式 1：设置环境变量（推荐）
#   export LEXILENS_NDK=/path/to/android-ndk-r28
#   tools/build_native.sh
#
#   # 方式 2：不改环境，只要 NDK 装在下面任一常见位置，脚本自动找到
#   $ANDROID_HOME/ndk/*
#   $HOME/Android/ndk/*
#   /opt/android-ndk
#
#   # 方式 3：直接指定完整 toolchain 前缀
#   export LEXILENS_NDK_PREBUILT=/path/to/ndk/toolchains/llvm/prebuilt/linux-x86_64
#
_find_ndk() {
  if [ -n "${LEXILENS_NDK:-}" ]; then
    echo "$LEXILENS_NDK"; return 0
  fi
  local cand
  for cand in \
      "${ANDROID_HOME:-}/ndk"/* \
      "$HOME/Android/ndk"/* \
      /opt/android-ndk \
      /usr/local/android-ndk; do
    [ -d "$cand/toolchains/llvm/prebuilt/linux-x86_64" ] && { echo "$cand"; return 0; }
  done
  return 1
}

if [ -n "${LEXILENS_NDK_PREBUILT:-}" ]; then
  NDK_PREBUILT="$LEXILENS_NDK_PREBUILT"
  NDK_ROOT="$(cd "$NDK_PREBUILT/../.." 2>/dev/null && pwd || echo '?')"
elif NDK_ROOT="$(_find_ndk)"; then
  NDK_PREBUILT="$NDK_ROOT/toolchains/llvm/prebuilt/linux-x86_64"
else
  echo "❌ 找不到 Android NDK。" >&2
  echo "   请设置环境变量：export LEXILENS_NDK=/path/to/android-ndk" >&2
  echo "   或设置：       export LEXILENS_NDK_PREBUILT=/path/to/ndk/toolchains/llvm/prebuilt/linux-x86_64" >&2
  exit 1
fi

SYSROOT="$NDK_PREBUILT/sysroot"
API=26

SRC_DIR="$ROOT/core/mt/src/main/cpp"
JNILIBS="$ROOT/core/mt/src/main/jniLibs/arm64-v8a"
BUILD_DIR="${BUILD_DIR:-$ROOT/core/mt/build-native}"

CLANG="${CLANG:-/usr/bin/clang}"
CLANGXX="${CLANGXX:-/usr/bin/clang++}"
LLD_LINK="${LLD_LINK:-$(command -v ld.lld)}"

JOBS="$(nproc 2>/dev/null || echo 4)"
CLEAN=0
# ⚡ v1.6.1：支持编两份 .so
#   --arch baseline  → -march=armv8-a（兼容全部 arm64）  输出到 arm64-v8a/
#   --arch v82       → -march=armv8.2-a+dotprod+i8mm+fp16 输出 liblexilens_mt_v82.so
#   --arch both      → 依次编两份（默认）
ARCH_MODE="both"
while [ $# -gt 0 ]; do
  case "$1" in
    --clean) CLEAN=1; shift ;;
    --jobs)  JOBS="$2"; shift 2 ;;
    --arch)  ARCH_MODE="$2"; shift 2 ;;
    *) echo "未知参数: $1"; exit 2 ;;
  esac
done

# ---------------- 前置检查 ----------------
fail() { echo "❌ $*" >&2; exit 1; }

[ -x "$CLANG" ]   || fail "找不到 clang: $CLANG"
[ -n "$LLD_LINK" ] || fail "找不到 ld.lld（apt install lld）"
[ -d "$SYSROOT" ] || fail "找不到 NDK sysroot: $SYSROOT"
[ -d "$SRC_DIR" ] || fail "找不到源码目录: $SRC_DIR"
[ -d "$SRC_DIR/llama.cpp" ] || fail "llama.cpp 子模块缺失"

# clang 必须是**本机可执行**的（这就是整件事的前提）
if ! "$CLANG" --version >/dev/null 2>&1; then
  fail "clang 无法执行（$CLANG）—— 这正是 AGP 的 NDK toolchain 卡住的原因，请确认用的是原生 clang"
fi

# ---------------- builtins 补丁 ----------------
# 把 Linux 版 builtins 复制成 clang 期望的 -android 名字
RT_DIR="$BUILD_DIR/rtlib"
mkdir -p "$RT_DIR"
BUILTINS_SRC=""
for cand in \
  "/usr/lib/llvm-18/lib/clang/18/lib/linux/libclang_rt.builtins-aarch64.a" \
  "/usr/lib/clang/18/lib/linux/libclang_rt.builtins-aarch64.a"
do
  [ -f "$cand" ] && { BUILTINS_SRC="$cand"; break; }
done
[ -n "$BUILTINS_SRC" ] || fail "找不到 libclang_rt.builtins-aarch64.a（apt install clang-18）"

BUILTINS="$RT_DIR/libclang_rt.builtins-aarch64-android.a"
cp -f "$BUILTINS_SRC" "$BUILTINS"

# 让 clang 能在 resource-dir 里找到它：
# 造一个最小 resource 目录，只放 lib/linux/ 这一份，其余走 `-resource-dir` 覆盖
FAKE_RT="$BUILD_DIR/clang-rt"
mkdir -p "$FAKE_RT/lib/linux"
cp -f "$BUILTINS_SRC" "$FAKE_RT/lib/linux/libclang_rt.builtins-aarch64-android.a"

echo "════════════════════════════════════════════════"
echo " LexiLens native build"
echo "────────────────────────────────────────────────"
echo " clang      $("$CLANG" --version | head -1)"
echo " sysroot    $SYSROOT"
echo " target     aarch64-linux-android$API"
echo " linker     $LLD_LINK"
echo " jobs       $JOBS"
echo " arch mode  $ARCH_MODE"
echo "════════════════════════════════════════════════"
# ⚡ v1.8.0 修复：--clean 必须同时清理两个架构目录
#
# 原 bug：只删 $BUILD_DIR（baseline），漏了 $BUILD_DIR-v82。
# 后果：--clean 后 v82 仍复用旧的 .o，导致编译参数（如 -ffile-prefix-map）不生效。
#       症状：base 版的路径泄露已清除（0 处），v82 版仍有 151 处。
# 这是「增量缓存 + 双目录」的经典陷阱 —— 清一个忘一个。
[ "$CLEAN" = "1" ] && {
  echo "🧹 清理 $BUILD_DIR"
  rm -rf "$BUILD_DIR"
  echo "🧹 清理 $BUILD_DIR-v82"
  rm -rf "$BUILD_DIR-v82"
  mkdir -p "$BUILD_DIR/rtlib" "$FAKE_RT/lib/linux"
  cp -f "$BUILTINS_SRC" "$FAKE_RT/lib/linux/libclang_rt.builtins-aarch64-android.a"
  cp -f "$BUILTINS_SRC" "$BUILTINS"
}
mkdir -p "$BUILD_DIR" "$JNILIBS"

# ---------------- 公共编译参数 ----------------
# ⚡ 版本宏不走 -D，改由 -include 强制包含一个头文件。
# 原因：GGML_VERSION / GGML_COMMIT 是**字符串宏**，用 -D 传要过
# bash → job 脚本 → clang 三层引号转义，实测任何一层都会吞掉双引号，
# 变成 `-DGGML_VERSION=0.19.0` → `error: invalid suffix '.0' on floating constant`。
# 写在头文件里，引号只存在于文件内容中，不经过 shell。
#
# 定义值见 core/mt/src/main/cpp/ggml_version_compat.h（与 CMakeLists 保持一致）
COMMON_DEFS=(
  -DLLAMA_BUILD_NUMBER=0
  -include "$SRC_DIR/ggml_version_compat.h"
)
# ggml-cpu 特有
CPU_DEFS=(
  -DGGML_USE_LLAMAFILE=OFF
  -DGGML_SCHED_MAX_COPIES=4
)
# ARM64 指令集选择 —— ⚡ v1.3.0
#
# ## 为什么用 armv8-a 而不是 armv8.2-a+dotprod+fp16+i8mm
#
# ggml 的 ARM 优化**全部依赖编译期宏**（见 ggml-cpu.c 里的
# `#if defined(__ARM_FEATURE_DOTPROD)` / `__ARM_FEATURE_MATMUL_INT8`），
# **没有运行时 CPU 能力探测**。
#
# 也就是说：一旦用 -march 打开了 dotprod/i8mm，编译器会在代码里插入
# 这些指令，而**在不支持的老设备上就是 SIGILL（非法指令）直接崩溃**，
# 不是"慢一点"而是"打不开"。
#
# 用户的主力机确实全支持（fp16 asimddp i8mm bf16 都在 /proc/cpuinfo 里），
# 但 SnapLingo 是给"任何一台中端安卓机"用的本地翻译工具，
# 不该为了跑分把 armv8.0 设备全部排除。
#
# ## 后续怎么吃到这些指令集（阶段 H2）
#
# 正确做法是**编两份 .so + 运行时选**：
#   - arm64-v8a/        → armv8-a 基线（最广兼容）
#   - liblexilens_mt_v82.so   → armv8.2+dotprod+i8mm（快，需 asimddp）
# 启动时读 /proc/cpuinfo 或 getauxval(AT_HWCAP2) 决定 loadLibrary 哪个。
# 这件事留给 H2，本次 H4 只打通"能重编"这条链路。
#
# ⚠️ 注意：GGML_NATIVE=OFF 必须显式关。它默认会去探测**构建机**的 CPU
# 特性 —— 而构建机就是这台 aarch64 手机，会导致"优化了但不可移植"。
CPU_FLAGS=(
  -march=armv8-a
  -DGGML_NATIVE=OFF
)

COMMON_FLAGS=(
  --target=aarch64-linux-android$API
  --sysroot="$SYSROOT"
  -resource-dir="$FAKE_RT"
  -fPIC
  -O3
  -DNDEBUG
  -fvisibility=hidden
  -fvisibility-inlines-hidden
  -Wno-unused-command-line-argument

  # ⚡ v1.8.0 开源准备：抹掉编译期绝对路径
  #
  # 问题：C/C++ 的 `__FILE__` 宏会把**源文件的完整绝对路径**写进 .rodata，
  # 主要出现在 llama.cpp 大量 `assert()` / `GGML_ASSERT()` 的报错字符串里。
  # 实测 v82 的 .so 里有 **151 处**本机工作区路径：
  #   /data/user/0/com.ai.assistance.operit/files/workspace/125dfc4f-.../llama.cpp/src/xxx.cpp
  #
  # 危害：开源后暴露编译者的本机目录结构（含 Operit 工作区 UUID），很不专业。
  # 注意：`llvm-strip --strip-all` **删不掉**这些字符串——它们是运行时会用到的常量，
  #       不在符号表/调试段里，只能从编译源头抹掉。
  #
  # 解法：`-ffile-prefix-map=旧路径=新路径`，编译时就把 __FILE__ 里的前缀替换掉。
  # 效果：路径变成 `llama.cpp/src/xxx.cpp`（相对路径），专业且无信息泄露。
  #
  # 注意：必须同时映射 $ROOT（工作区根）和 $SRC_DIR，因为不同文件的 __FILE__
  #       可能是从不同层级传进来的。
  -ffile-prefix-map="$ROOT/"=
  -ffile-prefix-map="$SRC_DIR/"=
)

INCLUDES_COMMON=(
  -I"$SRC_DIR/llama.cpp/ggml/include"
  -I"$SRC_DIR/llama.cpp/ggml/src"
)
INCLUDES_CPU=(
  "${INCLUDES_COMMON[@]}"
  -I"$SRC_DIR/llama.cpp/ggml/src/ggml-cpu"
)
INCLUDES_LLAMA=(
  -I"$SRC_DIR/llama.cpp/include"
  -I"$SRC_DIR/llama.cpp/src"
  -I"$SRC_DIR/llama.cpp/ggml/include"
)

# ---------------- 源文件清单（与 CMakeLists 保持一致）----------------
mapfile -t GGML_BASE_SRC < <(
  find "$SRC_DIR/llama.cpp/ggml/src" -maxdepth 1 \
       \( -name '*.c' -o -name '*.cpp' \) \
       ! -name 'ggml-aarch64.c' | sort
)
mapfile -t GGML_CPU_SRC < <(
  find "$SRC_DIR/llama.cpp/ggml/src/ggml-cpu" \
       -name '*.c' -o -name '*.cpp' \
    | grep -Ev '/(kleidiai|llamafile|spacemit|amx|hbm)/' \
    | grep -Ev '/arch/(x86|powerpc|s390x|riscv|loongarch)/' \
    | sort
)
mapfile -t LLAMA_SRC < <(
  find "$SRC_DIR/llama.cpp/src" -name '*.cpp' | sort
)

echo "源文件数：ggml-base=${#GGML_BASE_SRC[@]}  ggml-cpu=${#GGML_CPU_SRC[@]}  llama=${#LLAMA_SRC[@]}"

# ---------------- 编译函数 ----------------
# 说明：这里**故意不把编译命令塞进 xargs 的子 shell 字符串**。
# 早先的写法是把 $CLANG / $COMMON_FLAGS 拼进 bash -c "..."
# 的字符串里 —— flags 里含 `--target=aarch64-linux-android26`
# 这种带等号的内容，拼进双引号字符串后容易二次解析出错。
# 改成"生成一个临时脚本 + xargs 调它"，参数走 "$@" 传，绝对不会被拆开。
build_group() {
  local name="$1"; local outdir="$2"; shift 2
  local -a incs=("$@")
  mkdir -p "$outdir"

  local job="$BUILD_DIR/job-$name.sh"
  {
    echo '#!/usr/bin/env bash'
    echo 'set -o pipefail'
    echo "src=\"\$1\""
    echo "rel=\"\${src#$SRC_DIR/}\""
    echo "obj=\"$outdir/\${rel//\\//_}.o\""
    echo '[ -f "$obj" ] && [ "$obj" -nt "$src" ] && exit 0'
    echo 'case "$src" in'
    printf '  *.c)   exec "%s" %s %s %s %s -c "$src" -o "$obj" ;;\n' \
      "$CLANG" "${COMMON_FLAGS[*]}" "${COMMON_DEFS[*]}" "${CPU_DEFS[*]}" "${incs[*]}"
    printf '  *.cpp) exec "%s" %s %s %s %s -std=c++17 %s -c "$src" -o "$obj" ;;\n' \
      "$CLANGXX" "${COMMON_FLAGS[*]}" "${COMMON_DEFS[*]}" "${CPU_DEFS[*]}" "${CPU_FLAGS[*]}" "${incs[*]}"
    echo 'esac'
  } > "$job"
  chmod +x "$job"

  local failed=0
  printf '%s\n' "${SRC_LIST[@]}" \
    | xargs -P "$JOBS" -I{} bash -c '"$0" "$1" || { echo "FAILED: $1" >&2; exit 1; }' "$job" {} \
    || failed=1

  [ "$failed" = "0" ] || fail "$name 编译失败"
  echo "✅ $name 编译完成（$(find "$outdir" -name '*.o' | wc -l) 个目标文件）"
}


# ============================================================
# ⚡ v1.6.1：按架构编译（支持双份 .so）
#
# ## 为什么需要两份
#
# ggml 的 ARM 内核全部依赖**编译期宏**（`__ARM_FEATURE_DOTPROD` 等），
# **没有运行时探测**。用 `-march=armv8-a` 编译出来的
# `ggml_vec_dot_q1_0_q8_0` 只有 264 字节、走标量回退；
# 用 `+dotprod` 编译则有 588 字节、内含 `sdot` 指令 —— 实测快一倍。
#
# 但打开 dotprod 意味着在 armv8.0 老设备上是 **SIGILL 直接崩溃**。
#
# 所以编两份，运行时按 CPU 能力选：
#   lib/arm64-v8a/       → armv8-a 基线（任何 arm64 都能跑）
#   lib/arm64-v8a/liblexilens_mt_v82.so  → armv8.2+dotprod+i8mm（需 asimddp）
# ============================================================

LLVM_AR="/usr/lib/llvm-18/bin/llvm-ar"
[ -x "$LLVM_AR" ] || LLVM_AR="$(command -v llvm-ar || echo ar)"

# build_one <名字> <march> <输出目录> <obj根目录> <输出文件名>
build_one() {
  local arch_name="$1"
  local march="$2"
  local outdir="$3"
  local objroot="$4"
  local outname="$5"

  echo ""
  echo "████████ $arch_name  ($march) ████████"

  # ---- 每组单独一份 flags（关键：CPU_FLAGS 要跟着换） ----
  local -a THIS_CPU_FLAGS=( "-march=$march" "-DGGML_NATIVE=OFF" )

  _build_group() {
    local name="$1"; local od="$2"; shift 2
    local -a incs=("$@")
    mkdir -p "$od"
    local job="$BUILD_DIR/job-$arch_name-$name.sh"
    {
      echo '#!/usr/bin/env bash'
      echo 'set -o pipefail'
      echo "src=\"\$1\""
      echo "rel=\"\${src#$SRC_DIR/}\""
      echo "obj=\"$od/\${rel//\\//_}.o\""
      echo '[ -f "$obj" ] && [ "$obj" -nt "$src" ] && exit 0'
      echo 'case "$src" in'
      # ⚠️ .c 分支也必须带 THIS_CPU_FLAGS —— v1.6.0 之前的 bug
      printf '  *.c)   exec "%s" %s %s %s %s %s -c "$src" -o "$obj" ;;\n' \
        "$CLANG" "${COMMON_FLAGS[*]}" "${COMMON_DEFS[*]}" "${CPU_DEFS[*]}" "${THIS_CPU_FLAGS[*]}" "${incs[*]}"
      printf '  *.cpp) exec "%s" %s %s %s %s -std=c++17 %s -c "$src" -o "$obj" ;;\n' \
        "$CLANGXX" "${COMMON_FLAGS[*]}" "${COMMON_DEFS[*]}" "${CPU_DEFS[*]}" "${THIS_CPU_FLAGS[*]}" "${incs[*]}"
      echo 'esac'
    } > "$job"
    chmod +x "$job"
    local failed=0
    printf '%s\n' "${SRC_LIST[@]}" \
      | xargs -P "$JOBS" -I{} bash -c '"$0" "$1" || { echo "FAILED: $1" >&2; exit 1; }' "$job" {} \
      || failed=1
    [ "$failed" = "0" ] || fail "$arch_name/$name 编译失败"
    echo "  ✅ $name（$(find "$od" -name '*.o' | wc -l) 个 .o）"
  }

  SRC_LIST=("${GGML_BASE_SRC[@]}")
  _build_group "ggml-base" "$objroot/obj-ggml-base" "${INCLUDES_COMMON[@]}"
  SRC_LIST=("${GGML_CPU_SRC[@]}")
  _build_group "ggml-cpu" "$objroot/obj-ggml-cpu" "${INCLUDES_CPU[@]}"
  SRC_LIST=("${LLAMA_SRC[@]}")
  _build_group "llama" "$objroot/obj-llama" "${INCLUDES_LLAMA[@]}"

  # ---- 静态库 ----
  for lib in ggml-base ggml-cpu llama; do
    mapfile -t objs < <(find "$objroot/obj-$lib" -name '*.o' | sort)
    "$LLVM_AR" rcs "$objroot/lib$lib.a" "${objs[@]}" || fail "打包 lib$lib.a 失败"
  done
  echo "  ✅ 静态库打包完成"

  # ---- JNI ----
  "$CLANGXX" "${COMMON_FLAGS[@]}" \
    -std=c++17 "${THIS_CPU_FLAGS[@]}" \
    "${INCLUDES_LLAMA[@]}" \
    -c "$SRC_DIR/llama_jni.cpp" -o "$objroot/llama_jni.o" || fail "llama_jni.cpp 编译失败"

  # ---- 链接 ----
  mkdir -p "$outdir"
  "$CLANGXX" "${COMMON_FLAGS[@]}" \
    -nostdlib -shared -fuse-ld=lld \
    -Wl,--build-id=sha1 \
    -Wl,-z,max-page-size=16384 \
    -Wl,-soname,$outname \
    -Wl,--version-script="$SRC_DIR/exports.map" \
    -o "$outdir/$outname" \
    "$objroot/llama_jni.o" \
    -Wl,--start-group \
      "$objroot/libllama.a" \
      "$objroot/libggml-cpu.a" \
      "$objroot/libggml-base.a" \
      "$NDK_PREBUILT/lib/clang/19/lib/linux/libclang_rt.builtins-aarch64-android.a" \
    -Wl,--end-group \
    -llog -landroid \
    -L"$SYSROOT/usr/lib/aarch64-linux-android" \
    -lc++_shared \
    2>&1 | head -30

  [ -f "$outdir/$outname" ] || fail "$arch_name 链接失败"

  # ---- 校验 ----
  local so="$outdir/$outname"
  echo "  📦 $outname  $(stat -c%s "$so") bytes"
  echo "  NEEDED: $(readelf -d "$so" 2>/dev/null | grep NEEDED | sed 's/.*\[//;s/\]//' | tr '\n' ' ')"
  local sdot
  sdot=$(/usr/lib/llvm-18/bin/llvm-objdump -d "$so" 2>/dev/null | grep -c 'sdot')
  echo "  内核 sdot 指令数: $sdot  $([ "$sdot" -gt 0 ] && echo '（DOTPROD 已启用）' || echo '（标量回退）')"
  local njni
  njni=$(/usr/lib/llvm-18/bin/llvm-nm -D --defined-only "$so" 2>/dev/null | grep -c 'Java_io_github_programfish_lexilens_core_mt_LlamaJni_')
  echo "  JNI 导出: $njni/5 $([ "$njni" = "5" ] && echo '✅' || echo '❌')"

  # ---- 16KB 段对齐自检（第一层）----
  #
  # Android 15+ 的部分设备用 16KB 内存页。若 PT_LOAD 的 p_align 小于 16384，
  # 这类设备上 dlopen 可能直接失败（不是性能问题，是加载不了）。
  #
  # 链接时已加 -Wl,-z,max-page-size=16384，但**参数被误删/被覆盖时不会报错**，
  # 只会静默退回 4KB。所以这里必须显式验一遍，把它变成构建失败而不是线上崩溃。
  local aligns
  aligns=$(readelf -lW "$so" 2>/dev/null | awk '/^  LOAD/{print $NF}' | sort -u | tr '\n' ' ')
  if echo "$aligns" | grep -q '0x1000'; then
    echo "  ❌ 16KB 段对齐: 发现 4KB 段（$aligns）—— 检查 -Wl,-z,max-page-size=16384 是否还在"
    return 1
  fi
  echo "  16KB 段对齐: ✅（ALL LOAD p_align = $aligns）"
}

# ---------------- 执行 ----------------
#
# ⚠️ 每个 build_one 都必须检查返回值。
#
# 历史教训：build_one 里 16KB 段对齐自检失败时会 `return 1`，
# 但这里原本是裸调用（不检查 $?），所以脚本照样打印「全部完成」并 exit 0。
# 结果就是「自检报了 ❌，构建却显示成功」—— 这种假绿比没自检更危险。
# 现在改成显式检查，任何一步失败就整体失败。
BUILD_FAILED=0
case "$ARCH_MODE" in
  baseline)
    build_one "baseline" "armv8-a" "$JNILIBS" "$BUILD_DIR" "liblexilens_mt_base.so" || BUILD_FAILED=1
    ;;
  v82)
    build_one "v82" "armv8.2-a+dotprod+i8mm+fp16" "$JNILIBS" "$BUILD_DIR-v82" "liblexilens_mt_v82.so" || BUILD_FAILED=1
    ;;
  both)
    build_one "baseline" "armv8-a" "$JNILIBS" "$BUILD_DIR" "liblexilens_mt_base.so" || BUILD_FAILED=1
    build_one "v82" "armv8.2-a+dotprod+i8mm+fp16" "$JNILIBS" "$BUILD_DIR-v82" "liblexilens_mt_v82.so" || BUILD_FAILED=1
    ;;
  *) fail "未知 --arch: $ARCH_MODE（可用 baseline / v82 / both）" ;;
esac

if [ "$BUILD_FAILED" -ne 0 ]; then
  echo ""
  echo "════════════════════════════════════════════════"
  echo "❌ 构建或校验失败（见上方 ❌ 行）"
  echo "════════════════════════════════════════════════"
  exit 1
fi

echo ""
echo "════════════════════════════════════════════════"
echo "全部完成。产物："
for f in liblexilens_mt_base.so liblexilens_mt_v82.so; do
  [ -f "$JNILIBS/$f" ] && echo "  $f  $(stat -c%s "$JNILIBS/$f") bytes"
done
echo "════════════════════════════════════════════════"
