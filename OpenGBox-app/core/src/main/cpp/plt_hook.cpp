// PLT/GOT 重定位 hook：x86_64 上的替代后端。
//
// 背景：vendored 的 ShadowHook 只带 arm / arm64 的 inline hook 后端，x86_64 上
// `shadowhook_init` 直接失败，规则表下发了但拦不到任何调用 —— 模拟器上等于盲跑。
//
// 这里换一个思路：**不改指令，只改数据**。
// 目标 so 调用 libc 函数时走 PLT，真实地址存在自己的 GOT 表项里。遍历所有已加载
// ELF 的 `.rela.plt`，把引用目标符号的 GOT 表项改写成我们的函数，就完成了拦截。
//
// 优点（相对 inline hook）：
//   - 不需要反汇编，x86_64 的变长指令解码是最大的坑，这里完全绕开
//   - 不改可执行段，崩溃风险低
//   - 对"通过 PLT 调用"的场景覆盖完整（绝大多数应用代码都是）
//
// 局限：
//   - 拦不到 `dlsym` 拿到地址后直接调用的情况
//   - 只影响调用发生时刻已加载的 so（新加载的 so 需要再扫一遍，这里提供 rescan）

#include <android/log.h>
#include <dlfcn.h>
#include <link.h>
#include <sys/mman.h>
#include <unistd.h>

#include <cstdint>
#include <cstdio>
#include <cstring>

#define LOG_TAG "OpenGBoxPlt"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)

namespace {

struct PatchRequest {
    const char *symbol;
    void *replacement;
    int patched = 0;      // 改写成功的 GOT 项数量
    int scanned = 0;      // 扫描过的依赖对象数量
    int alreadyHooked = 0;
};

#if defined(__LP64__)
constexpr uint32_t kJumpSlot = 7;   // R_X86_64_JUMP_SLOT
constexpr uint32_t kGlobDat = 6;    // R_X86_64_GLOB_DAT
#else
constexpr uint32_t kJumpSlot = 2;   // R_ARM_JUMP_SLOT
constexpr uint32_t kGlobDat = 21;   // R_ARM_GLOB_DAT
#endif

/** 把一页改成可写（GOT 常落在 RELRO 只读段里）。 */
bool makeWritable(void *addr) {
    const long pageSize = sysconf(_SC_PAGESIZE);
    if (pageSize <= 0) return false;
    auto start = reinterpret_cast<uintptr_t>(addr) & ~static_cast<uintptr_t>(pageSize - 1);
    auto end = (reinterpret_cast<uintptr_t>(addr) + sizeof(void *) + pageSize - 1) &
               ~static_cast<uintptr_t>(pageSize - 1);
    return mprotect(reinterpret_cast<void *>(start), end - start,
                    PROT_READ | PROT_WRITE) == 0;
}

/**
 * 改写一个 GOT 项。
 *
 * @return 1 改写成功，0 跳过
 */
int patchSlot(void **slot, void *replacement) {
    if (slot == nullptr) return 0;
    if (*slot == replacement) {
        return 0;  // 已经是我们的函数（重复安装）
    }
    if (!makeWritable(slot)) return 0;
    *slot = replacement;
    return 1;
}

int walkCallback(struct dl_phdr_info *info, size_t /*size*/, void *data) {
    auto *req = static_cast<PatchRequest *>(data);
    if (info->dlpi_name == nullptr) return 0;

    const ElfW(Phdr) *dynPhdr = nullptr;
    for (int i = 0; i < info->dlpi_phnum; i++) {
        if (info->dlpi_phdr[i].p_type == PT_DYNAMIC) {
            dynPhdr = &info->dlpi_phdr[i];
            break;
        }
    }
    if (dynPhdr == nullptr) return 0;

    auto *dyn = reinterpret_cast<ElfW(Dyn) *>(info->dlpi_addr + dynPhdr->p_vaddr);

    const ElfW(Sym) *symtab = nullptr;
    const char *strtab = nullptr;
    const ElfW(Rela) *jmprel = nullptr;
    size_t pltrelsz = 0;
    size_t syment = sizeof(ElfW(Sym));

    for (auto *d = dyn; d->d_tag != DT_NULL; ++d) {
        switch (d->d_tag) {
            // 注意：Android 上 DT_SYMTAB / DT_STRTAB / DT_JMPREL 的 d_ptr 是
            // **相对地址**（实测 linker64 的 SYMTAB=760、app_process64 的 JMPREL=3672），
            // 必须加上本对象的 load bias 才是真实地址。
            // 早先只给 symtab 加了 bias、漏了 jmprel，遍历 .rela.plt 时读到低地址直接段错误。
            case DT_SYMTAB:
                symtab = reinterpret_cast<const ElfW(Sym) *>(info->dlpi_addr + d->d_un.d_ptr);
                break;
            case DT_STRTAB:
                strtab = reinterpret_cast<const char *>(info->dlpi_addr + d->d_un.d_ptr);
                break;
            case DT_JMPREL:
                jmprel = reinterpret_cast<const ElfW(Rela) *>(info->dlpi_addr + d->d_un.d_ptr);
                break;
            case DT_PLTRELSZ:
                pltrelsz = d->d_un.d_val;
                break;
            case DT_SYMENT:
                syment = d->d_un.d_val;
                break;
            default:
                break;
        }
    }

    // ---- 诊断：把前几个 so 的关键 dynamic 标签打出来 ----
    // 目的是确认 DT_JMPREL 到底在不在（Android 用 packed relocation 时可能没有）
    {
        static int diagCount = 0;
        if (diagCount < 4) {
            diagCount++;
            char buf[256];
            int n = 0;
            int foundJmprel = 0;
            for (auto *d = dyn; d->d_tag != DT_NULL; ++d) {
                const char *label = nullptr;
                switch (d->d_tag) {
                    case DT_SYMTAB: label = "SYMTAB"; break;
                    case DT_STRTAB: label = "STRTAB"; break;
                    case DT_JMPREL: label = "JMPREL"; foundJmprel = 1; break;
                    case DT_PLTRELSZ: label = "PLTRELSZ"; break;
                    case DT_RELA: label = "RELA"; break;
                    case DT_RELASZ: label = "RELASZ"; break;
                    case DT_REL: label = "REL"; break;
                    case DT_RELSZ: label = "RELSZ"; break;
                    default: break;
                }
                if (label != nullptr && n < static_cast<int>(sizeof(buf)) - 32) {
                    n += snprintf(buf + n, sizeof(buf) - n, "%s(%ld) ", label, (long) d->d_un.d_ptr);
                }
            }
            buf[n] = '\0';
            LOGI("diag so=%s addr=%p jmprel=%d %s",
                 info->dlpi_name != nullptr ? info->dlpi_name : "(null)",
                 reinterpret_cast<void *>(info->dlpi_addr), foundJmprel, buf);
        }
    }

    if (symtab == nullptr || strtab == nullptr || jmprel == nullptr || pltrelsz == 0) {
        return 0;
    }

    // DT_SYMTAB / DT_STRTAB / DT_JMPREL 的 d_ptr 在 Android 上已经由 linker
    // 重定位成**绝对地址**，直接用即可。
    // （早先这里多此一举地判断"是否落在本对象映射内、否则加 load bias"，
    //   结果把绝对地址又加了一次 bias，指到垃圾内存 —— dl_iterate_phdr 回调里直接崩。）
    if (symtab == nullptr || strtab == nullptr || jmprel == nullptr) {
        return 0;
    }

    req->scanned++;
    const size_t count = pltrelsz / sizeof(ElfW(Rela));
    // pltrelsz 来自 .dynamic，正常是几十到几千项；离谱的值说明解析错了，直接跳过
    if (count == 0 || count > 200000) return 0;

    for (size_t i = 0; i < count; i++) {
        const ElfW(Rela) &rela = jmprel[i];
        uint32_t type = static_cast<uint32_t>(rela.r_info & 0xffffffffu);
        if (type != kJumpSlot && type != kGlobDat) continue;

        size_t symIndex = static_cast<size_t>(rela.r_info >> 32);
        if (symIndex > 200000) continue;

        const ElfW(Sym) &sym = *reinterpret_cast<const ElfW(Sym) *>(
                reinterpret_cast<uintptr_t>(symtab) + symIndex * syment);

        if (sym.st_name == 0) continue;
        const char *name = strtab + sym.st_name;
        if (std::strcmp(name, req->symbol) != 0) continue;

        auto *slot = reinterpret_cast<void **>(info->dlpi_addr + rela.r_offset);
        if (*slot == req->replacement) {
            req->alreadyHooked++;
            continue;
        }
        if (patchSlot(slot, req->replacement) > 0) {
            req->patched++;
        }
    }
    return 0;
}

}  // namespace

/**
 * 把「所有已加载 so 中对 symbol 的 PLT 引用」改写成 replacement。
 *
 * @param symbol       libc 导出名，如 "__system_property_get"
 * @param replacement 我们的 proxy 函数
 * @param original_out 回填 libc 里的原始地址（从 dlsym 取，不是从 GOT 取 ——
 *                     GOT 项可能还没被 lazy resolve，值仍指向 PLT 桩）
 * @return 改写的 GOT 项数量（0 表示没找到引用或改写失败）
 */
extern "C" int obx_plt_hook(const char *symbol, void *replacement, void **original_out) {
    if (symbol == nullptr || replacement == nullptr) return 0;

    void *orig = dlsym(RTLD_DEFAULT, symbol);
    if (orig == nullptr) {
        LOGW("dlsym(%s) 失败：%s", symbol, dlerror());
        return 0;
    }
    if (original_out != nullptr) *original_out = orig;

    PatchRequest req{symbol, replacement};
    dl_iterate_phdr(walkCallback, &req);

    if (req.patched > 0) {
        LOGI("PLT hook %s：改写 %d 处（扫描 %d 个 so，已挂 %d 处）",
             symbol, req.patched, req.scanned, req.alreadyHooked);
    } else {
        LOGW("PLT hook %s：未命中（扫描 %d 个 so，已挂 %d 处）",
             symbol, req.scanned, req.alreadyHooked);
    }
    return req.patched;
}

/** 新 so 加载后再扫一遍（供 dlopen 之后调用）。 */
extern "C" int obx_plt_rescan(const char *symbol, void *replacement, void **original_out) {
    return obx_plt_hook(symbol, replacement, original_out);
}
