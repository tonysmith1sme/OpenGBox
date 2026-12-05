#!/usr/bin/env python3
"""找出包含某条指令所在的方法（按行号向上找最近的 name/type 声明）。

用法：
  python tools/dex_owner.py <dump.txt> <行号>
"""
import sys

NAME = 'name          : '
TYPE = 'type          : '


def main():
    if len(sys.argv) < 3:
        print(__doc__)
        return 2
    path = sys.argv[1]
    line_no = int(sys.argv[2])
    last_name = None
    last_type = None
    cls = None
    with open(path, 'r', encoding='utf-8', errors='replace') as f:
        for i, line in enumerate(f, 1):
            s = line.strip()
            if s.startswith('Class descriptor  : '):
                cls = s[len('Class descriptor  : '):].strip().strip("'")
            elif s.startswith(NAME):
                last_name = s[len(NAME):].strip().strip("'")
            elif s.startswith(TYPE):
                last_type = s[len(TYPE):].strip().strip("'")
            if i >= line_no:
                break
    print('类: %s' % cls)
    print('方法: %s%s' % (last_name, last_type))
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
