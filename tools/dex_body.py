#!/usr/bin/env python3
"""打印某个类里指定方法的指令体。

用法：
  python tools/dex_body.py <dump.txt> <类描述符> <方法名> [--max N]
"""
import sys

DESC = 'Class descriptor  : '
NAME = 'name          : '


def main():
    if len(sys.argv) < 4:
        print(__doc__)
        return 2
    path, desc, method = sys.argv[1], sys.argv[2], sys.argv[3]
    limit = 80
    if '--max' in sys.argv:
        limit = int(sys.argv[sys.argv.index('--max') + 1])

    target = DESC + "'" + desc + "'"
    started = False
    pending = None
    show = False
    lines = []
    with open(path, 'r', encoding='utf-8', errors='replace') as f:
        for line in f:
            if not started:
                if line.lstrip().startswith(target):
                    started = True
                continue
            if line.startswith('Class #'):
                break
            s = line.strip()
            if s.startswith(NAME):
                pending = s[len(NAME):].strip().strip("'")
                show = pending == method
                if show:
                    lines.append('### ' + pending)
                continue
            if show:
                lines.append(line.rstrip('\n'))
    if not lines:
        print('未找到方法 %s' % method)
        return 1
    print('\n'.join(lines[:limit]))
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
