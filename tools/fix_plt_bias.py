import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\main\cpp\plt_hook.cpp'
s = io.open(P, encoding='utf-8').read()

# 1) 三个 DT 指针统一加 load bias
old_case = '''            case DT_SYMTAB:
                symtab = reinterpret_cast<const ElfW(Sym) *>(d->d_un.d_ptr);
                break;
            case DT_STRTAB:
                strtab = reinterpret_cast<const char *>(d->d_un.d_ptr);
                break;
            case DT_JMPREL:
                jmprel = reinterpret_cast<const ElfW(Rela) *>(d->d_un.d_ptr);
                break;'''
new_case = '''            // 注意：Android 上 DT_SYMTAB / DT_STRTAB / DT_JMPREL 的 d_ptr 是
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
                break;'''
assert old_case in s
s = s.replace(old_case, new_case, 1)

# 2) 把 < 4096 的检查换成"原始 d_ptr 是否非零"的更合理判断（这里指针已加 bias，只需非空）
old_check = '''    if (reinterpret_cast<uintptr_t>(symtab) < 4096 ||
        reinterpret_cast<uintptr_t>(strtab) < 4096 ||
        reinterpret_cast<uintptr_t>(jmprel) < 4096) {
        return 0;
    }'''
new_check = '''    if (symtab == nullptr || strtab == nullptr || jmprel == nullptr) {
        return 0;
    }'''
assert old_check in s
s = s.replace(old_check, new_check, 1)

io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('plt_hook: 三个 DT 指针统一加 load bias')
