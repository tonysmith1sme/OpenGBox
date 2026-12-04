import io

p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\server\virtualservice\GuestActivityHost.kt'
s = io.open(p, encoding='utf-8').read()

old = '''    private fun fail(message: String, t: Throwable? = null): Outcome {        if (t != null) steps += "异常：${t.javaClass.name}"
        return Outcome(false, message, steps.toList())
    }'''
new = '''    private fun fail(message: String, t: Throwable? = null): Outcome {
        if (t != null) {
            // 只写类名定位不到问题（Resources$NotFoundException 之类必须看栈才知道是谁引用的资源）
            steps += "异常：${t.javaClass.name}: ${t.message}"
            t.stackTrace.take(14).forEachIndexed { i, f -> steps += "  at[$i] $f" }
            var cause = t.cause
            var depth = 0
            while (cause != null && depth < 4) {
                steps += "原因[$depth]：${cause.javaClass.name}: ${cause.message}"
                cause.stackTrace.take(8).forEachIndexed { i, f -> steps += "  at[$i] $f" }
                cause = cause.cause
                depth++
            }
        }
        return Outcome(false, message, steps.toList())
    }'''
assert old in s, 'fail() 未找到'
s = s.replace(old, new, 1)
io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('fail() stack logging added')
