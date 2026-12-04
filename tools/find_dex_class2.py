import struct

TARGET = b'Landroid/app/INotificationManager$Stub;'


def uleb(data, off):
    result = 0
    shift = 0
    while True:
        b = data[off]
        result |= (b & 0x7f) << shift
        off += 1
        if not (b & 0x80):
            return result, off
        shift += 7


def analyze(path):
    data = open(path, 'rb').read()
    magic = data[:8]
    sid_size, = struct.unpack_from('<I', data, 0x38)
    sid_off, = struct.unpack_from('<I', data, 0x3C)
    cd_size, = struct.unpack_from('<I', data, 0x60)
    cd_off, = struct.unpack_from('<I', data, 0x64)
    print('%s magic=%r strings=%d class_defs=%d' % (path, magic, sid_size, cd_size))

    target_ids = set()
    sample = None
    for i in range(sid_size):
        do, = struct.unpack_from('<I', data, sid_off + i * 4)
        _, p = uleb(data, do)
        e = data.find(b'\x00', p)
        if e <= 0:
            continue
        s = data[p:e]
        if s == TARGET:
            target_ids.add(i)
        if sample is None and b'INotificationManager' in s:
            sample = s
    print('  target string ids:', sorted(target_ids), 'sample:', sample)

    hits = []
    for i in range(cd_size):
        base = cd_off + i * 32
        cls_idx, = struct.unpack_from('<I', data, base)
        if cls_idx in target_ids:
            class_data_off, = struct.unpack_from('<I', data, base + 24)
            hits.append((i, cls_idx, class_data_off))
    print('  class defs for target:', hits)
    return hits


for f in ['framework-classes.dex', 'framework-classes3.dex', 'framework-classes4.dex']:
    analyze(r'.verify\\' + f)
