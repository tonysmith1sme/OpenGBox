import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\main\cpp\plt_hook.cpp'
s = io.open(P, encoding='utf-8').read()

anchor = '''    if (symtab == nullptr || strtab == nullptr || jmprel == nullptr || pltrelsz == 0) {
        return 0;
    }'''
diag = '''    // ---- 诊断：把前几个 so 的关键 dynamic 标签打出来 ----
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
            buf[n] = '\\0';
            LOGI("diag so=%s addr=%p jmprel=%d %s",
                 info->dlpi_name != nullptr ? info->dlpi_name : "(null)",
                 reinterpret_cast<void *>(info->dlpi_addr), foundJmprel, buf);
        }
    }

''' + anchor
assert anchor in s
s = s.replace(anchor, diag, 1)

# 补 snprintf 头
s = s.replace('#include <cstdint>', '#include <cstdint>\n#include <cstdio>', 1)

io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('plt_hook: 诊断已加入')
