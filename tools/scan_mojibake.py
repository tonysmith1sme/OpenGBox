"""扫描源码里的中文乱码（UTF-8 被按 GBK 解码后的残留）。"""
import os, io, sys

ROOTS = [
    r'E:\OpenGBox\OpenGBox-app\app\src',
    r'E:\OpenGBox\OpenGBox-app\core\src',
    r'E:\OpenGBox\OpenGBox-app\probe-guest\src',
]

# 常见乱码残留字符（UTF-8 双/三字节被 cp936 拆开的产物）
MARKERS = set('浠鎼娣鐨涓绛杩鏄鍦鐢鍜锛銆涔锝闂缁绫寮鏂璇璁鏈绋妫鎮鏂璺閿欒璇粯鎸夐挳闃垮')

def main():
    hits = []
    for root in ROOTS:
        for dirpath, _, names in os.walk(root):
            if '\\build\\' in dirpath:
                continue
            for name in names:
                if not name.endswith(('.kt', '.xml', '.java')):
                    continue
                path = os.path.join(dirpath, name)
                try:
                    text = io.open(path, encoding='utf-8').read()
                except Exception:
                    continue
                for lineno, line in enumerate(text.split('\n'), 1):
                    if any(ch in MARKERS for ch in line):
                        hits.append((path, lineno, line.strip()))
    out = []
    out.append('命中行数 %d' % len(hits))
    files = sorted(set(h[0] for h in hits))
    out.append('涉及文件 %d' % len(files))
    for f in files:
        out.append('  ' + f)
    out.append('--- 明细 ---')
    for path, lineno, line in hits:
        out.append('%s:%d: %s' % (os.path.basename(path), lineno, line[:140]))
    report = '\n'.join(out)
    io.open(r'E:\OpenGBox\.verify\mojibake_scan.txt', 'w', encoding='utf-8').write(report)
    print(report.encode('utf-8', 'replace').decode('utf-8'))

main()
