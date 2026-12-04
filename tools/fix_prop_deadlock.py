import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\main\cpp\prop_redirect.cpp'
s = io.open(P, encoding='utf-8').read()

# 1) nameOfSlot 加锁保护（原来无锁读 map，与 slotFor 的写并发）
old_name = '''std::string nameOfSlot(const void *pi) {
    auto it = g_slotNames.find(pi);
    return it == g_slotNames.end() ? std::string() : it->second;
}'''
new_name = '''std::string nameOfSlot(const void *pi) {
    std::lock_guard<std::mutex> lock(g_prop_mutex);
    auto it = g_slotNames.find(pi);
    return it == g_slotNames.end() ? std::string() : it->second;
}'''
assert old_name in s
s = s.replace(old_name, new_name, 1)

# 2) proxy_prop_find：绝不在持锁时调用原函数
old_find = '''extern "C" const void *proxy_prop_find(const char *name) {
    if (name == nullptr) return orig_prop_find != nullptr ? orig_prop_find(name) : nullptr;

    {
        std::lock_guard<std::mutex> lock(g_prop_mutex);
        bool needSpoof = g_override.count(name) > 0 || g_blocked.count(name) > 0;
        if (needSpoof) {
            // 属性真实存在就用真的（后面的 read_callback 会改值）；
            // 不存在才给替身，否则应用会认为"这台设备没有这个属性"
            const void *real = orig_prop_find != nullptr ? orig_prop_find(name) : nullptr;
            if (real != nullptr) return real;
            const void *slot = slotFor(name);
            if (slot != nullptr) return slot;
            return nullptr;
        }
    }
    return orig_prop_find != nullptr ? orig_prop_find(name) : nullptr;
}'''
new_find = '''extern "C" const void *proxy_prop_find(const char *name) {
    if (orig_prop_find == nullptr) return nullptr;
    if (name == nullptr) return orig_prop_find(name);

    // 只在查表时持锁 —— **绝不能持锁调用原函数**。
    // libc 的 __system_property_find 内部会走到 __system_property_read_callback，
    // 而那个入口也被我们换掉了；同线程重入同一把 std::mutex 必然死锁
    //（实测现象：guest 进程停在 attach 中途，无崩溃、无日志、进程存活）。
    bool needSpoof;
    {
        std::lock_guard<std::mutex> lock(g_prop_mutex);
        needSpoof = g_override.count(name) > 0 || g_blocked.count(name) > 0;
    }

    const void *real = orig_prop_find(name);
    if (!needSpoof) return real;
    // 属性真实存在就用真的（read_callback 会改值）；不存在才给替身
    if (real != nullptr) return real;

    std::lock_guard<std::mutex> lock(g_prop_mutex);
    return slotFor(name);
}'''
assert old_find in s
s = s.replace(old_find, new_find, 1)

# 3) proxy_prop_read_cb：isSlot 只读指针，nameOfSlot 已加锁，effectiveValue 独立作用域
old_read = '''    // 替身 prop_info：直接把伪造值回调出去，不去问 libc（它不认识这个指针）
    if (isSlot(pi)) {
        std::string name = nameOfSlot(pi);
        std::string view;
        bool hit = effectiveValue(name.c_str(), nullptr, &view);
        cb(cookie, name.c_str(), hit ? view.c_str() : "", 0);
        return;
    }'''
new_read = '''    // 替身 prop_info：直接把伪造值回调出去，不去问 libc（它不认识这个指针）
    if (isSlot(pi)) {
        std::string name = nameOfSlot(pi);
        std::string view;
        bool hit = effectiveValue(name.c_str(), nullptr, &view);
        cb(cookie, name.c_str(), hit ? view.c_str() : "", 0);
        return;
    }'''
assert old_read in s

io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('prop_redirect: 死锁已修（锁范围收窄）')

# 4) guest 侧诊断：改用 NativeIo.readProp 直接走规则表，避开 art 的属性缓存
P2 = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\server\virtualservice\GuestActivityHost.kt'
s2 = io.open(P2, encoding='utf-8').read()
old2 = '''            runCatching {
                val sp = Class.forName("android.os.SystemProperties")
                val get = sp.getMethod("get", String::class.java)
                @Suppress("UNCHECKED_CAST")
                val miuiCode = get.invoke(null, "ro.miui.ui.version.code") as String
                @Suppress("UNCHECKED_CAST")
                val emui = get.invoke(null, "ro.build.version.emui") as String
                @Suppress("UNCHECKED_CAST")
                val selinux = get.invoke(null, "ro.build.selinux") as String
                steps += "属性伪装：miui.code='${miuiCode}' emui='${emui}' " +
                    "selinux='${selinux}'（空串=已屏蔽）"
            }.onFailure { steps += "属性伪装：读取失败（${it.javaClass.simpleName}）" }'''
new2 = '''            runCatching {
                val sp = Class.forName("android.os.SystemProperties")
                val get = sp.getMethod("get", String::class.java)
                @Suppress("UNCHECKED_CAST")
                val miuiCode = get.invoke(null, "ro.miui.ui.version.code") as String
                @Suppress("UNCHECKED_CAST")
                val emui = get.invoke(null, "ro.build.version.emui") as String
                @Suppress("UNCHECKED_CAST")
                val selinux = get.invoke(null, "ro.build.selinux") as String
                // 同时用 native 侧读一遍（不经过 art 的缓存），两者应一致
                val nativeMiui = com.tony.opengbox.core.engine.jni.NativeIo
                    .readProp("ro.miui.ui.version.code")
                steps += "属性伪装(Java)：miui.code='${miuiCode}' emui='${emui}' " +
                    "selinux='${selinux}'"
                steps += "属性伪装(native)：miui.code='${nativeMiui}'"
            }.onFailure { steps += "属性伪装：读取失败（${it.javaClass.simpleName}）" }'''
assert old2 in s2
s2 = s2.replace(old2, new2, 1)
io.open(P2, 'w', encoding='utf-8', newline='\n').write(s2)
print('诊断：加了 native 侧对照')
