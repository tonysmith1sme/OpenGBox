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
    sid_size, = struct.unpack_from('<I', data, 0x38)
    sid_off, = struct.unpack_from('<I', data, 0x3C)
    tid_size, = struct.unpack_from('<I', data, 0x40)
    tid_off, = struct.unpack_from('<I', data, 0x44)
    cd_size, = struct.unpack_from('<I', data, 0x60)
    cd_off, = struct.unpack_from('<I', data, 0x64)

    target_sids = set()
    for i in range(sid_size):
        do, = struct.unpack_from('<I', data, sid_off + i * 4)
        _, p = uleb(data, do)
        e = data.find(b'\x00', p)
        if e > 0 and data[p:e] == TARGET:
            target_sids.add(i)

    # string_id -> type_id（type_def_item.descriptor_idx）
    target_tids = set()
    for i in range(tid_size):
        desc, = struct.unpack_from('<I', data, tid_off + i * 4)
        if desc in target_sids:
            target_tids.add(i)

    # type_id -> class_def
    hits = []
    for i in range(cd_size):
        base = cd_off + i * 32
        cls_idx, acc, super_idx, ifaces, src, anno, class_data, static_vals = \
            struct.unpack_from('<8I', data, base)
        if cls_idx in target_tids:
            hits.append(dict(class_def=i, type_idx=cls_idx, access=hex(acc),
                             class_data_off=class_data))
    print('%s: target_strings=%s type_ids=%s defs=%d'
          % (path.split('\\')[-1], sorted(target_sids), sorted(target_tids), len(hits)))
    for h in hits:
        print('   ', h)
    return data, hits


for f in ['framework-classes.dex', 'framework-classes3.dex', 'framework-classes4.dex']:
    analyze(r'.verify\\' + f)
