"""全仓库乱码检测。

判定方式（比字符表更可靠）：对每一行尝试 GBK 编码后再按 UTF-8 解码 ——
如果成功且结果与原文不同，说明这行的字节本来是 UTF-8，却被当成 GBK 解释过，
也就是真乱码。正常中文行做这个变换会失败（安全），不会误报。
"""
import io, os

ROOTS = [
    r'E:\OpenGBox\OpenGBox-app\app\src',
    r'E:\OpenGBox\OpenGBox-app\core\src',
    r'E:\OpenGBox\OpenGBox-app\probe-guest\src',
    r'E:\OpenGBox\docs',
    r'E:\OpenGBox\tools',
]

EXT = ('.kt', '.java', '.xml', '.md', '.json', '.ps1', '.py')

def suspect(line):
    if not any(ord(c) > 127 for c in line):
        return None
    try:
        raw = line.encode('gbk')
    except Exception:
        return None
    try:
        fixed = raw.decode('utf-8')
    except Exception:
        return None
    if fixed == line:
        return None
    # 还原结果必须真的含中文，避免把某些西欧字符误判成乱码
    if not any('\u4e00' <= c <= '\u9fff' for c in fixed):
        return None
    return fixed

bad_files = []
hits = []
decode_fail = []
scanned = 0

for root in ROOTS:
    for dp, _, fns in os.walk(root):
        if '\\build\\' in dp or '\\.git' in dp or 'jadx' in dp or 'apktool' in dp:
            continue
        for fn in fns:
            if not fn.endswith(EXT):
                continue
            p = os.path.join(dp, fn)
            scanned += 1
            try:
                text = io.open(p, encoding='utf-8').read()
            except UnicodeDecodeError as e:
                decode_fail.append('%s : %s' % (p, e))
                continue
            except Exception:
                continue
            for i, line in enumerate(text.split('\n'), 1):
                fixed = suspect(line)
                if fixed is not None:
                    hits.append('%s:%d\n  现在: %s\n  应为: %s' % (p, i, line.strip()[:120], fixed.strip()[:120]))
                    bad_files.append(p)

out = ['扫描文件 %d 个' % scanned,
       '非 UTF-8 文件 %d 个' % len(decode_fail),
       '疑似乱码行 %d 行（涉及 %d 个文件）' % (len(hits), len(set(bad_files)))]
out += decode_fail[:20]
out += hits[:40]
io.open(r'E:\OpenGBox\.verify\mojibake_report.txt', 'w', encoding='utf-8').write('\n'.join(out))
print('\n'.join(out[:4]))
