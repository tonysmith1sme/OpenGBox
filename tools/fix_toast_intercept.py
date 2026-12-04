import io

p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\systemservice\NotificationBridge.kt'
s = io.open(p, encoding='utf-8').read()

old = '''            // Toast：容器内不显示，但必须"成功应答"，避免系统在 addWindow 处抛异常杀宿主 UI 线程
            "enqueueToast", "cancelToast" -> {
                runCatching {
                    reply?.writeNoException()
                }
                false
            }'''
new = '''            // Toast：容器内不显示，但必须"成功应答"。
            //
            // 这里必须返回 true（= 已处理，不转发）。返回 false 会继续把 parcel 转给真实服务，
            // NotificationManagerService.checkCallerIsSameApp 会以
            // "Package com.android.vending not in UID 10051" 抛 SecurityException；
            // 异常沿 guest 的 onCreate 冒出去，把它后面的 finish() 一起跳过 ——
            // 路由型 Activity（microG Play Store 的 MainActivity 就是）永远留在栈上，
            // 盖住后面真正要显示的容器页。
            "enqueueToast", "cancelToast" -> {
                runCatching { reply?.writeNoException() }
                toastIntercepts++
                if (toastIntercepts <= 20) log("Toast 已拦截：$method（容器内不弹，避免包名/UID 校验）")
                true
            }'''
assert old in s, 'Toast 分支未找到'
s = s.replace(old, new, 1)

# 计数字段
old_field = '''    /** 角标：把 guest 通知里的 number 透传 + 厂商启动器广播（best-effort）。 */'''
new_field = '''    /** Toast 拦截计数（日志限流用）。 */
    private var toastIntercepts = 0

    /** 角标：把 guest 通知里的 number 透传 + 厂商启动器广播（best-effort）。 */'''
assert old_field in s
s = s.replace(old_field, new_field, 1)

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('toast intercept fixed')
