import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\client\GuestAppInstance.kt'
s = io.open(P, encoding='utf-8').read()

# 1) 在 IO 段之前算 fakeUid（纯逻辑，后面的 PM 与 native 都要用）
old = '''        // 4) native IO 规则 + 反检测
        val ioStatus = NativeIo.ensureLoaded()'''
new = '''        // 4) uid 伪造：数据面（ApplicationInfo.uid）先做，native 的 getuid hook 随后叠加
        val fakeUid = com.tony.opengbox.core.engine.jni.FakeUid.of(
            packageName = app.packageName,
            instanceId = app.instanceId,
            hostUid = android.os.Process.myUid(),
        )
        log("uid 数据面：$fakeUid（ApplicationInfo.uid 会返回它，宿主真实 uid=${android.os.Process.myUid()}）")

        // 5) native IO 规则 + 反检测
        val ioStatus = NativeIo.ensureLoaded()'''
assert old in s, 'IO 段标题未找到'
s = s.replace(old, new, 1)

# 2) IO 块内复用 fakeUid（去掉重复计算）
old2 = '''            // uid 伪造：同 uid 下跑多个实例是最容易被识别的特征
            val fakeUid = com.tony.opengbox.core.engine.jni.FakeUid.of(
                packageName = app.packageName,
                instanceId = app.instanceId,
                hostUid = android.os.Process.myUid(),
            )
            if (NativeIo.setFakeUid(fakeUid)) {'''
new2 = '''            // uid 伪造的 native 半边：让进程内 getuid()/geteuid() 也返回伪值
            if (NativeIo.setFakeUid(fakeUid)) {'''
assert old2 in s, 'IO 块内 fakeUid 计算未找到'
s = s.replace(old2, new2, 1)

# 3) GuestPackageManager 带 fakeUid
old3 = '''val packageManager = GuestPackageManager(host.packageManager, engine.gmsPackageState())'''
new3 = '''val packageManager = GuestPackageManager(host.packageManager, engine.gmsPackageState(), fakeUid)'''
assert old3 in s, 'GuestPackageManager 构造未找到'
s = s.replace(old3, new3, 1)

io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('GuestAppInstance: fakeUid 贯通到 PM 与 native')
