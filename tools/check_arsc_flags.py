import io, struct, zipfile

APKS = [
    r'E:\OpenGBox\OpenGBox-app\core\src\main\assets\preset\com.google.android.gms-252432036-hw.apk',
    r'E:\OpenGBox\OpenGBox-app\core\src\main\assets\preset\com.android.vending-84022636-hw.apk',
]
RES_TABLE_TYPE = 0x0002
RES_TABLE_PACKAGE = 0x0200
RES_TABLE_TYPE_TYPE = 0x0201
FLAG_SPARSE = 0x01
FLAG_OFFSET16 = 0x02


def walk(b, start, end, depth, out, types):
    off = start
    while off + 8 <= end:
        t, hsz, sz = struct.unpack_from('<HHI', b, off)
        if sz <= 0 or off + sz > end:
            break
        if t == RES_TABLE_TYPE_TYPE:
            tid = b[off + 8]
            flags = b[off + 9]
            entry_count = struct.unpack_from('<I', b, off + 12)[0]
            types.append((tid, flags, entry_count))
            if flags & (FLAG_SPARSE | FLAG_OFFSET16):
                out.append('type 0x%02x flags=0x%02x entries=%d' % (tid, flags, entry_count))
        elif t == RES_TABLE_PACKAGE:
            walk(b, off, off + sz, depth + 1, out, types)
        elif t in (0x0200, 0x0202):
            walk(b, off, off + sz, depth + 1, out, types)
        off += sz


for apk in APKS:
    with zipfile.ZipFile(apk) as z:
        b = z.read('resources.arsc')
    name = apk.rsplit('\\', 1)[-1]
    print('== ' + name + ' : %d bytes' % len(b))
    out, types = [], []
    walk(b, 0, len(b), 0, out, types)
    print('   type chunks=%d' % len(types))
    # 0x7f 包的 type 8（drawable）具体条目数
    for tid, flags, cnt in types:
        if tid == 0x08:
            print('   drawable(type 8): entries=%d flags=0x%02x' % (cnt, flags))
            break
    if out:
        print('   !! 非常规资源表：')
        for d in out[:10]:
            print('     ' + d)
    else:
        print('   资源表是传统格式')
