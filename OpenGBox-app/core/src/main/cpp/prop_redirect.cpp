// 属性伪装（照搬 GBox 的 addNativeProp / addBlockPropKey / addAllowedPropKey）
//
// Hook libc 的 __system_property_get：
//   - 命中 override 表 → 返回伪造值；
//   - 命中 block 表   → 返回空串；
//   - 其余透传真实值。

#include <jni.h>

#include <map>
#include <mutex>
#include <set>
#include <string>
#include <cstring>

#if OBX_HAS_HOOK
#include "shadowhook.h"
#endif

#define LOG_TAG "OpenGBoxProp"
#include <android/log.h>
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

namespace {
std::mutex g_prop_mutex;
std::map<std::string, std::string> g_override;
std::set<std::string> g_blocked;

int (*orig_prop_get)(const char *name, char *value) = nullptr;
}

extern "C" int proxy_prop_get(const char *name, char *value) {
    if (name == nullptr || value == nullptr) return 0;

    {
        std::lock_guard<std::mutex> lock(g_prop_mutex);
        auto it = g_override.find(name);
        if (it != g_override.end()) {
            size_t n = it->second.size();
            if (n > 91) n = 91;
            memcpy(value, it->second.c_str(), n);
            value[n] = '\0';
            return static_cast<int>(n);
        }
        if (g_blocked.count(name) > 0) {
            value[0] = '\0';
            return 0;
        }
    }

    return orig_prop_get != nullptr ? orig_prop_get(name, value) : 0;
}

/** 由 io_redirect.cpp 的 JNI_OnLoad 调用（一个 .so 只能有一个 JNI_OnLoad）。 */
extern "C" void obx_prop_init(void) {
#if OBX_HAS_HOOK
    shadowhook_hook_sym_name("libc.so", "__system_property_get",
                             (void *) proxy_prop_get, (void **) &orig_prop_get);
#endif
    LOGI("property hook installed");
}

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_tony_opengbox_core_engine_jni_NativeIo_nativeAddNativeProp(
        JNIEnv *env, jobject thiz, jstring key, jstring value) {
    (void) thiz;
    if (key == nullptr || value == nullptr) return JNI_FALSE;

    const char *k = env->GetStringUTFChars(key, nullptr);
    const char *v = env->GetStringUTFChars(value, nullptr);
    std::string ks = k == nullptr ? "" : k;
    std::string vs = v == nullptr ? "" : v;
    if (k != nullptr) env->ReleaseStringUTFChars(key, k);
    if (v != nullptr) env->ReleaseStringUTFChars(value, v);
    if (ks.empty()) return JNI_FALSE;

    std::lock_guard<std::mutex> lock(g_prop_mutex);
    g_override[ks] = vs;
    return JNI_TRUE;
}

JNIEXPORT jboolean JNICALL
Java_com_tony_opengbox_core_engine_jni_NativeIo_nativeAddBlockPropKey(
        JNIEnv *env, jobject thiz, jstring key) {
    (void) thiz;
    if (key == nullptr) return JNI_FALSE;

    const char *k = env->GetStringUTFChars(key, nullptr);
    std::string ks = k == nullptr ? "" : k;
    if (k != nullptr) env->ReleaseStringUTFChars(key, k);
    if (ks.empty()) return JNI_FALSE;

    std::lock_guard<std::mutex> lock(g_prop_mutex);
    g_blocked.insert(ks);
    return JNI_TRUE;
}

} // extern "C"
