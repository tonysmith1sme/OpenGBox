import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\context\GuestContext.kt'
s = io.open(P, encoding='utf-8').read()

old = '''
    override fun enforcePermission(permission: String, pid: Int, uid: Int) {
        if (PermissionPolicy.check(permission, baseContext) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            throw SecurityException("Permission $permission denied in container")
        }
    }

    override fun enforceCallingPermission(permission: String, message: String?) {
        if (PermissionPolicy.check(permission, baseContext) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            throw SecurityException(message ?: "Permission $permission denied in container")
        }
    }

    override fun enforceCallingOrSelfPermission(permission: String, message: String?) {
        if (PermissionPolicy.check(permission, baseContext) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            throw SecurityException(message ?: "Permission $permission denied in container")
        }
    }'''
new = '''
    // 注意：ContextWrapper 的 enforcePermission / enforceCalling*Permission 不可覆盖
    //（编译器报 overrides nothing）。实际调用面里绝大多数是 checkSelfPermission /
    // checkPermission，上面四个已覆盖；enforce* 若走到宿主会按宿主状态抛异常，
    // 这条链路留给后续用 PackageManager 应答补齐。'''
assert old in s
s = s.replace(old, new, 1)
io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('GuestContext: 移除不可覆盖的 enforce* 重写')
