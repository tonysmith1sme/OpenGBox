import zipfile
import struct
import sys

APK = r'.analysis\gbox\gpstore400013.apk'


def u32(b, o):
    return struct.unpack_from('<I', b, o)[0]


def read_strings(b):
    size = u32(b, 56)
    off = u32(b, 60)
    out = []
    for i in range(size):
        so = u32(b, off + i * 4)
        # uleb128 长度
        p = so
        ln = 0
        shift = 0
        while True:
            c = b[p]
            p += 1
            ln |= (c & 0x7f) << shift
            if not (c & 0x80):
                break
            shift += 7
        # 尾部 \0
        out.append(b[p:p + ln].decode('utf-8', 'replace'))
    return out


def class_defs(b, strings):
    size = u32(b, 96)
    off = u32(b, 100)
    out = []
    for i in range(size):
        cd = off + i * 32
        type_idx = u32(b, cd)
        # type_ids: offset 68, each 4 bytes -> descriptor string idx
        tid_off = u32(b, 68)
        str_idx = u32(b, tid_off + type_idx * 4)
        out.append(strings[str_idx])
    return out


target = sys.argv[1] if len(sys.argv) > 1 else 'Lmqo;'
z = zipfile.ZipFile(APK)
for n in sorted(x for x in z.namelist() if x.endswith('.dex')):
    b = z.read(n)
    s = read_strings(b)
    defs = class_defs(b, s)
    if target in defs:
        print('DEFINED in', n, 'at index', defs.index(target), '/', len(defs))
