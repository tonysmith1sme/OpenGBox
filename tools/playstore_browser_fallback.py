import io

# ---------- 1) ApkMirrorResolver：补上第二跳（download.php?id=&key=） ----------
P = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\onboarding\ApkMirrorResolver.kt'
s = io.open(P, encoding='utf-8').read()

old = ''' * 4. 下载页  .../download/?key=<token>&forcebaseapk=true
 *      → 302 到 downloadr2.apkmirror.com 上的真正 APK
 * ```'''
new = ''' * 4. 中转页  .../<variant>-android-apk-download/download/?key=<token>
 *      → 返回"下载即将开始"的 HTML，里面还有一跳
 * 5. 下载页  /wp-content/themes/APKMirror/download.php?id=<id>&key=<token2>
 *      → 302 到 downloadr2.apkmirror.com 上的真正 APK
 * ```'''
assert old in s
s = s.replace(old, new, 1)

old2 = '''            val downloadKey = keyLink(variantHtml) ?: continue
            val downloadUrl = "$APKMIRROR$downloadKey"
            log("命中单 APK：$pageUrl")
            return@withContext Resolved(version = version, pageUrl = pageUrl, downloadUrl = downloadUrl)'''
new2 = '''            val intermediate = keyLink(variantHtml) ?: continue
            // 中转页里才有真正的 download.php 直链
            val intermediateHtml = runCatching {
                getText("$APKMIRROR$intermediate", referer = pageUrl)
            }.getOrNull() ?: continue
            val finalKey = finalKeyLink(intermediateHtml) ?: continue
            log("命中单 APK：$pageUrl")
            return@withContext Resolved(
                version = version,
                pageUrl = pageUrl,
                downloadUrl = "$APKMIRROR$finalKey",
            )'''
assert old2 in s
s = s.replace(old2, new2, 1)

old3 = '''    /** 变体页里 `.../download/?key=<token>` 的相对链接。 */
    private fun keyLink(html: String): String? =
        KEY_LINK.find(html)?.value'''
new3 = '''    /** 变体页里 `.../download/?key=<token>` 的相对链接。 */
    private fun keyLink(html: String): String? =
        KEY_LINK.find(html)?.value

    /** 中转页里真正指向文件的 `/wp-content/themes/APKMirror/download.php?id=..&key=..`。 */
    private fun finalKeyLink(html: String): String? =
        FINAL_KEY_LINK.find(html)?.value?.replace("&amp;", "&")'''
assert old3 in s
s = s.replace(old3, new3, 1)

old4 = '''        val VERSION_IN_PATH = Regex("""google-play-store-(\\d+(?:-\\d+)+)-release""")'''
new4 = '''        /** 中转页里的最终直链。 */
        val FINAL_KEY_LINK = Regex(
            """/wp-content/themes/APKMirror/download\\.php\\?id=\\d+&(?:amp;)?key=[a-f0-9]+(?:&(?:amp;)?forcebaseapk=true)?""",
        )

        val VERSION_IN_PATH = Regex("""google-play-store-(\\d+(?:-\\d+)+)-release""")'''
assert old4 in s
s = s.replace(old4, new4, 1)
io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('ApkMirrorResolver: 补上第二跳')

# ---------- 2) StoreInstaller：403 → 浏览器降级 ----------
P2 = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\onboarding\StoreInstaller.kt'
s2 = io.open(P2, encoding='utf-8').read()

old5 = '''        val resolved = resolver.resolvePlayStore { stage -> onProgress(Progress(stage)) }'''
new5 = '''        val resolved = runCatching {
            resolver.resolvePlayStore { stage -> onProgress(Progress(stage)) }
        }.getOrElse { e ->
            // Cloudflare 拒绝程序化访问：交给 UI 用系统浏览器打开，下载完再走「自行导入」
            val text = e.message.orEmpty()
            if (text.contains("403") || text.contains("HTTP 4")) {
                throw BrowserFallbackRequired(
                    url = "https://www.apkmirror.com/apk/google-inc/google-play-store/",
                    message = "APKMirror 拒绝程序化访问（Cloudflare），已改用浏览器",
                )
            }
            throw e
        }'''
assert old5 in s2
s2 = s2.replace(old5, new5, 1)
io.open(P2, 'w', encoding='utf-8', newline='\n').write(s2)
print('StoreInstaller: 403 转为浏览器降级')
