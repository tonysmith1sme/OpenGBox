import io

# ---------- 1) NativeIo：补 external 声明与公开 API ----------
p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\jni\NativeIo.kt'
s = io.open(p, encoding='utf-8').read()

old = '''    private external fun nativeSetEnabled(enabled: Boolean): Boolean'''
new = '''    private external fun nativeSetEnabled(enabled: Boolean): Boolean

    /** 设置本进程对外暴露的 uid（-1 恢复真实值）。 */
    private external fun nativeSetFakeUid(uid: Int): Boolean'''

assert old in s, 'nativeSetEnabled 声明未找到'
s = s.replace(old, new, 1)

# 加两个公开方法：放在 setEnabled 之后
anchor = '''    fun setEnabled(enabled: Boolean): Boolean {'''
api = '''    /**
     * 设置本进程对外暴露的 uid。
     *
     * 用途：容器里多个 guest 共用宿主 uid，应用用 `getuid()` 一比对就能看出
     * "多个实例跑在同一个 uid 下"。给它一个稳定的伪值即可。
     *
     * @return true 表示 native 侧已接受；native 不可用时返回 false（不影响其他功能）
     */
    fun setFakeUid(uid: Int): Boolean {
        if (ensureLoaded() != Status.LOADED) return false
        return runCatching { nativeSetFakeUid(uid) }.getOrDefault(false)
    }

    /** 真实 uid（内核盖章值），用于诊断对比。 */
    fun realUid(): Int? {
        if (ensureLoaded() != Status.LOADED) return null
        return runCatching { nativeGetUid() }.getOrNull()
    }

''' + anchor
assert anchor in s
s = s.replace(anchor, api, 1)

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('NativeIo: setFakeUid / realUid 已加入')

# ---------- 2) GuestStorage：预创建 obb / media ----------
p2 = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\storage\GuestStorage.kt'
s2 = io.open(p2, encoding='utf-8').read()
old2 = '''        listOf(base, files, cache, databases, external).forEach { it.mkdirs() }'''
new2 = '''        // obb / media 也要预建：外部存储重定向规则会把
        // Android/{data,obb,media}/<pkg> 映射到 external/{obb,media}，
        // 目标父目录不存在时 guest 的 mkdir 会失败。
        listOf(
            base, files, cache, databases, external,
            File(external, "obb"), File(external, "media"),
        ).forEach { it.mkdirs() }'''
assert old2 in s2, 'GuestStorage.ensure 未找到'
s2 = s2.replace(old2, new2, 1)
io.open(p2, 'w', encoding='utf-8', newline='\n').write(s2)
print('GuestStorage: obb/media 预创建已加入')
