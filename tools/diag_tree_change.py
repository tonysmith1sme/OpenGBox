import io

p = r'E:\OpenGBox\OpenGBox-app\core\src\main\java\com\tony\opengbox\core\engine\server\virtualservice\GuestRenderView.kt'
s = io.open(p, encoding='utf-8').read()

old = '''        frames++
        if (frames <= 2 || frames % 600 == 0) {'''
new = '''        frames++
        // 每 30 帧统计一次，并且**节点数变化时立刻打印**：
        // 页面切换（Fragment/新 Activity）只看 600 帧节流会漏掉，而尺寸/可见性是
        // 判断"树在但画不出来"的唯一线索。
        if (frames <= 2 || frames % 30 == 0) {'''
assert old in s
s = s.replace(old, new, 1)

old2 = '''            com.tony.opengbox.core.engine.logger.Logger.i(
                "TREE frame=" + frames + " nodes=" + nodes + " depth=" + maxDepth +'''
new2 = '''            val changed = nodes != lastNodes
            if (!changed && frames > 2 && frames % 600 != 0) return@if
            lastNodes = nodes
            com.tony.opengbox.core.engine.logger.Logger.i(
                "TREE frame=" + frames + " nodes=" + nodes + " depth=" + maxDepth +'''
assert old2 in s
s = s.replace(old2, new2, 1)

s = s.replace('''    private var frames = 0''',
              '''    private var frames = 0

    /** 上一帧的节点数：变化即打印，用于捕捉页面切换。 */
    private var lastNodes = -1''', 1)

io.open(p, 'w', encoding='utf-8', newline='\n').write(s)
print('tree change detection added')
