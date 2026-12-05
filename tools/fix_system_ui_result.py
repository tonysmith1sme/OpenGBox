import io

P = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\proxy\ProxyActivity.kt'
s = io.open(P, encoding='utf-8').read()

old = '''    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val host = guestHost ?: return
        val pending = host.takePendingResult(requestCode) ?: run {
            Logger.d("onActivityResult: 无待回传（$requestCode），丢弃")
            return
        }'''
new = '''    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val host = guestHost ?: return
        val pending = host.takePendingResult(requestCode)
        if (pending == null) {
            // 不是容器内跳转的回传 —— 那就是 guest 拉起的**系统 UI**（文件选择器、
            // 账号选择、拍照、系统浏览器…）。这类请求走 AmHook 的 PassThrough 分支，
            // requestCode 原样透传，所以这里直接按原号回传给 guest。
            //
            // 之前这里直接丢弃，导致「能弹出选择器、选完拿不到结果」。
            Logger.i("onActivityResult：系统 UI 回传 code=$requestCode result=$resultCode，转发给 guest")
            runCatching {
                host.dispatchResult(requestCode, resultCode, data)
            }.onFailure { Logger.w("系统 UI 结果回传失败：${it.message}") }
            return
        }'''
assert old in s
s = s.replace(old, new, 1)
io.open(P, 'w', encoding='utf-8', newline='\n').write(s)
print('ProxyActivity: 系统 UI 结果回传已补上')
