#!/usr/bin/env python3
"""把 dexdump 文本里某个类的字段/方法名打印出来（含名字到类型的映射）。

用法：
  python tools/dex_fields.py <dump.txt> <类描述符>
"""
import sys

DESC = 'Class descriptor  : '


def main():
    if len(sys.argv) < 3:
        print(__doc__)
        return 2
    path, desc = sys.argv[1], sys.argv[2]
    target = DESC + "'" + desc + "'"
    started = False
    pending = None
    kind = None
    with open(path, 'r', encoding='utf-8', errors='replace') as f:
        for line in f:
            if not started:
                if line.lstrip().startswith(target):
                    started = True
                continue
            if line.startswith('Class #'):
                break
            s = line.strip()
            if s.startswith('name          : '):
                pending = s[len('name          : '):].strip().strip("'")
                continue
            if s.startswith('type          : ') and pending is not None:
                t = s[len('type          : '):].strip().strip("'")
                print('%s  %s' % (pending, t))
                pending = None
                continue
            if s.startswith('value         : '):
                print('              = ' + s[len('value         : '):].strip())
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
