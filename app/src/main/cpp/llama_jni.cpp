// Minimal JNI bridge to llama.cpp (pinned to tag b7990 in CMakeLists.txt: the first tag with the qwen35 architecture, PR #19468 / fc0fe4004).
// One model + one context per handle. The Kotlin side guarantees that only ONE handle exists at a time.
#include <jni.h>
#include <android/log.h>

#include <algorithm>
#include <atomic>
#include <string>
#include <vector>

#include "llama.h"

#define TAG "ProtoAI_LocalLLM"

namespace {

struct Handle {
    llama_model *model = nullptr;
    llama_context *ctx = nullptr;
    int n_ctx = 0;
    int n_threads = 4;
    std::atomic<bool> cancel{false};
    // KV-cache reuse: the tokens currently held in sequence 0 of the context ...
    std::vector<llama_token> cached;
    // ... and a snapshot of the state right after the system prompt, so recurrent / hybrid models (Qwen 3.5, LFM2.5),
    // which cannot drop only the tail of their state, can still skip re-reading the system prompt.
    std::vector<llama_token> sys_tokens;
    std::vector<uint8_t> sys_state;
};

bool g_backend = false;
std::string g_error;
std::string g_log;   // warnings and errors printed by llama.cpp during the current load

void log_cb(enum ggml_log_level level, const char *text, void *) {
    if (level == GGML_LOG_LEVEL_ERROR || level == GGML_LOG_LEVEL_WARN) {
        __android_log_print(level == GGML_LOG_LEVEL_ERROR ? ANDROID_LOG_ERROR : ANDROID_LOG_WARN, TAG, "%s", text);
        g_log += text;
        if (g_log.size() > 3000) g_log.erase(0, g_log.size() - 3000);
    }
}

std::string tail_of_log() {
    std::string t = g_log;
    while (!t.empty() && (t.back() == '\n' || t.back() == ' ')) t.pop_back();
    if (t.size() > 360) t = t.substr(t.size() - 360);
    size_t nl = t.find('\n');
    if (nl != std::string::npos && t.size() > 200) t = t.substr(nl + 1);
    return t;
}

void throw_java(JNIEnv *env, const std::string &msg) {
    jclass cls = env->FindClass("java/lang/RuntimeException");
    if (cls != nullptr) env->ThrowNew(cls, msg.c_str());
}

std::string to_std(JNIEnv *env, jstring s) {
    if (s == nullptr) return std::string();
    const char *c = env->GetStringUTFChars(s, nullptr);
    std::string out(c ? c : "");
    if (c) env->ReleaseStringUTFChars(s, c);
    return out;
}

}  // namespace

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_screenai_assistant_local_LlamaNative_load(JNIEnv *env, jobject, jstring jpath, jint nCtx, jint threads, jboolean useMmap) {
    if (!g_backend) {
        llama_log_set(log_cb, nullptr);
        llama_backend_init();
        g_backend = true;
    }
    std::string path = to_std(env, jpath);
    g_log.clear();
    __android_log_print(ANDROID_LOG_INFO, TAG, "load: path=%s n_ctx=%d threads=%d", path.c_str(), (int) nCtx, (int) threads);
    llama_model_params mp = llama_model_default_params();
    // Memory-safe CPU settings for the Dimensity 6080: no GPU, no mlock. With mmap the kernel pages the read-only weights
    // straight from flash storage instead of copying them into the app's heap.
    mp.n_gpu_layers = 0;
    mp.use_mmap = useMmap;
    mp.use_mlock = false;
    llama_model *model = llama_model_load_from_file(path.c_str(), mp);
    bool mmapUsed = useMmap;
    if (model == nullptr) {
        std::string detail = tail_of_log();
        g_error = std::string("llama.cpp failed on \"") + path + "\" (mmap " + (useMmap ? "on" : "off") + "): " +
                  (detail.empty() ? std::string("no details from llama.cpp") : detail);
        __android_log_print(ANDROID_LOG_ERROR, TAG, "%s", g_error.c_str());
        return 0;
    }
    __android_log_print(ANDROID_LOG_INFO, TAG, "model loaded (mmap=%s)", mmapUsed ? "yes" : "no");
    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = (uint32_t) nCtx;
    cp.n_batch = 512;
    cp.n_ubatch = 512;
    // flash attention: let llama.cpp enable it wherever the architecture supports it
    cp.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_AUTO;
    // 4 threads: the two efficiency cores of the Dimensity 6080 would only make the fast cores wait for them
    const int nt = (threads > 0 && threads < 4) ? threads : 4;
    cp.n_threads = nt;
    cp.n_threads_batch = nt;
    llama_context *ctx = llama_init_from_model(model, cp);
    if (ctx == nullptr) {
        llama_model_free(model);
        g_error = "The model loaded but its context could not be created (out of memory?): " + tail_of_log();
        return 0;
    }
    Handle *h = new Handle();
    h->model = model;
    h->ctx = ctx;
    h->n_ctx = nCtx;
    h->n_threads = nt;
    return (jlong) (intptr_t) h;
}

JNIEXPORT jstring JNICALL
Java_com_screenai_assistant_local_LlamaNative_lastError(JNIEnv *env, jobject) {
    return env->NewStringUTF(g_error.c_str());
}

JNIEXPORT void JNICALL
Java_com_screenai_assistant_local_LlamaNative_cancel(JNIEnv *, jobject, jlong handle) {
    Handle *h = (Handle *) (intptr_t) handle;
    if (h != nullptr) h->cancel.store(true);
}

JNIEXPORT void JNICALL
Java_com_screenai_assistant_local_LlamaNative_free(JNIEnv *, jobject, jlong handle) {
    Handle *h = (Handle *) (intptr_t) handle;
    if (h == nullptr) return;
    if (h->ctx != nullptr) llama_free(h->ctx);
    if (h->model != nullptr) llama_model_free(h->model);
    delete h;
}

/** Applies the model's own chat template to (role, content) pairs, runs generation, returns UTF-8 bytes of the reply. */
JNIEXPORT jbyteArray JNICALL
Java_com_screenai_assistant_local_LlamaNative_generate(JNIEnv *env, jobject, jlong handle, jobjectArray jroles,
                                                       jobjectArray jcontents, jint maxNew, jfloat temp, jboolean jsonStop, jboolean noThink) {
    Handle *h = (Handle *) (intptr_t) handle;
    if (h == nullptr || h->ctx == nullptr) {
        throw_java(env, "No local model is loaded.");
        return nullptr;
    }
    h->cancel.store(false);

    const jsize n = env->GetArrayLength(jroles);
    std::vector<std::string> roles((size_t) n), contents((size_t) n);
    for (jsize i = 0; i < n; i++) {
        jstring r = (jstring) env->GetObjectArrayElement(jroles, i);
        jstring c = (jstring) env->GetObjectArrayElement(jcontents, i);
        roles[(size_t) i] = to_std(env, r);
        contents[(size_t) i] = to_std(env, c);
        env->DeleteLocalRef(r);
        env->DeleteLocalRef(c);
    }
    std::vector<llama_chat_message> msgs((size_t) n);
    for (jsize i = 0; i < n; i++) {
        msgs[(size_t) i].role = roles[(size_t) i].c_str();
        msgs[(size_t) i].content = contents[(size_t) i].c_str();
    }

    const char *tmplC = llama_model_chat_template(h->model, nullptr);
    std::string tmplStr = tmplC != nullptr ? tmplC : "chatml";
    std::string prompt;
    const bool isChatMl = (tmplStr == "chatml" || tmplStr.find("<|im_start|>") != std::string::npos);
    if (tmplStr == "chatml" || tmplStr.find("<|im_start|>") != std::string::npos) {
        // Qwen 2.5 / Qwen 3.5 (ChatML). Built by hand because the Jinja template of Qwen 3.5 is not in llama.cpp's built-in list.
        for (jsize i = 0; i < n; i++) {
            prompt += "<|im_start|>" + roles[(size_t) i] + "\n" + contents[(size_t) i] + "<|im_end|>\n";
        }
        prompt += "<|im_start|>assistant\n";
        // fast non-thinking mode: an empty think block, so the model answers at once instead of reasoning for 30 s on the CPU
        if (noThink) prompt += "<think>\n\n</think>\n\n";
    } else {
        std::vector<char> buf(8192);
        int32_t len = llama_chat_apply_template(tmplStr.c_str(), msgs.data(), msgs.size(), true, buf.data(), (int32_t) buf.size());
        if (len > (int32_t) buf.size()) {
            buf.resize((size_t) len + 16);
            len = llama_chat_apply_template(tmplStr.c_str(), msgs.data(), msgs.size(), true, buf.data(), (int32_t) buf.size());
        }
        if (len < 0) {
            throw_java(env, "This model's chat template is not supported.");
            return nullptr;
        }
        prompt.assign(buf.data(), (size_t) len);
    }

    const llama_vocab *vocab = llama_model_get_vocab(h->model);
    std::vector<llama_token> toks(prompt.size() + 16);
    int32_t nTok = llama_tokenize(vocab, prompt.c_str(), (int32_t) prompt.size(), toks.data(), (int32_t) toks.size(), true, true);
    if (nTok < 0) {
        toks.resize((size_t) (-nTok));
        nTok = llama_tokenize(vocab, prompt.c_str(), (int32_t) prompt.size(), toks.data(), (int32_t) toks.size(), true, true);
    }
    if (nTok <= 0) {
        throw_java(env, "Couldn't tokenize the prompt.");
        return nullptr;
    }
    int budget = h->n_ctx - nTok - 1;
    if (budget < 16) {
        throw_java(env, "The prompt is too long for the local model's context window.");
        return nullptr;
    }
    int limit = std::min((int) maxNew, budget);

    // ---- KV-cache reuse -------------------------------------------------------------------------------------------------
    // 1) keep the longest common prefix with what is already in the cache (system prompt + earlier turns) and drop only the tail:
    //    llama_memory_seq_rm(mem, 0, keep, -1) instead of clearing from position 0.
    // 2) models with a recurrent state (Qwen 3.5, LFM2.5) refuse a partial removal; for them the state saved right after the
    //    system prompt is restored, so the system prompt is still not read again.
    // 3) anything unexpected: clear everything and read the whole prompt (always correct, just slower).
    llama_memory_t mem = llama_get_memory(h->ctx);
    int sysLen = 0;
    std::vector<llama_token> sysToks;
    if (isChatMl && n > 0 && roles[0] == "system") {
        std::string sp = "<|im_start|>system\n" + contents[0] + "<|im_end|>\n";
        sysToks.resize(sp.size() + 16);
        int32_t sn = llama_tokenize(vocab, sp.c_str(), (int32_t) sp.size(), sysToks.data(), (int32_t) sysToks.size(), true, true);
        if (sn < 0) {
            sysToks.resize((size_t) (-sn));
            sn = llama_tokenize(vocab, sp.c_str(), (int32_t) sp.size(), sysToks.data(), (int32_t) sysToks.size(), true, true);
        }
        if (sn >= 16 && sn < nTok) {
            sysToks.resize((size_t) sn);
            if (std::equal(sysToks.begin(), sysToks.end(), toks.begin())) sysLen = sn;
        }
        if (sysLen == 0) sysToks.clear();
    }

    int keep = 0;
    {
        size_t lcp = 0;
        const size_t maxLcp = std::min(h->cached.size(), (size_t) (nTok - 1));   // always leave one token to decode (it yields the logits)
        while (lcp < maxLcp && h->cached[lcp] == toks[lcp]) lcp++;
        if (lcp > 0 && llama_memory_seq_rm(mem, 0, (llama_pos) lcp, -1)) {
            keep = (int) lcp;
            h->cached.resize(lcp);
        } else {
            llama_memory_clear(mem, true);
            h->cached.clear();
            if (sysLen > 0 && h->sys_tokens == sysToks && !h->sys_state.empty()) {
                size_t r = llama_state_seq_set_data(h->ctx, h->sys_state.data(), h->sys_state.size(), 0);
                if (r > 0) {
                    keep = sysLen;
                    h->cached = sysToks;
                } else {
                    llama_memory_clear(mem, true);
                }
            }
        }
    }
    __android_log_print(ANDROID_LOG_INFO, TAG, "prompt=%d tokens, reused=%d from cache, system=%d", (int) nTok, keep, sysLen);

    auto decode_range = [&](int from, int to) -> int {   // 0 = ok, 1 = cancelled, 2 = failed
        const int chunk = 512;   // = n_batch, so the prompt is not read in tiny pieces
        for (int i = from; i < to; i += chunk) {
            if (h->cancel.load()) return 1;
            int c = std::min(chunk, to - i);
            llama_batch b = llama_batch_get_one(toks.data() + i, c);
            if (llama_decode(h->ctx, b) != 0) return 2;
            h->cached.insert(h->cached.end(), toks.begin() + i, toks.begin() + i + c);
        }
        return 0;
    };
    int rc = 0;
    if (sysLen > 0 && keep < sysLen) {
        // read the system prompt first and snapshot the state (once per distinct system prompt)
        rc = decode_range(keep, sysLen);
        if (rc == 0) {
            size_t sz = llama_state_seq_get_size(h->ctx, 0);
            if (sz > 0 && sz <= (size_t) 48 * 1024 * 1024) {
                h->sys_state.assign(sz, 0);
                size_t w = llama_state_seq_get_data(h->ctx, h->sys_state.data(), sz, 0);
                if (w == sz) h->sys_tokens = sysToks; else { h->sys_state.clear(); h->sys_tokens.clear(); }
            }
            keep = sysLen;
        }
    }
    if (rc == 0) rc = decode_range(keep, nTok);
    if (rc != 0) {
        llama_memory_clear(mem, true);
        h->cached.clear();
        if (rc == 2) {
            throw_java(env, "The local model failed while reading the prompt.");
            return nullptr;
        }
    }

    llama_sampler *smpl = llama_sampler_chain_init(llama_sampler_chain_default_params());
    if (temp <= 0.01f) {
        llama_sampler_chain_add(smpl, llama_sampler_init_greedy());
    } else {
        llama_sampler_chain_add(smpl, llama_sampler_init_top_k(40));
        llama_sampler_chain_add(smpl, llama_sampler_init_top_p(0.9f, 1));
        llama_sampler_chain_add(smpl, llama_sampler_init_temp(temp));
        llama_sampler_chain_add(smpl, llama_sampler_init_dist(0xC0FFEE));
    }

    std::string out;
    char piece[256];
    int depth = 0;
    bool started = false, finished = false;
    for (int i = 0; i < limit && !h->cancel.load(); i++) {
        llama_token t = llama_sampler_sample(smpl, h->ctx, -1);
        if (llama_vocab_is_eog(vocab, t)) break;
        int32_t pn = llama_token_to_piece(vocab, t, piece, (int32_t) sizeof(piece), 0, true);
        if (pn > 0) out.append(piece, (size_t) pn);
        if (jsonStop && pn > 0) {
            // stop sequences "}" and "\n": end as soon as the top-level JSON object closes (or a line ends after it started)
            for (int k = 0; k < pn; k++) {
                char c = piece[k];
                if (c == '{') { depth++; started = true; }
                else if (c == '}' && started) { depth--; if (depth <= 0) finished = true; }
                else if (c == '\n' && started && depth <= 0) finished = true;
            }
            if (finished) break;
        }
        llama_batch b = llama_batch_get_one(&t, 1);
        if (llama_decode(h->ctx, b) != 0) { h->cached.clear(); llama_memory_clear(mem, true); break; }
        h->cached.push_back(t);   // the generated token is now part of the cache too
    }
    llama_sampler_free(smpl);
    if (h->cancel.load()) { h->cached.clear(); llama_memory_clear(mem, true); }   // a cut-off answer leaves a state that doesn't match the text

    jbyteArray arr = env->NewByteArray((jsize) out.size());
    if (arr != nullptr && !out.empty()) env->SetByteArrayRegion(arr, 0, (jsize) out.size(), (const jbyte *) out.data());
    return arr;
}

}  // extern "C"
