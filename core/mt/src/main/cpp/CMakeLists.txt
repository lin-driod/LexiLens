cmake_minimum_required(VERSION 3.22.1)
project(snaplingo_mt)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(LLAMA_ROOT ${CMAKE_CURRENT_SOURCE_DIR}/llama.cpp)

# 关键：静态库要以 PIC 编译，否则链接成 .so 时会报
# "relocation R_AARCH64_ADR_PREL_PG_HI21 ... recompile with -fPIC"
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# ---------- llama.cpp 源码集 ----------
file(GLOB GGML_BASE_SRC ${LLAMA_ROOT}/ggml/src/*.c ${LLAMA_ROOT}/ggml/src/*.cpp)
list(FILTER GGML_BASE_SRC EXCLUDE REGEX "ggml-aarch64\\.c$|ggml-cpu/.*")

file(GLOB_RECURSE GGML_CPU_SRC ${LLAMA_ROOT}/ggml/src/ggml-cpu/*.c ${LLAMA_ROOT}/ggml/src/ggml-cpu/*.cpp)
# 排除第三方加速后端与异构架构（我们只编 ARM64 CPU 路径）
list(FILTER GGML_CPU_SRC EXCLUDE REGEX "ggml-cpu/(kleidiai|llamafile|spacemit|amx|hbm)/.*")
list(FILTER GGML_CPU_SRC EXCLUDE REGEX "ggml-cpu/arch/(x86|powerpc|s390x|riscv|loongarch)/.*")

# 关键：src/models/ 下有 141 个模型实现（qwen/bert/t5/gpt2 等子类），
# 必须编进来，否则运行时找不到这些类的 vtable（dlopen 报 cannot locate symbol _ZTV...）
file(GLOB_RECURSE LLAMA_SRC ${LLAMA_ROOT}/src/*.cpp)

add_library(ggml-base STATIC ${GGML_BASE_SRC})
add_library(ggml-cpu STATIC ${GGML_CPU_SRC})
add_library(llama STATIC ${LLAMA_SRC})

target_include_directories(ggml-base PUBLIC
    ${LLAMA_ROOT}/ggml/include
    ${LLAMA_ROOT}/ggml/src
)
target_include_directories(ggml-cpu PUBLIC
    ${LLAMA_ROOT}/ggml/include
    ${LLAMA_ROOT}/ggml/src
    ${LLAMA_ROOT}/ggml/src/ggml-cpu
)
target_include_directories(llama PUBLIC
    ${LLAMA_ROOT}/include
    ${LLAMA_ROOT}/src
    ${LLAMA_ROOT}/ggml/include
)

# 平台宏
target_compile_definitions(ggml-base PRIVATE
    GGML_USE_ACCELERATE=0
    GGML_VERSION="0.19.0"
    GGML_COMMIT="1e411d8f5"
)
target_compile_definitions(ggml-cpu PRIVATE
    GGML_USE_LLAMAFILE=OFF
    GGML_SCHED_MAX_COPIES=4
    GGML_VERSION="0.19.0"
    GGML_COMMIT="1e411d8f5"
)

# 共享 JNI 库
add_library(snaplingo_mt SHARED llama_jni.cpp)

target_include_directories(snaplingo_mt PRIVATE ${LLAMA_ROOT}/include)

target_link_libraries(snaplingo_mt PRIVATE llama ggml-cpu ggml-base log android)