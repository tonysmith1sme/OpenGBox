import io

p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\account\AccountServiceInjector.kt'
s = io.open(p, encoding='utf-8').read()

old = '''            "addAccountExplicitly" -> {
                val account = readAccount(data)'''
new = '''            "addAccountExplicitly" -> {
                // 诊断：把 parcel 头 dump 出来，确认 Account 的真实偏移
                runCatching {
                    val bytes = data.marshall()
                    val head = bytes.take(96).joinToString("") { "%02x".format(it) }
                    val strings = AidlParcel.strings16(bytes).take(6).map { it.value }
                    log("addAccountExplicitly parcel len=${bytes.size} head=$head strings=$strings")
                }
                val account = readAccount(data)'''
assert old in s
s = s.replace(old, new, 1)
io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('parcel dump added')
