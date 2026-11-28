/**
 * llama.cpp JNI 封装
 *
 * 设计要点（见 m0/DECISIONS.md）：
 *  - n_ctx 必须 <= 1024：词表 131k，默认 4096 会分配 ~2.1GB logits 缓冲直接 OOM
 *  - 模型常驻：App 生命周期内 load 一次，不反复 load
 *  - 流式输出：JNI 层回调 Kotlin，逐 token 推送
 *  - 逐块推理：批量拼接 prompt 不可靠
 *
 * API 版本：llama.cpp @ 1e411d8f5 (v1.0 时代)
 */
#include <jni.h>
#include <string>
#include <vector>
#include <cstring>
// ⚡ v1.0.5：prefill 测速需要高精度计时
#include <chrono>
#include <android/log.h>

#include "llama.h"
#include "ggml-backend.h"
#include "ggml-cpu.h"

#define LOG_TAG "SnapLingoMT"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

// ---------------- 会话句柄 ----------------

struct LlamaSession {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    const llama_vocab * vocab = nullptr;
    int nCtx = 0;

    /**
     * ⚡ v1.8.0-exp2：最近一次 nativeTranslate 的真实性能数据。
     *
     * 【为什么存在这里】
     * 这些值在 nativeTranslate 内部已经算出来了（nPrompt 来自 llama_tokenize，
     * prefillMs 来自 tPrefill0/tPrefill1），但 JNI 返回值只有译文文本。
     * 要让 Kotlin 拿到，有两条路：
     *   ① 改 nativeTranslate 返回值（jstring → jobject）—— 要改签名和所有调用点
     *   ② 增加一个独立的 getter，由它读取这两个字段 —— 签名只增不改 ⭐ 本版采用
     *
     * 因为 llama context 不是线程安全的，所有 JNI 调用都走 Kotlin 侧的
     * `jniLock` 串行化，所以这里直接存裸字段是安全的（读写都在同一把锁内）。
     */
    int32_t lastNPrompt = 0;      // 上一次 tokenize 得到的真实 prompt token 数
    double  lastPrefillMs = 0.0;  // 上一次纯 prefill（prompt 前向）耗时，毫秒
    int32_t lastDecodeTokens = 0; // 上一次生成阶段的 token 数
    double  lastDecodeMs = 0.0;   // 上一次生成阶段耗时，毫秒
};

static inline LlamaSession * asSession(jlong handle) {
    return reinterpret_cast<LlamaSession *>(handle);
}

static std::string toStdString(JNIEnv * env, jstring js) {
    if (!js) return "";
    const char * c = env->GetStringUTFChars(js, nullptr);
    std::string s(c ? c : "");
    if (c) env->ReleaseStringUTFChars(js, c);
    return s;
}

// ---------------- 加载 / 释放 ----------------

extern "C" JNIEXPORT jlong JNICALL
Java_io_github_programfish_lexilens_core_mt_LlamaJni_nativeLoad(
        JNIEnv * env, jobject, jstring jModelPath, jint nCtx, jint nThreads, jint nGpuLayers) {

    const std::string modelPath = toStdString(env, jModelPath);

    llama_backend_init();
    // ⚠️ 关键：llama.cpp v1.0 起 backend 不再自动注册。
    //   - ggml_backend_load_all() 只扫描**动态库(.so)**，对静态链接无效
    //   - 我们是把 ggml-cpu 静态编进来的，所以必须**手动注册** CPU backend
    //   否则 llama_model_load_from_file 报 "no backends are loaded"
    ggml_backend_load_all();               // 动态后端（Android 上一般没有，无害）
    static bool backendRegistered = false;
    if (!backendRegistered) {
        ggml_backend_reg_t cpuReg = ggml_backend_cpu_reg();
        if (cpuReg) {
            ggml_backend_register(cpuReg);
            backendRegistered = true;
            LOGI("CPU backend registered: %s", ggml_backend_reg_name(cpuReg));
        } else {
            LOGE("ggml_backend_cpu_reg() returned null");
        }
    }
    llama_log_set([](ggml_log_level level, const char * text, void *) {
        if (level == GGML_LOG_LEVEL_ERROR) LOGE("llama: %s", text);
    }, nullptr);

    auto * s = new LlamaSession();
    s->nCtx = nCtx;

    llama_model_params mparams = llama_model_default_params();
    mparams.n_gpu_layers = nGpuLayers;
    // v1.0 API：用 load_mode 取代 use_mmap / use_mlock
    // MMAP 让权重走页缓存，RSS 不计入堆内存（M0-T4 实测峰值仅 573MB）
    mparams.load_mode = LLAMA_LOAD_MODE_MMAP;

    LOGI("loading model: %s", modelPath.c_str());
    s->model = llama_model_load_from_file(modelPath.c_str(), mparams);
    if (!s->model) {
        LOGE("failed to load model");
        delete s;
        return 0;
    }
    s->vocab = llama_model_get_vocab(s->model);

    llama_context_params cparams = llama_context_default_params();
    cparams.n_ctx = static_cast<uint32_t>(nCtx);
    // ⚡ 性能：n_batch / n_ubatch
    //
    // 【实测结论：256 最优，别调大】
    //  aarch64 STQ1_0，pp512，t=6：
    //    n_batch=256  → 45.1 t/s   ← 最优
    //    n_batch=512  → 43.6 t/s
    //    n_batch=2048 → 36.9 t/s   ← 反而慢 18%
    //
    // 原因：STQ 是**计算密集**（位运算解码），不是带宽受限。
    //  batch 越大 → 临时缓冲越大 → L2 cache 命中率下降 → 纯损失。
    // （注意：这与 Q4_K 等 GEMM 格式的结论相反，那些格式 batch 大才有优势）
    cparams.n_batch = 256;
    cparams.n_ubatch = 128;
    cparams.n_threads = nThreads;
    cparams.n_threads_batch = nThreads;
    // 注：KV cache 量化（type_k/type_v = GGML_TYPE_Q8_0）虽然头文件里有字段，
    // 但对 1.25bit STQ 模型属 EXPERIMENTAL，实测有崩溃风险，**不启用**。
    cparams.no_perf = true;

    s->ctx = llama_init_from_model(s->model, cparams);
    if (!s->ctx) {
        LOGE("failed to create context");
        llama_model_free(s->model);
        delete s;
        return 0;
    }

    LOGI("model loaded, n_ctx=%d n_threads=%d", nCtx, nThreads);
    return reinterpret_cast<jlong>(s);
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_programfish_lexilens_core_mt_LlamaJni_nativeFree(
        JNIEnv *, jobject, jlong handle) {
    auto * s = asSession(handle);
    if (!s) return;
    if (s->ctx) llama_free(s->ctx);
    if (s->model) llama_model_free(s->model);
    delete s;
    llama_backend_free();
}

// ---------------- 推理 ----------------

extern "C" JNIEXPORT jstring JNICALL
Java_io_github_programfish_lexilens_core_mt_LlamaJni_nativeTranslate(
        JNIEnv * env, jobject, jlong handle,
        jstring jPrompt, jint maxTokens, jfloat temperature,
        jfloat topP, jfloat repeatPenalty, jobject jListener) {

    auto * s = asSession(handle);
    if (!s || !s->ctx) return env->NewStringUTF("");

    const std::string prompt = toStdString(env, jPrompt);

    // ---- 0. 套聊天模板（v13 修复）----
    // llama_chat_apply_template(nullptr,...) 的启发式匹配把混元模板错认成
    // ChatML（<|im_start|>），而混元词表里根本没有这些特殊 token，
    // 整串被拆成垃圾文本 token（真机症状：<| 雪崩）。
    // 本地基准（--jinja 代码路径）证明正确格式为：
    //   <｜hy_begin▁of▁sentence｜><｜hy_User｜>{text}<｜hy_Assistant｜>
    // 硬拼该串 + parse_special=true → token 序列与 --jinja 100% 一致
    // （基准：120000,120006,...,120007，已在 aarch64 本地逐 token 验证）。
    // 注意：此串自带 BOS，tokenize 必须 add_special=false（保持下方不变）。
    std::string templatedPrompt;
    templatedPrompt.reserve(prompt.size() + 96);
    templatedPrompt += "<｜hy_begin▁of▁sentence｜>";
    templatedPrompt += "<｜hy_User｜>";
    templatedPrompt += prompt;
    templatedPrompt += "<｜hy_Assistant｜>";
    LOGI("templated prompt length=%zu", templatedPrompt.size());

    const char * promptForTok = templatedPrompt.c_str();
    const size_t promptForTokLen = templatedPrompt.size();
    // 关键：聊天模板自己已输出 BOS（<｜hy_begin▁of▁sentence｜>），
    // tokenize 时绝不能再 add_special，否则双重 BOS → 模型输出错乱。
    // 这与 llama.cpp 官方 completion.cpp:269 的做法一致：
    //   const bool add_bos = llama_vocab_get_add_bos(vocab) && !params.use_jinja;
    const bool addSpecial = false;

    // ---- 1. tokenize（v1.0：7 个参数，多一个 parse_special）----
    int32_t nPrompt = llama_tokenize(
        s->vocab, promptForTok, static_cast<int32_t>(promptForTokLen),
        nullptr, 0, addSpecial, /*parse_special=*/true);
    if (nPrompt < 0) nPrompt = -nPrompt;   // 返回负数是所需长度

    std::vector<llama_token> tokens(nPrompt);
    const int32_t got = llama_tokenize(
        s->vocab, promptForTok, static_cast<int32_t>(promptForTokLen),
        tokens.data(), static_cast<int32_t>(tokens.size()), addSpecial, /*parse_special=*/true);
    if (got <= 0) {
        LOGE("tokenize failed");
        return env->NewStringUTF("");
    }
    nPrompt = got;

    if (nPrompt > s->nCtx - 8) {
        LOGE("prompt too long: %d > %d", nPrompt, s->nCtx);
        return env->NewStringUTF("");
    }

    // 诊断：dump 头部 token id，真机直接与本地基准（120000,120006,...）比对
    {
        std::string dump;
        const int32_t head = nPrompt < 12 ? nPrompt : 12;
        for (int32_t i = 0; i < head; ++i) {
            dump += std::to_string(tokens[i]);
            if (i + 1 < head) dump += ',';
        }
        LOGI("prompt tokens n=%d head=[%s]", nPrompt, dump.c_str());
    }

    // ---- 2. 回调 ----
    // ⚠️ 这里极易踩坑（2026-11-15 真机崩过一次）：
    //  GetMethodID 按**字符串名**查找，若 R8 混淆改了方法名，它会返回 null 并**挂起一个
    //  NoSuchMethodError 异常**。此时若继续调用 NewStringUTF / CallVoidMethod，ART 会直接
    //  抛 "JNI DETECTED ERROR IN APPLICATION: ... called with pending exception" → 进程秒崩。
    // 因此必须：① 查完立刻 check 异常并清掉 ② 拿不到 methodID 就降级为「无回调」模式。
    jclass listenerClass = env->GetObjectClass(jListener);
    jmethodID onTokenMethod = nullptr;
    if (jListener && listenerClass) {
        onTokenMethod = env->GetMethodID(listenerClass, "onToken", "(Ljava/lang/String;)V");
        if (env->ExceptionCheck()) {
            env->ExceptionClear();      // 清掉 NoSuchMethodError，避免后续调用触发 JNI abort
            onTokenMethod = nullptr;
        }
        if (!onTokenMethod) {
            LOGI("onToken not found (obfuscated?) -> continue WITHOUT streaming callback");
        }
        env->DeleteLocalRef(listenerClass);
    }

    // ---- 3. sampler chain（v1.0：penalties 需要 n_vocab 作首参）----
    llama_sampler_chain_params sparams = llama_sampler_chain_default_params();
    llama_sampler * smpl = llama_sampler_chain_init(sparams);

    const int32_t nVocab = llama_vocab_n_tokens(s->vocab);
    llama_sampler_chain_add(
        smpl,
        llama_sampler_init_penalties(nVocab, 64, repeatPenalty, 0.0f, 0.0f));

    if (temperature <= 0.01f) {
        llama_sampler_chain_add(smpl, llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(smpl, llama_sampler_init_top_k(20));
        llama_sampler_chain_add(smpl, llama_sampler_init_top_p(topP, 1));
        llama_sampler_chain_add(smpl, llama_sampler_init_temp(temperature));
        llama_sampler_chain_add(smpl, llama_sampler_init_dist(LLAMA_DEFAULT_SEED));
    }

    // ---- 4. 主循环 ----
    std::string output;
    output.reserve(static_cast<size_t>(maxTokens) * 4);

    llama_batch batch = llama_batch_init(512, 0, 1);
    int32_t nPast = 0;

    // ⚡ 4.1 prompt 分批 prefill
    //
    // 【v15】改成批量 decode（原来逐 token，14 token = 14 次完整前向，巨大浪费）
    // 【v19 修复致命 bug】之前一次把**全部** prompt 塞进 batch，但
    //   llama_decode 硬性要求 n_tokens <= n_batch（我们 n_batch=256）。
    //   prompt 超过 256 token 时 ggml 内部 GGML_ASSERT 失败 → ggml_abort() → SIGABRT。
    //   真机实测：预热第 3 档 640 token 时直接崩（DefaultDispatch 线程 SIGABRT）。
    //
    //   现在按 n_batch 分批：每批最多 n_batchChunk 个 token，
    //   只有**全局最后一个** token 请求 logits（其余批的 logits 不需要，省内存）。
    {
        int32_t nBatchChunk = 0;
        {
            // 从 context 取实际生效的 n_batch（llama.cpp 可能内部调整）
            // 安全起见用保守值 256（与我们 cparams.n_batch 一致）
            nBatchChunk = 256;
        }
        // ⚡ v1.0.5：给 prefill 单独计时。
        //
        // ⚡ v1.8.0-exp2：这段注释历史上写着「尚未生效」，**已过时**。
        //   当时的背景：.so 是预编译产物、本机无法重编，所以计时只打印 LOGI，
        //   Kotlin 拿不到，速度统计只能靠字符数估算（中英误差方向相反，
        //   造成「中译英 prefill 慢一半」的显示假象）。
        //
        //   现在（v1.8.0-exp2）情况变了：
        //     ① tools/build_native.sh 能在本机增量重编（缓存完整：171 个 llama .o）
        //     ② 结果写入 s->lastNPrompt / s->lastPrefillMs
        //     ③ 新增 JNI getter nativeLastPerf() 把它们取回 Kotlin
        //   → 数据链路完整，App 显示的是 llama_tokenize 的**真实值**，不再是估算。
        //
        //   首字时长（ttft）原来混着四段：JNI 转换 / tokenize / 真 prefill / 首 token 采样。
        //   现在只有第三段被单独测出来，`ttft - prefillSec` 才第一次是真数值。
        //
        // 【为什么要分开测】prefill 和 decode 的优化手段完全不同：
        //   - prefill 慢 → STQ 无 GEMM，只能逐 token 前向；靠减 prompt 长度或换量化
        //   - decode 慢  → 受内存带宽限制，靠降 n_ctx / 换更小模型
        // 混在一个总耗时里就只能猜。
        const auto tPrefill0 = std::chrono::steady_clock::now();
        for (int32_t start = 0; start < nPrompt; start += nBatchChunk) {
            const int32_t cnt = std::min(nBatchChunk, nPrompt - start);
            for (int32_t j = 0; j < cnt; ++j) {
                const int32_t idx = start + j;
                batch.token[j]     = tokens[idx];
                batch.pos[j]       = idx;
                batch.n_seq_id[j]  = 1;
                batch.seq_id[j][0] = 0;
                // 只有整段 prompt 的最后一个 token 需要 logits
                batch.logits[j]    = (idx == nPrompt - 1);
            }
            batch.n_tokens = cnt;
            if (llama_decode(s->ctx, batch) != 0) {
                LOGE("prompt decode failed at chunk start=%d cnt=%d", start, cnt);
                llama_batch_free(batch);
                llama_sampler_free(smpl);
                return env->NewStringUTF("");
            }
            nPast += cnt;
        }
        const auto tPrefill1 = std::chrono::steady_clock::now();
        const double prefillMs =
            std::chrono::duration<double, std::milli>(tPrefill1 - tPrefill0).count();
        LOGI("prefill n=%d %.0fms %.1f tok/s",
             nPrompt, prefillMs, nPrompt / (prefillMs / 1000.0));

        /**
         * ⚡ v1.8.0-exp2：把真实值存进 session，供 Kotlin 通过 nativeLastPerf 读取。
         *
         * 之前这里只有 LOGI，数据只进 logcat，Kotlin 拿不到，
         * 所以 App 里显示的是「用字符数估算的 token」——中英误差方向相反，
         * 造成「中译英 prefill 慢一半」的显示假象。
         *
         * 现在这里存的是 **llama_tokenize 的真实结果**，不再有任何估算。
         */
        s->lastNPrompt = nPrompt;
        s->lastPrefillMs = prefillMs;
    }

    llama_token tok = llama_sampler_sample(smpl, s->ctx, -1);

    // 4.2 逐 token 生成
    //
    // ⚡ v23【崩溃修复】流式回调不能把「半个汉字」传给 NewStringUTF
    //
    // 【真机崩溃】Abort message:
    //   JNI DETECTED ERROR IN APPLICATION:
    //   input is not valid Modified UTF-8: illegal continuation byte 0
    //
    // 【根因】llama_token_to_piece 返回的是**字节片段**，一个汉字（UTF-8 3 字节）
    //   可能被拆到 2~3 个 token 里。原来直接 NewStringUTF(piece) →
    //   piece 是残缺的 UTF-8 序列 → ART 校验失败 → abort()（不是异常，是直接杀进程）。
    //
    // 【修复】维护一个「待发送字节缓冲」：
    //   - 每 token 的字节先 append 到 pendingBytes
    //   - 然后从 pendingBytes 里扫出**所有完整的 UTF-8 字符**送出
    //   - 不完整的尾巴留在 pendingBytes 里等下一个 token 补齐
    //   这样 NewStringUTF 永远不会收到非法序列。
    std::string pendingBytes;   // 尚未凑成完整 UTF-8 字符的字节尾巴

    // 返回 buf[0..len) 中「最后一个完整 UTF-8 字符的结束位置」
    // 即：最后那个可能不完整的字符起点
    auto completeUtf8Len = [](const std::string & s) -> size_t {
        const size_t n = s.size();
        if (n == 0) return 0;
        // 从末尾最多回看 3 字节，找起始字节
        size_t i = n;
        int back = 0;
        while (i > 0 && back < 4) {
            --i;
            ++back;
            const unsigned char c = static_cast<unsigned char>(s[i]);
            if ((c & 0xC0) != 0x80) {
                // 找到起始字节，判断该字符应有几个字节
                int need = 1;
                if ((c & 0x80) == 0x00)      need = 1;
                else if ((c & 0xE0) == 0xC0) need = 2;
                else if ((c & 0xF0) == 0xE0) need = 3;
                else if ((c & 0xF8) == 0xF0) need = 4;
                else return 0;               // 非法起始字节，全部丢掉

                const size_t have = n - i;
                if (have < static_cast<size_t>(need)) {
                    // 该字符还没凑齐 → 只送出它之前的部分
                    return i;
                }
                return n;                    // 已完整
            }
        }
        // 全是续字节（异常情况）→ 全部保留
        return 0;
    };

    // ⚡ v1.8.0-exp2：decode 阶段计时起点（与 prefill 完全分开）
    const auto tDecode0 = std::chrono::steady_clock::now();
    int32_t nDecodeTokens = 0;   // 实际生成的 token 数（不含 EOG）
    for (int i = 0; i < maxTokens; ++i) {
        if (llama_vocab_is_eog(s->vocab, tok)) break;

        char buf[512];
        const int n = llama_token_to_piece(
            s->vocab, tok, buf, sizeof(buf), 0, /*special=*/false);
        if (n > 0) {
            std::string piece(buf, n);
            output += piece;
            if (onTokenMethod) {
                pendingBytes += piece;

                const size_t cut = completeUtf8Len(pendingBytes);
                if (cut > 0) {
                    std::string ready = pendingBytes.substr(0, cut);
                    pendingBytes.erase(0, cut);

                    // ready 一定是完整 UTF-8 序列，NewStringUTF 安全
                    jstring jPiece = env->NewStringUTF(ready.c_str());
                    if (jPiece) {
                        env->CallVoidMethod(jListener, onTokenMethod, jPiece);
                        env->DeleteLocalRef(jPiece);
                    }
                    // 回调里若抛了 Kotlin 异常（或 JNI 层出错），清掉并停止流式，
                    // 但**不中断生成**——完整译文最终仍会返回给 Kotlin。
                    if (env->ExceptionCheck()) {
                        env->ExceptionClear();
                        onTokenMethod = nullptr;
                        LOGI("exception in onToken callback -> streaming disabled");
                    }
                }
            }
        }

        batch.n_tokens = 1;
        batch.token[0] = tok;
        batch.pos[0] = nPast++;
        batch.n_seq_id[0] = 1;
        batch.seq_id[0][0] = 0;
        batch.logits[0] = true;
        if (llama_decode(s->ctx, batch) != 0) {
            LOGE("decode failed at gen %d", i);
            break;
        }
        tok = llama_sampler_sample(smpl, s->ctx, -1);
        ++nDecodeTokens;
    }
    // ⚡ v1.8.0-exp2：decode 阶段结束，存进 session
    {
        const auto tDecode1 = std::chrono::steady_clock::now();
        s->lastDecodeTokens = nDecodeTokens;
        s->lastDecodeMs =
            std::chrono::duration<double, std::milli>(tDecode1 - tDecode0).count();
        LOGI("decode n=%d %.0fms %.1f tok/s",
             nDecodeTokens, s->lastDecodeMs,
             s->lastDecodeMs > 0.0 ? nDecodeTokens / (s->lastDecodeMs / 1000.0) : 0.0);
    }

    // 生成结束：把残留的尾巴也送出去（可能是 EOG 前的残字，通常为空）
    if (onTokenMethod && !pendingBytes.empty()) {
        // 尾巴可能仍是残缺序列（比如生成被 maxTokens 截断）→ 再截一次，
        // 只送完整部分；剩下实在凑不齐的直接丢弃（否则 NewStringUTF 会 abort）。
        const size_t cut = completeUtf8Len(pendingBytes);
        if (cut > 0) {
            std::string ready = pendingBytes.substr(0, cut);
            jstring jPiece = env->NewStringUTF(ready.c_str());
            if (jPiece) {
                env->CallVoidMethod(jListener, onTokenMethod, jPiece);
                env->DeleteLocalRef(jPiece);
            }
            if (env->ExceptionCheck()) env->ExceptionClear();
        }
        pendingBytes.clear();
    }

    llama_batch_free(batch);
    llama_sampler_free(smpl);

    // ⚡ v23：output 也可能以残字节结尾（生成被 maxTokens 截断时），
    //   同样只返回完整的 UTF-8 部分，否则 NewStringUTF 会 abort。
    {
        const size_t cut = completeUtf8Len(output);
        if (cut < output.size()) {
            LOGI("output tail trimmed: %zu -> %zu bytes", output.size(), cut);
            output.resize(cut);
        }
    }
    return env->NewStringUTF(output.c_str());
}

extern "C" JNIEXPORT void JNICALL
Java_io_github_programfish_lexilens_core_mt_LlamaJni_nativeReset(
        JNIEnv *, jobject, jlong handle) {
    auto * s = asSession(handle);
    if (s && s->ctx) {
        llama_memory_clear(llama_get_memory(s->ctx), /*data=*/false);
    }
}

/**
 * ⚡ v1.8.0-exp2 新增：取回上一次 nativeTranslate 的真实性能数据。
 *
 * ## 为什么要有这个函数
 *
 * prefill / decode 的计时与真实 token 数，nativeTranslate 内部**早就算好了**
 * （nPrompt 来自 llama_tokenize，prefillMs 来自 tPrefill0/tPrefill1），
 * 但历史上只通过 LOGI 打到 logcat —— Kotlin 拿不到，App 里只能显示
 * 「用字符数估算的 token」，中英误差方向相反，造成「中译英 prefill 慢一半」的假象。
 *
 * ## 为什么不改 nativeTranslate 的返回值
 *
 * 改 `jstring` → `jobject` 要连带改 Kotlin 的 `external fun` 声明、所有调用点、
 * 以及可能的 R8 混淆规则。而新增一个 getter 是**纯增量**：
 *   - 旧签名一字不动，旧调用点一行不改
 *   - 出问题可以单独绕过，不影响主流程
 *
 * ## 返回格式
 *
 * `long[4]`，单位统一为：
 *   [0] nPrompt        真实 prompt token 数
 *   [1] prefillMs      纯 prefill 耗时（毫秒）
 *   [2] decodeTokens   实际生成 token 数
 *   [3] decodeMs       生成阶段耗时（毫秒）
 *
 * 用 long[] 而不用 double[] 是为了跨 JNI 零转换开销；毫秒保留整数精度足够。
 * 若 handle 无效或从未调用过 nativeTranslate，返回全 0 数组（Kotlin 侧据此判定「无数据」）。
 *
 * ⚠️ 调用时机：必须在 nativeTranslate 返回之后、下一次 nativeTranslate/reset 之前读取。
 *    现有代码在 `jniLock` 内串行调用，天然满足。
 */
extern "C" JNIEXPORT jlongArray JNICALL
Java_io_github_programfish_lexilens_core_mt_LlamaJni_nativeLastPerf(
        JNIEnv * env, jobject, jlong handle) {
    jlong buf[4] = {0, 0, 0, 0};
    auto * s = asSession(handle);
    if (s) {
        buf[0] = static_cast<jlong>(s->lastNPrompt);
        buf[1] = static_cast<jlong>(s->lastPrefillMs + 0.5);   // 四舍五入到毫秒
        buf[2] = static_cast<jlong>(s->lastDecodeTokens);
        buf[3] = static_cast<jlong>(s->lastDecodeMs + 0.5);
    }
    jlongArray arr = env->NewLongArray(4);
    if (arr) env->SetLongArrayRegion(arr, 0, 4, buf);
    return arr;
}