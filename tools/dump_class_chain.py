"""打印某个类的继承链（从 dex 的 class_defs 里读 superclass_idx）。

用途：判断 guest 的 Activity 是不是"自带 LifecycleOwner 的 ComponentActivity 家族"。
Play Store 把 androidx 整体改名混淆了，只能靠继承链来认。

    python tools/dump_class_chain.py <dex> <类描述符，如 Lcom/google/android/finsky/activities/MainActivity;>
"""
import struct
import sys

PATH = sys.argv[1]
TARGET = sys.argv[2]

data = open(PATH, 'rb').read()

sid_off, = struct.unpack_from('<I', data, 0x3C)
sid_size, = struct.unpack_from('<I', data, 0x38)
tid_off, = struct.unpack_from('<I', data, 0x44)
tid_size, = struct.unpack_from('<I', data, 0x40)
cd_off, = struct.unpack_from('<I', data, 0x64)
cd_size, = struct.unpack_from('<I', data, 0x60)


def uleb(off):
    result, shift = 0, 0
    while True:
        b = data[off]
        result |= (b & 0x7f) << shift
        off += 1
        if not b & 0x80:
            return result, off
        shift += 7


def string_at(idx):
    do, = struct.unpack_from('<I', data, sid_off + idx * 4)
    _, p = uleb(do)
    e = data.find(b'\x00', p)
    return data[p:e].decode('utf-8', 'replace')


def type_at(idx):
    if idx == 0xFFFFFFFF:
        return None
    raw, = struct.unpack_from('<I', data, tid_off + idx * 4)
    return string_at(raw)


classes = {}
for i in range(cd_size):
    base = cd_off + i * 32
    class_idx, = struct.unpack_from('<I', data, base)
    superclass_idx, = struct.unpack_from('<I', data, base + 8)
    interfaces_off, = struct.unpack_from('<I', data, base + 12)
    cls = type_at(class_idx)
    sup = type_at(superclass_idx)
    ifaces = []
    if interfaces_off:
        n, = struct.unpack_from('<I', data, interfaces_off)
        for k in range(n):
            idx, = struct.unpack_from('<H', data, interfaces_off + 4 + k * 2)
            ifaces.append(type_at(idx))
    classes[cls] = (sup, ifaces)

if TARGET not in classes:
    print('class not found:', TARGET)
    sys.exit(1)

cur = TARGET
depth = 0
while cur and depth < 12:
    sup, ifaces = classes.get(cur, (None, []))
    print('  ' * depth + cur)
    for it in ifaces:
        print('  ' * depth + '   implements ' + it)
    cur = sup
    depth += 1
print('\ninterfaces of target:', classes[TARGET][1])
