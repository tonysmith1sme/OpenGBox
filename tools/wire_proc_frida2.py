import io

# ---------- NativeIo 门面 ----------
P = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\jni\NativeIo.kt'
s = io.open(P, encoding='utf-8').read()
anchor = '    private external fun nativeHideNameCount(): Int'
add = anchor + '''

    /**
     * 伪造 `/proc/self/cmdline`。
     *
     * 容器里这个文件的真实内容是宿主进程名（`com.tony.opengbox:g1`），
     * 一眼就能看出运行在容器里。伪装成 guest 自己的包名。
     */
    fun setFakeCmdline(value: String): Boolean {
        if (ensureLoaded() != Status.LOADED) return false
        return runCatching { nativeSetFakeCmdline(value) }.getOrDefault(false)
    }

    /**
     * 隐藏 frida 注入痕迹（maps 里的 frida / gum-js-loop / gadget / linjector 行）。
     *
     * 对应 GBox 的 `Native.setFidaHookEnabled`。
     */
    fun setFridaHide(enabled: Boolean) {
        if (ensureLoaded() != Status.LOADED) return
        runCatching { nativeSetFridaHide(enabled) }
    }

    fun isFridaHide(): Boolean {
        if (ensureLoaded() != Status.LOADED) return false
        return runCatching { nativeIsFridaHide() }.getOrDefault(false)
    }

    private external fun nativeSetFakeCmdline(value: String): Boolean

    private external fun nativeSetFridaHide(enabled: Boolean)

    private external fun nativeIsFridaHide(): Boolean'''
assert anchor in s
s = s.replace(anchor, add, 1)
io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('NativeIo: cmdline/frida 门面已加入')

# ---------- 反检测下发：cmdline + frida ----------
P2 = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\utils\antidetect\AntiDetection.kt'
s2 = io.open(P2, encoding='utf-8').read()
old = '''        // 容器/宿主特征属性始终屏蔽（等价 GBox 的 addBlockPropKey）
        ok = NativeIo.addBlockedPropKey("ro.build.selinux") && ok
        return ok'''
new = '''        // 容器/宿主特征属性始终屏蔽（等价 GBox 的 addBlockPropKey）
        ok = NativeIo.addBlockedPropKey("ro.build.selinux") && ok

        // /proc/self/cmdline：真实值是宿主进程名，会直接暴露容器
        NativeIo.setFakeCmdline(packageName)

        // frida 痕迹隐藏（GBox 的 setFidaHookEnabled）：bank 档位与 forceEnabled 时开
        if (config.forceEnabled) {
            NativeIo.setFridaHide(true)
            log("反检测：frida 痕迹隐藏已开启")
        }
        return ok'''
assert old in s2
s2 = s2.replace(old, new, 1)
io.open(P2, 'w', encoding='utf-8', newline='\n').write(s2)
print('AntiDetection: cmdline/frida 下发已接入')
