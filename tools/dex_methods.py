#!/usr/bin/env python3
"""列出某个类的全部方法（名字 + 签名），并可选打印命中方法的指令。

用法：
  python tools/dex_methods.py <dump.txt> <类描述符> [--grep 关键字]
"""
import sys

NAME_PREFIX = 'name          : '
TYPE_PREFIX = 'type          : '
DESC_PREFIX = 'Class descriptor  : '


def unquote(s):
    s = s.strip()
    if len(s) >= 2 and s[0] == "'" and s[-1] == "'":
        return s[1:-1]
    return s


def scan(path, desc, needle):
    """返回 (方法列表, 命中方法的指令行列表)。"""
    target = DESC_PREFIX + "'" + desc + "'"
    names = []
    body = []
    started = False
    pending = None
    show = False
    with open(path, 'r', encoding='utf-8', errors='replace') as f:
        for line in f:
            if not started:
                if line.lstrip().startswith(target):
                    started = True
                continue
            if line.startswith('Class #'):
                break
            stripped = line.strip()
            if stripped.startswith(NAME_PREFIX):
                pending = unquote(stripped[len(NAME_PREFIX):])
                show = needle is not None and needle in pending
                continue
            if stripped.startswith(TYPE_PREFIX) and pending is not None:
                names.append(pending + unquote(stripped[len(TYPE_PREFIX):]))
                continue
            if show and ('|' in line or stripped.startswith('insns size')):
                body.append(line.rstrip('\n'))
    return names, body


def main():
    if len(sys.argv) < 3:
        print(__doc__)
        return 2
    path, desc = sys.argv[1], sys.argv[2]
    needle = None
    if '--grep' in sys.argv:
        needle = sys.argv[sys.argv.index('--grep') + 1]

    names, body = scan(path, desc, needle)
    if not names:
        print('未找到：' + desc)
        return 1
    if needle is None:
        for n in names:
            print(n)
    else:
        hits = [n for n in names if needle in n]
        for h in hits:
            print('=== ' + h)
        if not hits:
            print('没有匹配 %r 的方法' % needle)
    if body:
        print('--- 指令 ---')
        for b in body:
            print(b)
    print('（共 %d 个方法）' % len(names))
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
