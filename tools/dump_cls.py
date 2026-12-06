# -*- coding: utf-8 -*-
"""导出类段：用法 python tools/dump_cls.py <dump.txt> <行号 0-based> [最多行数] [方法名过滤]"""
import io
import sys

path = sys.argv[1]
start = int(sys.argv[2])
limit = int(sys.argv[3]) if len(sys.argv) > 3 else 4000
method = sys.argv[4] if len(sys.argv) > 4 else None

lines = io.open(path, encoding="utf-8", errors="replace").read().splitlines()
# 找下一个类起点
end = len(lines)
for i in range(start + 1, len(lines)):
    s = lines[i]
    if s.startswith("Class #") and "Class descriptor" in lines[i + 1] if i + 1 < len(lines) else False:
        end = i
        break
    if s.startswith("Class #"):
        end = i
        break

seg = lines[start:min(end, start + limit)]

if method is None:
    print("\n".join(seg))
    sys.exit(0)

# 只打印名字与签名包含 method 的方法（含方法体直到下一个方法头）
out = []
keep = False
for i, line in enumerate(seg):
    st = line.strip()
    if st.startswith("name          : "):
        name = st.split(":", 1)[1].strip().strip("'")
        keep = (name == method)
    if keep:
        out.append(line)
print("\n".join(out))
