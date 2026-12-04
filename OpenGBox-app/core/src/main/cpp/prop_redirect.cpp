// 属性伪装（照搬 GBox 的 addNativeProp / addBlockPropKey / addAllowedPropKey）
//
// 需要拦三个入口，语义各不相同：
//
//   1. __system_property_get(name, value)      —— 旧 API，直接给字符串
//   2. __system_property_find(name)            —— 返回 prop_info*，**属性不存在时返回 NULL**
//   3. __system_property_read_callback(pi, cb) —— 新 API，值通过回调给出
//
// 为什么三个都要：
//   - 现代 Android 的 `SystemProperties.get()` 走的是 2+3，不走 1。
//     只 hook 1 的话，Java 层读属性完全绕过（实测就是这样）。
//   - 我们 override 的厂商属性（ro.miui.ui.version.code 之类）在大多数设备上
//     **本来就不存在**，`find` 返回 NULL，3 根本不会被调用。
//     所以必须让 find 对"要伪造的属性"返回一个非 NULL 的替身 prop_info。

#include <jni.h>

#include <map>
#include <mutex>
#include <set>
#include <string>
#include <cstring>
#include <cstdlib>

#include <sys/mman.h>
#include <unistd.h>

#if OBX_HAS_PLT_HOOK
extern "C" int obx_plt_hook(const char *symbol, void *replacement, void **original_out);
#endif

#if OBX_HAS_HOOK
#include "shadowhook.h"
#endif

#define LOG_TAG "OpenGBoxProp"
#include <android/log.h>
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

namespace {

std::recursive_mutex g_prop_mutex;
std::map<std::string, std::string> g_override;
std::set<std::string> g_blocked;

int (*orig_prop_get)(const char *name, char *value) = nullptr;
const void *(*orig_prop_find)(const char *name) = nullptr;
void (*orig_prop_read_cb)(const void *pi,
                          void (*cb)(void *, const char *, const char *, unsigned int),
                          void *cookie) = nullptr;

// ---- 替身 prop_info ----
// prop_info 是不透明结构，我们没法真的造一个。做法是 mmap 一页只读内存，
// 每个"需要伪造但设备上不存在"的属性占一个槽位，把槽位地址当成 prop_info 返回。
// 应用若拿它去调别的 prop API（如 __system_property_serial），读到的是该页里的 0，
// 不会崩溃。
constexpr size_t kSlotSize = 64;
constexpr size_t kSlotCount = 64;

char *g_slotPage = nullptr;
std::map<const void *, std::string> g_slotNames;   // 槽位 → 属性名

bool ensureSlotPage() {
    if (g_slotPage != nullptr) return true;
    const long pageSize = sysconf(_SC_PAGESIZE);
    if (pageSize <= 0) return false;
    void *p = mmap(nullptr, static_cast<size_t>(pageSize), PROT_READ,
                   MAP_PRIVATE | MAP_ANONYMOUS, -1, 0);
    if (p == MAP_FAILED) return false;
    g_slotPage = static_cast<char *>(p);
    return true;
}

/** 给一个属性分配（或复用）替身槽位。调用方需持有 g_prop_mutex。 */
const void *slotFor(const std::string &name) {
    for (const auto &kv : g_slotNames) {
        if (kv.second == name) return kv.first;
    }
    if (g_slotNames.size() >= kSlotCount) return nullptr;
    if (!ensureSlotPage()) return nullptr;
    const void *slot = g_slotPage + g_slotNames.size() * kSlotSize;
    g_slotNames[slot] = name;
    return slot;
}

bool isSlot(const void *pi) {
    if (g_slotPage == nullptr || pi == nullptr) return false;
    auto addr = reinterpret_cast<uintptr_t>(pi);
    auto base = reinterpret_cast<uintptr_t>(g_slotPage);
    return addr >= base && addr < base + kSlotCount * kSlotSize;
}

std::string nameOfSlot(const void *pi) {
    std::lock_guard<std::recursive_mutex> lock(g_prop_mutex);
    auto it = g_slotNames.find(pi);
    return it == g_slotNames.end() ? std::string() : it->second;
}

/** 按属性名取出"应当对外呈现的值"。@return true 表示命中 override 或 block */
bool effectiveValue(const char *name, const char *real, std::string *out) {
    if (name == nullptr) return false;
    std::lock_guard<std::recursive_mutex> lock(g_prop_mutex);
    auto it = g_override.find(name);
    if (it != g_override.end()) {
        *out = it->second;
        return true;
    }
    if (g_blocked.count(name) > 0) {
        out->clear();
        return true;
    }
    (void) real;
    return false;
}

}  // namespace

// ---------------------------------------------------------------- 1) get

extern "C" int proxy_prop_get(const char *name, char *value) {
    if (name == nullptr || value == nullptr) return 0;

    std::string fake;
    if (effectiveValue(name, nullptr, &fake)) {
        size_t n = fake.size();
        if (n > 91) n = 91;
        memcpy(value, fake.c_str(), n);
        value[n] = '\0';
        return static_cast<int>(n);
    }

    return orig_prop_get != nullptr ? orig_prop_get(name, value) : 0;
}

// ---------------------------------------------------------------- 2) find

extern "C" const void *proxy_prop_find(const char *name) {
    if (orig_prop_find == nullptr) return nullptr;
    if (name == nullptr) return orig_prop_find(name);

    // 只在查表时持锁 —— **绝不能持锁调用原函数**。
    // libc 的 __system_property_find 内部会走到 __system_property_read_callback，
    // 而那个入口也被我们换掉了；同线程重入同一把 std::mutex 必然死锁
    //（实测现象：guest 进程停在 attach 中途，无崩溃、无日志、进程存活）。
    bool needSpoof;
    {
        std::lock_guard<std::recursive_mutex> lock(g_prop_mutex);
        needSpoof = g_override.count(name) > 0 || g_blocked.count(name) > 0;
    }

    const void *real = orig_prop_find(name);
    if (!needSpoof) return real;
    // 属性真实存在就用真的（read_callback 会改值）；不存在才给替身
    if (real != nullptr) return real;

    std::lock_guard<std::recursive_mutex> lock(g_prop_mutex);
    return slotFor(name);
}

// ---------------------------------------------------------------- 3) read_callback

extern "C" void proxy_prop_read_cb(const void *pi,
                                   void (*cb)(void *, const char *, const char *, unsigned int),
                                   void *cookie) {
    if (cb == nullptr) return;

    // 替身 prop_info：直接把伪造值回调出去，不去问 libc（它不认识这个指针）
    if (isSlot(pi)) {
        std::string name = nameOfSlot(pi);
        std::string view;
        bool hit = effectiveValue(name.c_str(), nullptr, &view);
        cb(cookie, name.c_str(), hit ? view.c_str() : "", 0);
        return;
    }

    if (orig_prop_read_cb == nullptr) return;

    // 真实 prop_info：包装回调，按 name 换值
    struct Ctx {
        void (*userCb)(void *, const char *, const char *, unsigned int);
        void *userCookie;
    } ctx{cb, cookie};

    orig_prop_read_cb(
            pi,
            [](void *c, const char *name, const char *value, unsigned int serial) {
                auto *state = static_cast<Ctx *>(c);
                std::string fake;
                if (effectiveValue(name, value, &fake)) {
                    state->userCb(state->userCookie, name, fake.c_str(), serial);
                } else {
                    state->userCb(state->userCookie, name, value, serial);
                }
            },
            &ctx);
}

// ---------------------------------------------------------------- 初始化

/** 由 io_redirect.cpp 的 JNI_OnLoad 调用（一个 .so 只能有一个 JNI_OnLoad）。 */
extern "C" void obx_prop_init(void) {
#if OBX_HAS_HOOK
    shadowhook_hook_sym_name("libc.so", "__system_property_get",
                             (void *) proxy_prop_get, (void **) &orig_prop_get);
    shadowhook_hook_sym_name("libc.so", "__system_property_find",
                             (void *) proxy_prop_find, (void **) &orig_prop_find);
    shadowhook_hook_sym_name("libc.so", "__system_property_read_callback",
                             (void *) proxy_prop_read_cb, (void **) &orig_prop_read_cb);
    LOGI("property hook installed（inline：get + find + read_callback）");
#elif OBX_HAS_PLT_HOOK
    int n1 = obx_plt_hook("__system_property_get",
                          (void *) proxy_prop_get, (void **) &orig_prop_get);
    int n2 = obx_plt_hook("__system_property_find",
                          (void *) proxy_prop_find, (void **) &orig_prop_find);
    int n3 = obx_plt_hook("__system_property_read_callback",
                          (void *) proxy_prop_read_cb, (void **) &orig_prop_read_cb);
    LOGI("property hook installed（plt：get=%d find=%d read_cb=%d 处）", n1, n2, n3);
#else
    LOGI("property hook: 无可用后端");
#endif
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

    {
        std::lock_guard<std::recursive_mutex> lock(g_prop_mutex);
        g_override[ks] = vs;
        g_blocked.erase(ks);
    }
    // 日志必须在锁外：liblog 内部会读系统属性（boot 期读 persist.log.tag 等），
    // 读属性又会走进 proxy_prop_find —— 持锁打日志会当场自锁
    //（实测现象：guest 卡在 attach 中途，进程存活、无崩溃、无后续日志）。
    LOGI("override prop: %s = %s", ks.c_str(), vs.c_str());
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

    {
        std::lock_guard<std::recursive_mutex> lock(g_prop_mutex);
        g_blocked.insert(ks);
        g_override.erase(ks);
    }
    LOGI("block prop: %s", ks.c_str());
    return JNI_TRUE;
}

/**
 * 读一个属性的最终呈现值 —— 仅供自检用。
 *
 * 走的是我们自己的 proxy 逻辑，不经过 libc，所以能直接反映规则表的效果。
 */
JNIEXPORT jstring JNICALL
Java_com_tony_opengbox_core_engine_jni_NativeIo_nativeReadProp(
        JNIEnv *env, jobject thiz, jstring key) {
    (void) thiz;
    if (key == nullptr) return nullptr;
    const char *k = env->GetStringUTFChars(key, nullptr);
    std::string ks = k == nullptr ? "" : k;
    if (k != nullptr) env->ReleaseStringUTFChars(key, k);

    char buf[92];
    buf[0] = '\0';
    if (orig_prop_get != nullptr) orig_prop_get(ks.c_str(), buf);

    std::string out = buf;
    std::string fake;
    if (effectiveValue(ks.c_str(), buf, &fake)) out = fake;

    return env->NewStringUTF(out.c_str());
}

}  // extern "C"
