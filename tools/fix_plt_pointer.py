import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\main\cpp\plt_hook.cpp'
s = io.open(P, encoding='utf-8').read()

# 1) 去掉错误的 bias 修正块，改为范围校验
old = '''    if (symtab == nullptr || strtab == nullptr || jmprel == nullptr || pltrelsz == 0) {
        return 0;
    }

    // Android 的 linker 一般已把 DT_* 的 d_ptr 修正成绝对地址；个别情况给的是
    // 相对地址，此时加上 load bias 才对得上。用"地址是否落在本对象映射内"来判断。
    auto insideObject = [info](uintptr_t p) {
        for (int i = 0; i < info->dlpi_phnum; i++) {
            const auto &ph = info->dlpi_phdr[i];
            if (ph.p_type != PT_LOAD) continue;
            uintptr_t start = info->dlpi_addr + ph.p_vaddr;
            if (p >= start && p < start + ph.p_memsz) return true;
        }
        return false;
    };

    if (!insideObject(reinterpret_cast<uintptr_t>(symtab))) {
        symtab = reinterpret_cast<const ElfW(Sym) *>(
                reinterpret_cast<uintptr_t>(symtab) + info->dlpi_addr);
    }

    req->scanned++;
    const size_t count = pltrelsz / sizeof(ElfW(Rela));
    for (size_t i = 0; i < count; i++) {
        const ElfW(Rela) &rela = jmprel[i];
        uint32_t type = static_cast<uint32_t>(rela.r_info & 0xffffffffu);
        if (type != kJumpSlot && type != kGlobDat) continue;

        size_t symIndex = static_cast<size_t>(rela.r_info >> 32);
        const ElfW(Sym) &sym = *reinterpret_cast<const ElfW(Sym) *>(
                reinterpret_cast<uintptr_t>(symtab) + symIndex * syment);

        const char *name = strtab + sym.st_name;
        if (name == nullptr || std::strcmp(name, req->symbol) != 0) continue;'''

new = '''    if (symtab == nullptr || strtab == nullptr || jmprel == nullptr || pltrelsz == 0) {
        return 0;
    }

    // DT_SYMTAB / DT_STRTAB / DT_JMPREL 的 d_ptr 在 Android 上已经由 linker
    // 重定位成**绝对地址**，直接用即可。
    // （早先这里多此一举地判断"是否落在本对象映射内、否则加 load bias"，
    //   结果把绝对地址又加了一次 bias，指到垃圾内存 —— dl_iterate_phdr 回调里直接崩。）
    if (reinterpret_cast<uintptr_t>(symtab) < 4096 ||
        reinterpret_cast<uintptr_t>(strtab) < 4096 ||
        reinterpret_cast<uintptr_t>(jmprel) < 4096) {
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
        if (std::strcmp(name, req->symbol) != 0) continue;'''
assert old in s
s = s.replace(old, new, 1)

io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('plt_hook: 移除错误的 bias 修正 + 加范围校验')
