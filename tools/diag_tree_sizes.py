import io

p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\server\virtualservice\GuestRenderView.kt'
s = io.open(p, encoding='utf-8').read()

old = '''                fun collect(v: android.view.View, depth: Int) {
                    if (names.size < 12) names.add(v.javaClass.simpleName + "@" + depth)
                    if (v is android.view.ViewGroup) {
                        for (i in 0 until v.childCount) collect(v.getChildAt(i), depth + 1)
                    }
                }'''
new = '''                fun collect(v: android.view.View, depth: Int) {
                    if (names.size < 12) {
                        // 尺寸与可见性是判断"画不出来"的关键：节点在树上但 0x0 或 GONE
                        // 时，屏幕就是一片背景色。
                        names.add(
                            v.javaClass.simpleName + "@" + depth +
                                "[" + v.width + "x" + v.height + " v=" + v.visibility + "]",
                        )
                    }
                    if (v is android.view.ViewGroup) {
                        for (i in 0 until v.childCount) collect(v.getChildAt(i), depth + 1)
                    }
                }'''
assert old in s
s = s.replace(old, new, 1)
io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('tree sizes added')
