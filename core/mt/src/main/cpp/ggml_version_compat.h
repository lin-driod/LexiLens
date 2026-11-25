/*
 * 版本宏 —— ⚡ v1.3.0 (H4)
 *
 * ## 为什么单独做一个头文件，而不是写在编译命令行里
 *
 * 这两个宏是**字符串**：
 *     #define GGML_VERSION "0.19.0"
 *
 * 通过 `-DGGML_VERSION="0.19.0"` 传，要经过三层引号转义：
 *   1. bash 数组
 *   2. 生成的 job 脚本
 *   3. clang 命令行
 * 实测三层里任何一层都可能把双引号吃掉，结果变成 `-DGGML_VERSION=0.19.0`
 * → `error: invalid suffix '.0' on floating constant`。
 *
 * 用 `-include` 强制包含这个头文件，引号只出现在**文件内容**里，
 * 不经过任何 shell 解析，彻底断掉这类问题。
 *
 * ## 值从哪里来
 *
 * `core/mt/src/main/cpp/CMakeLists.txt` 里原有：
 *     target_compile_definitions(ggml-base PRIVATE
 *         GGML_VERSION="0.19.0" GGML_COMMIT="1e411d8f5")
 * 这里保持一致 —— 将来升级 llama.cpp 子模块时**两处都要改**。
 *
 * 注意：这两个只被 `ggml_version()` / `ggml_commit()` 用来返回字符串，
 * 不参与任何计算或 ABI，所以值不影响二进制行为。
 */
#ifndef SNAPLINGO_GGML_VERSION_H
#define SNAPLINGO_GGML_VERSION_H

#ifndef GGML_VERSION
#define GGML_VERSION "0.19.0"
#endif

#ifndef GGML_COMMIT
#define GGML_COMMIT "1e411d8f5"
#endif

#endif /* SNAPLINGO_GGML_VERSION_H */