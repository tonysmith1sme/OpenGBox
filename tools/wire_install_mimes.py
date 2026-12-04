import io

# ---------- 1) OpenGBoxApp：文件选择器支持容器格式 ----------
P = r'E:\OpenGBox\OpenGBox-app\app\src\main\java\com\tony\opengbox\ui\OpenGBoxApp.kt'
s = io.open(P, encoding='utf-8').read()

old = 'private const val APK_MIME = "application/vnd.android.package-archive"'
new = '''private const val APK_MIME = "application/vnd.android.package-archive"

/**
 * 文件选择器要能选到容器格式。
 *
 * `.apks` / `.xapk` / `.apkm` / `.apkx` 在系统眼里都是普通 ZIP，MIME 是
 * `application/zip` 或 `application/octet-stream`；只给 APK 的 MIME 会选不中它们。
 * 放开 octet-stream 的代价是选择器里能选任意文件，但校验在
 * BundleExtractor / ApkInspector 里做，选错会得到明确报错。
 */
private val INSTALL_MIMES = arrayOf(
    APK_MIME,
    "application/zip",
    "application/x-zip-compressed",
    "application/octet-stream",
)'''
assert old in s, 'APK_MIME 常量未找到'
s = s.replace(old, new, 1)

n = s.count('pickApk.launch(arrayOf(APK_MIME))')
s = s.replace('pickApk.launch(arrayOf(APK_MIME))', 'pickApk.launch(INSTALL_MIMES)')
io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('OpenGBoxApp: MIME 已扩展（替换 %d 处调用）' % n)

# ---------- 2) manifest：VIEW intent 接收 ZIP ----------
P2 = r'E:\OpenGBox\OpenGBox-app\app\src\main\AndroidManifest.xml'
s2 = io.open(P2, encoding='utf-8').read()
old2 = '<data android:mimeType="application/vnd.android.package-archive" />'
new2 = '''<data android:mimeType="application/vnd.android.package-archive" />
                <!-- APKS / XAPK / APKM / APKX 在系统里都是 ZIP -->
                <data android:mimeType="application/zip" />
                <data android:mimeType="application/octet-stream" />'''
assert old2 in s2, 'manifest mimeType 未找到'
s2 = s2.replace(old2, new2, 1)
io.open(P2, 'w', encoding='utf-8', newline='\n').write(s2)
print('AndroidManifest: VIEW 已接受 ZIP')
