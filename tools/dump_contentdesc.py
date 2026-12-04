import io, os

ROOTS = [r'E:\OpenGBox\OpenGBox-app\app\src', r'E:\OpenGBox\OpenGBox-app\core\src',
         r'E:\OpenGBox\OpenGBox-app\probe-guest\src']

lines = []
for root in ROOTS:
    for dp, _, fns in os.walk(root):
        if '\\build\\' in dp:
            continue
        for fn in fns:
            if not fn.endswith(('.kt', '.xml', '.java')):
                continue
            p = os.path.join(dp, fn)
            try:
                t = io.open(p, encoding='utf-8').read()
            except Exception as e:
                lines.append('DECODE-FAIL %s : %s' % (p, e))
                continue
            for i, line in enumerate(t.split('\n'), 1):
                if 'contentDescription' in line or '描述' in line:
                    # 只报含非 ASCII 的
                    if any(ord(c) > 127 for c in line):
                        lines.append('%s:%d: %s' % (os.path.basename(p), i, line.strip()))

io.open(r'E:\OpenGBox\.verify\contentdesc.txt', 'w', encoding='utf-8').write('\n'.join(lines))
print('found', len(lines))
