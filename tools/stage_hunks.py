"""按 hunk 精确暂存（用于把一次改动拆成多个语义提交）。

用法：
    python tools/stage_hunks.py list  <file>
    python tools/stage_hunks.py apply <file> <keyword>[,<keyword>...]

list  : 打印该文件每个 hunk 的首行与关键字命中情况
apply : 把"包含任一关键字"的 hunk 暂存进索引（工作区不变）

注意：git apply --cached 只作用于索引；未命中的改动仍留在工作区，
下一次提交前重新生成 diff 即可（本脚本每次都现算）。
"""
import re
import subprocess
import sys

HUNK_RE = re.compile(r'^@@')


def diff_hunks(path):
    out = subprocess.run(
        ['git', 'diff', '--', path], capture_output=True, text=True, encoding='utf-8'
    ).stdout
    if not out.strip():
        return [], ''
    lines = out.splitlines(keepends=True)
    header = []
    i = 0
    while i < len(lines) and not HUNK_RE.match(lines[i]):
        header.append(lines[i])
        i += 1
    hunks = []
    current = []
    for line in lines[i:]:
        if HUNK_RE.match(line) and current:
            hunks.append(current)
            current = [line]
        else:
            current.append(line)
    if current:
        hunks.append(current)
    return hunks, ''.join(header)


def preview(hunk, width=110):
    body = [l.rstrip('\n') for l in hunk[1:]
            if l.startswith(('+', '-')) and not l.startswith(('+++', '---'))]
    return ' | '.join(body)[:width]


def cmd_list(path):
    hunks, _ = diff_hunks(path)
    print(f'{path}: {len(hunks)} hunks')
    for idx, hunk in enumerate(hunks):
        print(f'  [{idx}] {hunk[0].strip()}')
        print(f'      {preview(hunk)}')


def cmd_apply(path, keywords):
    hunks, header = diff_hunks(path)
    if not hunks:
        print(f'{path}: 无改动')
        return 0
    picked = [i for i, h in enumerate(hunks) if any(k and k in ''.join(h) for k in keywords)]
    if not picked:
        print(f'{path}: 没有命中 {keywords}')
        return 1
    patch = header + ''.join(''.join(hunks[i]) for i in picked)
    # --ignore-whitespace：仓库开了 core.autocrlf，git apply 校验上下文时会对行尾敏感
    # （同一份 diff 直接 apply 会报 "patch does not apply"）。上下文足够唯一，忽略空白安全。
    proc = subprocess.run(['git', 'apply', '--cached', '--ignore-whitespace', '--recount', '-'],
                          input=patch, text=True, encoding='utf-8', capture_output=True)
    if proc.returncode != 0:
        print(f'{path}: git apply 失败\n{proc.stderr}')
        return 2
    print(f'{path}: 已暂存 hunk {picked} / 共 {len(hunks)}')
    return 0


if __name__ == '__main__':
    if len(sys.argv) < 3:
        print(__doc__)
        sys.exit(1)
    mode, target = sys.argv[1], sys.argv[2]
    if mode == 'list':
        cmd_list(target)
    elif mode == 'apply':
        kws = (sys.argv[3] if len(sys.argv) > 3 else '').split(',')
        sys.exit(cmd_apply(target, kws))
    else:
        print(__doc__)
        sys.exit(1)
