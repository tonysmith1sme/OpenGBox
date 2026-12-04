import io, os, struct, zipfile

TARGET = b'Landroid/app/INotificationManager$Stub;'


def uleb128(data, off):
    result = 0
    shift = 0
    while True:
        b = data[off]
        result |= (b & 0x7f) << shift
        off += 1
        if not (b & 0x80):
            return result, off
        shift += 7


def find_in_dex(data, target):
    string_ids_size, = struct.unpack_from('<I', data, 0x38)
    string_ids_off, = struct.unpack_from('<I', data, 0x3C)
    for i in range(string_ids_size):
        data_off, = struct.unpack_from('<I', data, string_ids_off + i * 4)
        _, p = uleb128(data, data_off)      # 跳过 utf16 长度
        end = data.find(b'\x00', p)
        if end < 0:
            continue
        if data[p:end] == target:
            return i
    return None


z = zipfile.ZipFile(r'.verify\framework.jar')
for name in [n for n in z.namelist() if n.endswith('.dex')]:
    raw = z.read(name)
    hit = find_in_dex(raw, TARGET)
    print(name, '->', 'FOUND string_id=%d' % hit if hit is not None else 'not found')
    if hit is not None:
        out = r'.verify\framework-%s' % name
        with open(out, 'wb') as f:
            f.write(raw)
        print('   saved', out, len(raw))
