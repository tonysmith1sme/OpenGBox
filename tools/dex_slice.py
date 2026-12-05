#!/usr/bin/env python3
"""从 dexdump -d 的文本里按类名切片，避免把 190MB 全读进 PowerShell 数组。

用法：
  python tools/dex_slice.py <dump.txt> <类描述符> [--max N] [--method NAME]

类描述符用 'Lgqc;' 这种形式（与 dexdump 输出一致）。
"""
import sys


def main() -> int:
    if len(sys.argv) < 3:
        print(__doc__)
        return 2
    path, desc = sys.argv[1], sys.argv[2]
    limit = 400
    method = None
    args = sys.argv[3:]
    i = 0
    while i < len(args):
        if args[i] == '--max' and i + 1 < len(args):
            limit = int(args[i + 1])
            i += 2
        elif args[i] == '--method' and i + 1 < len(args):
            method = args[i + 1]
            i += 2
        else:
            i += 1

    target = "Class descriptor  : '%s'" % desc
    out = []
    inside = False
    with open(path, 'r', encoding='utf-8', errors='replace') as f:
        for line in f:
            if not inside:
                if line.lstrip().startswith(target):
                    inside = True
                    out.append(line.rstrip('\n'))
                continue
            # 下一个类开始 = 本类结束
            if line.startswith("Class #"):
                break
            if method is not None:
                if line.strip().startswith('name          : '):
                    name = line.strip().split("'")[1] if "'" in line else ''
                    if name != method:
                        method = None  # 只在命中后的片段里继续
                elif method is None:
                    continue
            out.append(line.rstrip('\n'))
            if method is None and len(out) >= limit:
                break
    if not out:
        print('未找到：%s' % desc)
        return 1
    print('\n'.join(out[:limit]))
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
